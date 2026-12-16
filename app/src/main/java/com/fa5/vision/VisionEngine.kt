package com.fa5.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.location.Location
import android.os.SystemClock
import kotlin.math.min
import kotlin.math.roundToInt

class TrackView(
    val id: Int, val box: RectF, val cls: Int, val score: Float,
    val plate: String?, val plateConf: Float, val plateReads: Int, val plateBox: RectF?, val logged: Boolean,
    val lead: Boolean, val ttc: Float,
)

class FrameResult(
    val fw: Int, val fh: Int,
    val tracks: List<TrackView>,
    val laneL: FloatArray?, val laneR: FloatArray?, val laneInfL: Boolean, val laneInfR: Boolean,
    val offsetM: Float,
    /** -1 drifting left, +1 drifting right, 0 none */
    val ldw: Int,
    val fcw: Boolean,
    val leadTtc: Float,
    val trap: FloatArray?,
    val detMs: Long, val plateMs: Long, val totalMs: Long,
    /** Frame came from the rear camera: no lanes; [fcw] means "closing in from behind". */
    val rear: Boolean = false,
)

/** Runs the whole per-frame pipeline. Call only from the vision thread. */
class VisionEngine(ctx: Context, private val p: Prefs, private val logger: PlateLogger) : AutoCloseable {
    val threads = p.threads
    val nnapi = p.nnapi
    private val det = Detector(ctx, threads, nnapi)
    private val plates = PlateReader(ctx, 2)
    private val lanes = LaneDetector()
    private val tracker = Tracker()
    private var small: Bitmap? = null
    private var smallCanvas: Canvas? = null
    private var px = IntArray(0)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dstRect = Rect()
    private var frameNo = 0L
    @Volatile var location: Location? = null

    fun reset() = tracker.clear()

