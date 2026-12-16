package com.fa5.vision

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** Draws lanes, boxes, plates, alerts and the HUD on top of the video. */
class OverlayView(ctx: Context) : View(ctx) {
    var result: FrameResult? = null
    /** Where the video is displayed inside this view. */
    val content = RectF()
    var status = "No source — tap SRC"
    var live = false
    var fps = 0f
    var mph = Float.NaN
    var toast: String? = null
    var toastUntil = 0L
    var drawBoxes = true
    /** FRONT or REAR, shown first in the HUD. */
    var view = "FRONT"
    /** Dashcam Wi-Fi we're linked to, shown in the HUD. */
    var net: String? = null
    var drawLaneOverlay = true

    private val d = resources.displayMetrics.density
    private val condensed = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val mono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = condensed; color = Color.WHITE }
    private val dash = DashPathEffect(floatArrayOf(14 * d, 10 * d), 0f)
    private val path = Path()
    private val rf = RectF()

    override fun onDraw(c: Canvas) {
        val r = result
        if (r != null && content.width() > 0) {
            val sx = content.width() / r.fw
            val sy = content.height() / r.fh
            if (drawLaneOverlay || r.ldw != 0) drawLanes(c, r, sx, sy)
            r.trap?.let { drawTrap(c, it, sx, sy) }
            for (t in r.tracks) drawTrack(c, t, sx, sy)
            drawAlerts(c, r)
        }
        drawHud(c, r)
    }

    private fun X(x: Float, sx: Float) = content.left + x * sx
    private fun Y(y: Float, sy: Float) = content.top + y * sy

    // ---------------- lanes ----------------
    private fun drawLanes(c: Canvas, r: FrameResult, sx: Float, sy: Float) {
        val l = r.laneL
        val rr = r.laneR
        val warn = r.ldw != 0
        if (l != null && rr != null) {
            path.reset()
            path.moveTo(X(l[0], sx), Y(l[1], sy))
            var i = 2
            while (i < l.size) { path.lineTo(X(l[i], sx), Y(l[i + 1], sy)); i += 2 }
            i = rr.size - 2
            while (i >= 0) { path.lineTo(X(rr[i], sx), Y(rr[i + 1], sy)); i -= 2 }
            path.close()
            fill.color = if (warn) Color.argb(70, 255, 45, 59) else Color.argb(52, 57, 255, 136)
            c.drawPath(path, fill)
        }
        fun edge(p: FloatArray?, inferred: Boolean, hot: Boolean) {
            if (p == null) return
            path.reset()
            path.moveTo(X(p[0], sx), Y(p[1], sy))
            var i = 2
            while (i < p.size) { path.lineTo(X(p[i], sx), Y(p[i + 1], sy)); i += 2 }
            stroke.strokeWidth = 6 * d
            stroke.pathEffect = if (inferred) dash else null
            stroke.color = when {
                hot -> Color.rgb(255, 45, 59)
                inferred -> Color.argb(150, 57, 255, 136)
                else -> Color.argb(230, 57, 255, 136)
            }
            c.drawPath(path, stroke)
            stroke.pathEffect = null
        }
        edge(l, r.laneInfL, r.ldw == -1)
        edge(rr, r.laneInfR, r.ldw == 1)
    }

    private fun drawTrap(c: Canvas, t: FloatArray, sx: Float, sy: Float) {
        path.reset()
        path.moveTo(X(t[0], sx), Y(t[1], sy))
        for (i in 1..3) path.lineTo(X(t[2 * i], sx), Y(t[2 * i + 1], sy))
        path.close()
        stroke.strokeWidth = 3 * d
        stroke.color = Color.rgb(255, 210, 40)
        stroke.pathEffect = dash
        c.drawPath(path, stroke)
        stroke.pathEffect = null
        fill.color = Color.rgb(255, 210, 40)
        for (i in 0..3) c.drawCircle(X(t[2 * i], sx), Y(t[2 * i + 1], sy), 6 * d, fill)
        text.textSize = 14 * d
        text.color = Color.rgb(255, 210, 40)
        c.drawText("CALIBRATE: line the sides up with straight lane lines", X(t[6], sx), Y(t[7], sy) + 22 * d, text)
        text.color = Color.WHITE
    }

    // ---------------- objects ----------------
    private fun colorFor(cls: Int): Int = when {
        Labels.isVehicle(cls) -> Color.rgb(45, 226, 255)
        cls == 0 || cls == 1 -> Color.rgb(255, 176, 32)
        else -> Color.rgb(255, 79, 216)
    }

    private fun drawTrack(c: Canvas, t: TrackView, sx: Float, sy: Float) {
        val l = X(t.box.left, sx); val tp = Y(t.box.top, sy)
        val rt = X(t.box.right, sx); val b = Y(t.box.bottom, sy)
        val w = rt - l; val h = b - tp
        if (w < 4 || h < 4) return
        val col = if (t.lead && t.ttc < 4f) Color.rgb(255, 45, 59) else colorFor(t.cls)
        if (!drawBoxes) { drawPlate(c, t, l, rt, b); return }

        // faint full box + bold corner brackets
        stroke.strokeWidth = 1.5f * d
        stroke.color = Color.argb(90, Color.red(col), Color.green(col), Color.blue(col))
        c.drawRect(l, tp, rt, b, stroke)
        stroke.strokeWidth = (if (t.lead) 5f else 3.5f) * d
        stroke.color = col
        val k = min(w, h) * 0.22f
        path.reset()
        path.moveTo(l, tp + k); path.lineTo(l, tp); path.lineTo(l + k, tp)
        path.moveTo(rt - k, tp); path.lineTo(rt, tp); path.lineTo(rt, tp + k)
        path.moveTo(rt, b - k); path.lineTo(rt, b); path.lineTo(rt - k, b)
        path.moveTo(l + k, b); path.lineTo(l, b); path.lineTo(l, b - k)
        c.drawPath(path, stroke)

        // label chip
        val label = when {
            t.lead && t.ttc < 10f -> "LEAD %.1fs".format(t.ttc)
            t.lead -> "LEAD"
            w > 70 * d -> Labels.name(t.cls) + " " + (t.score * 100).toInt()
            else -> Labels.name(t.cls)
        }
        text.textSize = 13 * d
        text.typeface = condensed
        val tw = text.measureText(label)
        rf.set(l, tp - 20 * d, l + tw + 12 * d, tp)
        if (rf.top < content.top) rf.offset(0f, 20 * d)
        fill.color = Color.argb(190, 0, 0, 0)
        c.drawRoundRect(rf, 4 * d, 4 * d, fill)
        fill.color = col
        c.drawRect(rf.left, rf.top, rf.left + 3 * d, rf.bottom, fill)
        text.color = Color.WHITE
        c.drawText(label, rf.left + 7 * d, rf.bottom - 5 * d, text)

        drawPlate(c, t, l, rt, b)
    }

    private fun drawPlate(c: Canvas, t: TrackView, l: Float, rt: Float, b: Float) {
        val plate = t.plate ?: return
        text.typeface = mono
        text.textSize = 17 * d
        val pw = text.measureText(plate)
        val cx = (l + rt) / 2
        var top = b + 6 * d
        if (top + 30 * d > content.bottom) top = b - 36 * d
        rf.set(cx - pw / 2 - 10 * d, top, cx + pw / 2 + 10 * d + (if (t.logged) 16 * d else 0f), top + 28 * d)
        fill.color = Color.rgb(245, 245, 240)
        c.drawRoundRect(rf, 5 * d, 5 * d, fill)
        stroke.strokeWidth = 2.5f * d
        stroke.color = if (t.logged) Color.rgb(57, 220, 120) else Color.rgb(30, 30, 30)
        c.drawRoundRect(rf, 5 * d, 5 * d, stroke)
        text.color = Color.rgb(15, 25, 90)
        c.drawText(plate, rf.left + 10 * d, rf.bottom - 8 * d, text)
        if (t.logged) {
            fill.color = Color.rgb(57, 200, 110)
            c.drawCircle(rf.right - 12 * d, rf.centerY(), 5 * d, fill)
        }
        text.typeface = condensed
        text.color = Color.WHITE
    }

    // ---------------- alerts ----------------
    private fun drawAlerts(c: Canvas, r: FrameResult) {
        val now = SystemClock.uptimeMillis()
        val pulse = (0.6 + 0.4 * sin(now / 90.0)).toFloat()
        if (r.fcw) {
            fill.color = if (r.rear) Color.argb((190 * pulse).toInt(), 255, 140, 0) else Color.argb((200 * pulse).toInt(), 230, 20, 35)
            rf.set(content.left, content.top, content.right, content.top + 70 * d)
            c.drawRect(rf, fill)
            text.textSize = 44 * d
            text.color = Color.WHITE
            val s = if (r.rear) "CLOSE BEHIND" else "BRAKE"
            c.drawText(s, content.centerX() - text.measureText(s) / 2, rf.bottom - 16 * d, text)
        }
        if (r.ldw != 0) {
            val left = r.ldw == -1
            fill.color = Color.argb((170 * pulse).toInt(), 255, 140, 0)
            val x0 = if (left) content.left else content.right - 26 * d
            c.drawRect(x0, content.top, x0 + 26 * d, content.bottom, fill)
            text.textSize = 26 * d
            text.color = Color.rgb(255, 160, 0)
            val s = if (left) "◀ LANE" else "LANE ▶"
            val tx = if (left) content.left + 36 * d else content.right - 36 * d - text.measureText(s)
            c.drawText(s, tx, content.centerY(), text)
            text.color = Color.WHITE
        }
        if (r.fcw || r.ldw != 0) postInvalidateDelayed(60)
    }

    // ---------------- HUD ----------------
    private fun drawHud(c: Canvas, r: FrameResult?) {
        val sb = StringBuilder()
        sb.append(view).append("   ")
        net?.let { sb.append("WIFI ").append(it).append("   ") }
        sb.append(status)
        if (live) {
            sb.append("   ").append("%.1f fps".format(fps))
            if (r != null) sb.append("   det ").append(r.detMs).append(" ms")
            if (r != null && r.plateMs > 0) sb.append("   ocr ").append(r.plateMs).append(" ms")
        }
        if (!mph.isNaN()) sb.append("   ").append(mph.toInt()).append(" mph")
        if (r != null && !r.offsetM.isNaN() && abs(r.offsetM) < 2f) sb.append("   lane ").append("%+.2f m".format(-r.offsetM))
        text.typeface = condensed
        text.textSize = 15 * d
        val s = sb.toString()
        val tw = text.measureText(s)
        val x = content.left.coerceAtLeast(0f) + 10 * d
        val y = (if (r?.fcw == true) content.top + 76 * d else content.top.coerceAtLeast(0f) + 8 * d)
        rf.set(x, y, x + tw + 30 * d, y + 28 * d)
        fill.color = Color.argb(170, 0, 0, 0)
        c.drawRoundRect(rf, 6 * d, 6 * d, fill)
        fill.color = if (live) Color.rgb(255, 45, 59) else Color.GRAY
        c.drawCircle(x + 12 * d, y + 14 * d, 5 * d, fill)
        text.color = Color.WHITE
        c.drawText(s, x + 24 * d, y + 20 * d, text)

        val tst = toast
        if (tst != null && SystemClock.uptimeMillis() < toastUntil) {
            text.textSize = 18 * d
            val w = text.measureText(tst)
            rf.set(content.left + 10 * d, content.bottom - 48 * d, content.left + 34 * d + w, content.bottom - 10 * d)
            fill.color = Color.argb(200, 10, 40, 20)
            c.drawRoundRect(rf, 6 * d, 6 * d, fill)
            fill.color = Color.rgb(57, 220, 120)
            c.drawRect(rf.left, rf.top, rf.left + 4 * d, rf.bottom, fill)
            c.drawText(tst, rf.left + 14 * d, rf.bottom - 12 * d, text)
            postInvalidateDelayed(250)
        }
    }
}
