package com.fa5.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import com.redline.hu.gfx.AndroidGfx
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class HomeView(ctx: Context) : View(ctx) {
    val face = HomeFace()
    var tiles: List<Tile> = emptyList()
    var tileIcons: Map<Int, Drawable> = emptyMap()
    var logo: Bitmap? = null
    var onTap: (String) -> Unit = {}
    var onHold: (String) -> Unit = {}
    var paused = false
    /** Engine sound level, or negative when it's off. */
    var soundMeter: () -> Float = { -1f }

    private val g = AndroidGfx(ctx.assets)
    private var k = 1f
    private var downId = ""
    private var held = false
    private val dateFmt = SimpleDateFormat("EEE  ·  MMM d", Locale.US)
    private val hold = Runnable { if (downId.isNotEmpty()) { held = true; val id = downId; face.pressed = ""; invalidate(); onHold(id) } }
    private val rf = RectF()

    override fun onDraw(c: Canvas) {
        k = width / 1280f
        val H = height / k
        val cal = Calendar.getInstance()
        val is24 = android.text.format.DateFormat.is24HourFormat(context)
        val h = if (is24) cal.get(Calendar.HOUR_OF_DAY) else (cal.get(Calendar.HOUR).let { if (it == 0) 12 else it })
        val time = "$h:" + String.format(Locale.US, "%02d", cal.get(Calendar.MINUTE))
        val ampm = if (is24) "" else if (cal.get(Calendar.AM_PM) == Calendar.AM) "AM" else "PM"
        val sec = cal.get(Calendar.SECOND) + cal.get(Calendar.MILLISECOND) / 1000f
        face.customLogo = logo != null
        val lv = soundMeter(); face.soundOn = lv >= 0; face.soundLevel = lv.coerceAtLeast(0f)
        g.c = c; g.baseScale = k
        c.save(); c.scale(k, k)
        face.draw(g, 1280f, H, tiles, time, ampm, dateFmt.format(cal.time).uppercase(Locale.US), sec)
        for (b in face.icons) {
            val d = tileIcons[b.id.toInt()] ?: continue
            d.setBounds(b.x.toInt(), b.y.toInt(), (b.x + b.w).toInt(), (b.y + b.h).toInt()); d.draw(c)
        }
        logo?.let { bm ->
            val lb = face.logoBox
            val s = minOf(lb.w / bm.width, lb.h / bm.height)
            val w = bm.width * s; val hh = bm.height * s
            rf.set(lb.x + (lb.w - w) / 2, lb.y + (lb.h - hh) / 2, lb.x + (lb.w + w) / 2, lb.y + (lb.h + hh) / 2)
            c.drawBitmap(bm, null, rf, null)
        }
        c.restore()
        if (!paused) postInvalidateDelayed(50)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x / k; val y = e.y / k
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downId = face.hits.lastOrNull { it.has(x, y) }?.id ?: ""
                held = false
                face.pressed = downId
                removeCallbacks(hold); if (downId.isNotEmpty()) postDelayed(hold, 550)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (downId.isNotEmpty() && face.hits.none { it.id == downId && it.has(x, y) }) { cancel() }
            MotionEvent.ACTION_UP -> {
                val id = downId; val wasHeld = held
                cancel()
                if (id.isNotEmpty() && !wasHeld) onTap(id)
            }
            MotionEvent.ACTION_CANCEL -> cancel()
        }
        return true
    }

    private fun cancel() { removeCallbacks(hold); downId = ""; face.pressed = ""; invalidate() }
}