    fun process(frame: Bitmap): FrameResult {
        val now = SystemClock.elapsedRealtime()
        val rear = p.rear
        val ds = p.detSize()
        val dw = ds[0]
        val dh = ds[1]
        var sb = small
        if (sb == null || sb.width != dw || sb.height != dh) {
            sb = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
            small = sb
            smallCanvas = Canvas(sb)
            px = IntArray(dw * dh)
        }
        val fw = frame.width
        val fh = frame.height
        val r = min(dw.toFloat() / fw, dh.toFloat() / fh)
        val nw = (fw * r).roundToInt()
        val nh = (fh * r).roundToInt()
        val dx = (dw - nw) / 2
        val dy = (dh - nh) / 2
        val sc = smallCanvas!!
        sc.drawColor(PlateReader.GRAY)
        dstRect.set(dx, dy, dx + nw, dy + nh)
        sc.drawBitmap(frame, null, dstRect, paint)
        sb.getPixels(px, 0, dw, 0, 0, dw, dh)
        frameNo++

        // ---- objects ----
        val wantDet = p.showObjects || p.platesOn || p.fcw || rear
        val dets = if (wantDet) det.detect(px, dw, dh, p.detConf, r, dx.toFloat(), dy.toFloat()) else emptyList()
        val ended = tracker.update(dets, now)

        // ---- lanes ----
        var lane: LaneResult? = null
        if (!rear && (p.showLanes || p.ldw || p.showCalib)) {
            lane = lanes.process(px, dw, dh, RectF(dx.toFloat(), dy.toFloat(), (dx + nw).toFloat(), (dy + nh).toFloat()), p, now)
        }
        fun toFrame(a: FloatArray?): FloatArray? =
            a?.let { src -> FloatArray(src.size) { i -> if (i % 2 == 0) (src[i] - dx) / r else (src[i] - dy) / r } }
        val laneL = toFrame(lane?.left)
        val laneR = toFrame(lane?.right)
        val trap = if (p.showCalib) toFrame(lane?.trap) else null

        // ---- plates ----
        var plateMs = 0L
        val every = p.plateEveryN.coerceIn(1, 6)
        if (p.platesOn && frameNo % every == 0L) {
            val tp = SystemClock.elapsedRealtime()
            val cands = tracker.tracks
                .filter { it.seenThisFrame && Labels.isVehicle(it.cls) && it.box.width() >= 0.07f * fw }
                .sortedByDescending { it.box.width() }
                .take(2)
            for (t in cands) {
                val pr = try { plates.read(frame, t.box, tryMirror = rear) } catch (_: Throwable) { null } ?: continue
                if (pr.text.length !in 2..8 || pr.conf < p.plateMinConf || pr.minConf < 0.35f) continue
                t.addVote(pr, frame)
                if (t.committed == null) {
                    val v = t.bestVote()
                    if (v != null && v.count >= 3) commit(t, v)
                }
            }
            plateMs = SystemClock.elapsedRealtime() - tp
        }
        for (t in ended) {
            if (t.committed != null) continue
            val v = t.bestVote() ?: continue
            if (v.count >= 2 || v.best >= 0.92f) commit(t, v)
        }

        // ---- lead vehicle + forward collision ----
        val loc = location
        val speed = if (loc != null && loc.hasSpeed() && SystemClock.elapsedRealtime() - loc.elapsedRealtimeNanos / 1_000_000 < 5000) loc.speed else Float.NaN
        var lead: Track? = null
        for (t in tracker.tracks) {
            if (!Labels.isVehicle(t.cls) || t.hits < 2 || now - t.lastSeen > 300) continue
            val cx = t.box.centerX()
            val y = t.box.bottom
            val lo: Float
            val hi: Float
            if (!rear && laneL != null && laneR != null) {
                lo = xAt(laneL, y); hi = xAt(laneR, y)
            } else {
                val c = if (rear) 0.5f * fw else p.laneCx * fw
                lo = c - 0.18f * fw; hi = c + 0.18f * fw
            }
            if (cx in lo..hi && (lead == null || t.box.bottom > lead.box.bottom)) lead = t
        }
        val leadTtc = lead?.ttc ?: Float.POSITIVE_INFINITY
        val fcw = if (rear) {
            // tailgater / closing fast from behind
            p.fcw && lead != null && lead.box.height() > 0.28f * fh && leadTtc in 0f..2.0f && (speed.isNaN() || speed > 3f)
        } else {
            p.fcw && lead != null && leadTtc in 0f..2.2f && lead.box.height() > 0.10f * fh && (speed.isNaN() || speed > 3f)
        }

        // ---- lane departure ----
        var ldw = 0
        val off = lane?.offsetM ?: Float.NaN
        if (p.ldw && lane != null && !off.isNaN() && !lane.inferredL && !lane.inferredR &&
            !speed.isNaN() && speed * 2.23694f >= p.ldwMinMph) {
            if (off > 0.55f) ldw = -1 else if (off < -0.55f) ldw = 1
        }

        val views = ArrayList<TrackView>()
        for (t in tracker.tracks) {
            if (t.hits < 2) continue
            val v = t.bestVote()
            views.add(TrackView(
                t.id, RectF(t.box), t.cls, t.score,
                v?.text, if (v != null) v.sum / v.count else 0f, v?.count ?: 0, t.plateBox, t.committed != null,
                t === lead, t.ttc,
            ))
        }
        return FrameResult(
            fw, fh, views, laneL, laneR, lane?.inferredL ?: false, lane?.inferredR ?: false, off, ldw, fcw, leadTtc,
            trap, det.lastMs, plateMs, SystemClock.elapsedRealtime() - now, rear,
        )
    }

    private fun commit(t: Track, v: Vote) {
        t.committed = v.text
        logger.commit(v.text, v.sum / v.count, v.count, Labels.name(t.cls), t.snap, location)
    }

    /** x of a polyline (x0,y0,x1,y1,… ordered far→near) at height y, extrapolating at the ends. */
    private fun xAt(pl: FloatArray, y: Float): Float {
        val n = pl.size / 2
        for (i in 0 until n - 1) {
            val y0 = pl[2 * i + 1]; val y1 = pl[2 * i + 3]
            if ((y >= y0 && y <= y1) || (y <= y0 && y >= y1)) {
                val f = if (y1 == y0) 0f else (y - y0) / (y1 - y0)
                return pl[2 * i] + f * (pl[2 * i + 2] - pl[2 * i])
            }
        }
        // extrapolate from the nearest end segment
        return if (y > pl[2 * n - 1]) {
            val i = n - 2
            val y0 = pl[2 * i + 1]; val y1 = pl[2 * i + 3]
            val f = if (y1 == y0) 0f else (y - y0) / (y1 - y0)
            pl[2 * i] + f * (pl[2 * i + 2] - pl[2 * i])
        } else pl[0]
    }

    override fun close() {
        det.close(); plates.close()
    }
}
