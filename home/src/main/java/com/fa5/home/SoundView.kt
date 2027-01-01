package com.fa5.home

import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import com.redline.hu.gfx.AndroidGfx
import com.redline.hu.snd.ENGINES
import com.redline.hu.snd.Fx

/** The engine sound page: picks engines, drags sliders, and a gas pad you can hold while touching anything else. */
class SoundView(ctx: Context, private val ctl: RedlineCtl) : View(ctx) {
    var onTap: (String) -> Unit = {}
    val face = SoundFace()
    val st = SoundState()
    private val g = AndroidGfx(ctx.assets)
    private var k = 1f
    private var last = 0L
    private var gasId = -1                     // finger on the gas
    private var mainId = -1; private var downHit = ""

    override fun onDraw(c: Canvas) {
        k = width / 1280f
        val now = System.currentTimeMillis(); val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceIn(0.001f, 0.1f); last = now
        val a = ctl.audio; val b = ctl.snd
        ctl.frame(now); ctl.soundFrame(now)
        st.on = a.running; st.error = a.error.ifEmpty { a.note }; st.engine = b.engine; st.carRpm = b.carRpm; st.simRpm = if (a.running) b.rpm else 0f
        st.throttle = b.throttle; st.load = b.load; st.redline = b.car.redline; st.tachMax = b.car.tachMax
        st.link = ctl.ui.linkText; st.linkColor = ctl.ui.linkColor; st.hz = ctl.ui.linkHz; st.out = a.outName
        st.manual = b.manual; st.pedal = b.pedal; st.spool = a.spool
        st.vol = a.volume; st.mix = a.mix
        a.fx.copyInto(st.fx)
        val f = a.fired; a.fired = 0
        for (i in st.glow.indices) st.glow[i] = (st.glow[i] - dt * 9f).coerceAtLeast(0f)
        ENGINES[b.engine].fires.forEachIndexed { i, pos -> if (f shr i and 1 != 0) st.glow[pos] = 1f }
        g.c = c; g.baseScale = k
        c.save(); c.scale(k, k)
        face.draw(g, 1280f, height / k, st)
        c.restore()
        if (visibility == VISIBLE) postInvalidateOnAnimation()
    }

    private fun hit(x: Float, y: Float) = face.hits.lastOrNull { it.has(x, y) }

    private fun slide(id: String, x: Float) {
        val b = face.hits.firstOrNull { it.id == id } ?: return
        val v = ((x - b.x - 20) / (b.w - 40)).coerceIn(0f, 1f); val a = ctl.audio
        when (id) {
            "sl:vol" -> a.volume = v; "sl:mix" -> a.mix = v
            else -> Fx.values().firstOrNull { "sl:fx:${it.key}" == id }?.let { a.fx[it.ordinal] = it.from(v) }
        }
    }
    private fun gas(y: Float) { val b = face.hits.firstOrNull { it.id == "gas" } ?: return; ctl.snd.pedal = ((b.y + b.h - y) / b.h * 1.15f).coerceIn(0.12f, 1f) }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex; val id = e.getPointerId(i); val x = e.getX(i) / k; val y = e.getY(i) / k
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val h = hit(x, y)?.id ?: return true
                if (h == "gas") { gasId = id; gas(y); if (!ctl.audio.running) onTap("gas:start") }
                else if (mainId < 0) { mainId = id; downHit = h; face.pressed = h; if (h.startsWith("sl:")) slide(h, x) }
            }
            MotionEvent.ACTION_MOVE -> for (p in 0 until e.pointerCount) {
                val q = e.getPointerId(p)
                if (q == gasId) gas(e.getY(p) / k) else if (q == mainId && downHit.startsWith("sl:")) slide(downHit, e.getX(p) / k)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (id == gasId) { gasId = -1; ctl.snd.pedal = 0f }
                if (id == mainId) {
                    val h = downHit; mainId = -1; downHit = ""; face.pressed = ""
                    if (h.startsWith("sl:")) ctl.audio.save() else if (hit(x, y)?.id == h) onTap(h)
                }
            }
            MotionEvent.ACTION_CANCEL -> { gasId = -1; mainId = -1; downHit = ""; face.pressed = ""; ctl.snd.pedal = 0f }
        }
        return true
    }
}
