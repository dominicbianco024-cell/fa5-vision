package com.fa5.vision

import android.graphics.Bitmap
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

class Vote(val text: String) {
    var count = 0
    var sum = 0f
    var best = 0f
}

/** A detection followed across frames: smoothed box, time-to-collision, and plate votes. */
class Track(val id: Int, d: Det, now: Long) {
    val box = RectF(d.x1, d.y1, d.x2, d.y2)
    var cls = d.cls
    var score = d.score
    var lastSeen = now
    var hits = 1
    var seenThisFrame = true

    private val ht = LongArray(HIST)
    private val hh = FloatArray(HIST)
    private var hn = 0
    private var hi = 0
    /** Seconds until the box would fill the view at the current growth rate; +inf if not closing. */
    var ttc = Float.POSITIVE_INFINITY

    val votes = HashMap<String, Vote>()
    var snap: Bitmap? = null
    var snapConf = 0f
    var plateBox: RectF? = null
    var committed: String? = null

    init { push(now, d.y2 - d.y1) }

    fun observe(d: Det, now: Long) {
        val a = 0.55f
        box.set(
            box.left * (1 - a) + d.x1 * a, box.top * (1 - a) + d.y1 * a,
            box.right * (1 - a) + d.x2 * a, box.bottom * (1 - a) + d.y2 * a,
        )
        if (d.score >= score * 0.8f) cls = d.cls
        score = d.score
        lastSeen = now
        hits++
        seenThisFrame = true
        push(now, d.y2 - d.y1)
        ttc = computeTtc(now)
    }

    private fun push(t: Long, h: Float) {
        ht[hi] = t; hh[hi] = h
        hi = (hi + 1) % HIST
        if (hn < HIST) hn++
    }

    /** Scale-change TTC: h / (dh/dt), slope from a least-squares fit over the last ~1.2 s. */
    private fun computeTtc(now: Long): Float {
        var n = 0
        var st = 0.0; var sh = 0.0; var stt = 0.0; var sth = 0.0
        var tmin = Long.MAX_VALUE
        var hLast = 0f
        var tLast = Long.MIN_VALUE
        for (i in 0 until hn) {
            val age = now - ht[i]
            if (age > 1200) continue
            val t = -age / 1000.0
            val h = hh[i].toDouble()
            st += t; sh += h; stt += t * t; sth += t * h; n++
            if (ht[i] < tmin) tmin = ht[i]
            if (ht[i] > tLast) { tLast = ht[i]; hLast = hh[i] }
        }
        if (n < 5 || now - tmin < 400) return Float.POSITIVE_INFINITY
        val den = n * stt - st * st
        if (den <= 1e-9) return Float.POSITIVE_INFINITY
        val slope = (n * sth - st * sh) / den   // px per second
        if (slope < 0.5) return Float.POSITIVE_INFINITY
        return (hLast / slope).toFloat()
    }

    fun addVote(pr: PlateRead, frame: Bitmap) {
        val v = votes.getOrPut(pr.text) { Vote(pr.text) }
        v.count++
        v.sum += pr.conf
        if (pr.conf > v.best) v.best = pr.conf
        plateBox = pr.box
        if (pr.conf > snapConf) {
            snapConf = pr.conf
            snap = cropSnap(frame, pr.box)
        }
    }

    fun bestVote(): Vote? = votes.values.maxByOrNull { it.sum }

    /** Evidence snapshot: the vehicle + plate region, capped at 720 px wide. */
    private fun cropSnap(frame: Bitmap, pb: RectF): Bitmap? = try {
        val l = min(box.left, pb.left); val t = min(box.top, pb.top)
        val r = max(box.right, pb.right); val b = max(box.bottom, pb.bottom)
        val pw = (r - l) * 0.08f; val ph = (b - t) * 0.08f
        val x1 = max(0, (l - pw).toInt()); val y1 = max(0, (t - ph).toInt())
        val x2 = min(frame.width, (r + pw).toInt()); val y2 = min(frame.height, (b + ph).toInt())
        if (x2 - x1 < 8 || y2 - y1 < 8) null else {
            val c = Bitmap.createBitmap(frame, x1, y1, x2 - x1, y2 - y1)
            val copy = if (c === frame) frame.copy(Bitmap.Config.ARGB_8888, false) else c
            if (copy.width > 720) Bitmap.createScaledBitmap(copy, 720, copy.height * 720 / copy.width, true) else copy
        }
    } catch (_: Throwable) { null }

    companion object { const val HIST = 24 }
}

class Tracker {
    private var nextId = 1
    val tracks = ArrayList<Track>()

    /** Matches detections to tracks (greedy IoU). Returns tracks that just ended. */
    fun update(dets: List<Det>, now: Long): List<Track> {
        for (t in tracks) t.seenThisFrame = false
        val pairs = ArrayList<FloatArray>()
        for (ti in tracks.indices) for (di in dets.indices) {
            if (Labels.group(tracks[ti].cls) != Labels.group(dets[di].cls)) continue
            val o = Geo.iou(tracks[ti].box, dets[di])
            if (o > 0.25f) pairs.add(floatArrayOf(o, ti.toFloat(), di.toFloat()))
        }
        pairs.sortByDescending { it[0] }
        val usedT = BooleanArray(tracks.size)
        val usedD = BooleanArray(dets.size)
        for (p in pairs) {
            val ti = p[1].toInt(); val di = p[2].toInt()
            if (usedT[ti] || usedD[di]) continue
            usedT[ti] = true; usedD[di] = true
            tracks[ti].observe(dets[di], now)
        }
        for (di in dets.indices) if (!usedD[di]) tracks.add(Track(nextId++, dets[di], now))
        val ended = tracks.filter { now - it.lastSeen > 800 }
        if (ended.isNotEmpty()) tracks.removeAll(ended.toSet())
        return ended
    }

    fun clear() = tracks.clear()
}
