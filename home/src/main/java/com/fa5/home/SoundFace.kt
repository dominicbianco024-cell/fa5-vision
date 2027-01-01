package com.fa5.home

import com.redline.hu.gfx.Align
import com.redline.hu.gfx.C
import com.redline.hu.gfx.Face
import com.redline.hu.gfx.Gfx
import com.redline.hu.snd.ENGINES
import com.redline.hu.snd.EngineInfo
import com.redline.hu.snd.Fx
import com.redline.hu.snd.MY_K20
import com.redline.hu.snd.SoundTab
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Everything the sound page shows, filled in once per frame. */
class SoundState {
    var on = false; var error = ""
    var engine = 0
    var carRpm = 0f; var simRpm = 0f; var throttle = 0f; var load = 0f
    var redline = 8000; var tachMax = 9000
    var link = ""; var linkColor = C.DIMMER; var hz = 0f
    var out = ""
    var manual = false; var pedal = 0f; var level = 0f; var spool = 0f
    var vol = .8f; var mix = .8f
    val glow = FloatArray(12)          // per cylinder, 1 = just fired
    var fx = FloatArray(Fx.values().size) { Fx.values()[it].def(0) }      // the picked car's settings
    var tuning = false                 // TUNE page instead of the car list
    var tab = SoundTab.EXHAUST
    fun v(f: Fx) = fx[f.ordinal]
    /** The open tab, or the first one this car has. */
    fun shownTab() = SoundTab.of(engine).let { if (tab in it) tab else it[0] }
}

/** Draws the engine sound page in a 1280-wide virtual space. Pure drawing, so it can be previewed off the car. */
class SoundFace {
    val hits = ArrayList<Box>()
    var pressed = ""

    private fun px(r: Float, d: Float) = r * cos(Math.toRadians(d.toDouble())).toFloat()
    private fun py(r: Float, d: Float) = r * sin(Math.toRadians(d.toDouble())).toFloat()

    fun draw(g: Gfx, W: Float, H: Float, s: SoundState) {
        hits.clear()
        val e = ENGINES[s.engine]
        g.rect(0f, 0f, W, H, C.BG)
        val heat = (s.carRpm / s.redline).coerceIn(0f, 1f)
        g.radial(W * 0.17f, H * 0.52f, H * 0.95f, C.mix(0xFF14090B.toInt(), 0xFF3A0D10.toInt(), if (s.on) heat * heat else 0f), C.BG)

        val pad = 26f; val LW = 400f; val lx = pad
        header(g, W, pad, s)

        // ---- power pill, bottom left
        val pillH = 62f; val pillY = H - pad - pillH
        val on = s.on; val pr = pressed == "power"
        g.round(lx, pillY, LW, pillH, pillH / 2, if (on) C.RED else if (pr) 0xFF2A1114.toInt() else 0xFF1C0A0C.toInt())
        g.roundStroke(lx, pillY, LW, pillH, pillH / 2, 1.8f, C.RED)
        g.text(if (e.fxOnly) (if (on) "STOP EFFECTS" else "START EFFECTS") else if (on) "STOP ENGINE" else "START ENGINE", lx + LW / 2, pillY + pillH / 2 + 8, Face.COND_BOLD, 25f, C.TEXT, Align.CENTER, 0.14f)
        hits.add(Box("power", lx, pillY, LW, pillH))

        // ---- throttle and load bars
        val by = pillY - 48
        val boost = if (e.fxOnly) s.v(Fx.TURBO) > 0 || s.v(Fx.BOV) > 0 else e.config.contains("TURBO") || e.config.contains("SINGLE") || s.spool > 0.01f
        bar(g, lx, by, LW / 2 - 10, "THROTTLE", s.throttle, C.TEXT)
        bar(g, lx + LW / 2 + 10, by, LW / 2 - 10, if (boost) "BOOST" else "LOAD", if (boost) s.spool else s.load, C.RED)

        // ---- tach
        val top = pad + 66; val room = by - 18 - top
        val R = min(LW / 2 - 4, room / 2)
        tach(g, lx + LW / 2, top + R * 1.0f, R, s, e)

        // ---- engine cards
        val gx = lx + LW + 28; val gw = W - pad - gx; val gap = 12f
        val stripH = 138f; val stripY = H - pad - stripH
        val top0 = pad + 62
        if (s.tuning) tune(g, gx, top0, gw, stripY - 14 - top0, s)
        else {
            // my own engine sits on top: nothing simulated, just the add-ons
            val k20H = 50f; myEngine(g, gx, top0, gw, k20H, s)
            val gy = top0 + k20H + gap; val ch = (stripY - 18 - gy - gap * 2) / 3; val cw = (gw - gap * 3) / 4
            for (i in 0 until 12) card(g, gx + (i % 4) * (cw + gap), gy + (i / 4) * (ch + gap), cw, ch, i, s)
        }

        // ---- sliders + gas pad
        val padW = 176f; val sy2 = stripY + stripH / 2 + 4; val sw = (gw - padW - 24 - 24) / 2; val x2 = gx + sw + 24
        slider(g, "vol", "VOLUME", gx, stripY, sw, s.vol, "", "")
        slider(g, "mix", "MIX", x2, stripY, sw, s.mix, "CABIN", "TAILPIPE")
        if (s.tuning) {
            button(g, "reset:tab", "RESET ${s.shownTab().title}", gx, sy2 + 8, sw, 48f)
            button(g, "reset:car", "RESET ${e.code}", x2, sy2 + 8, sw, 48f)
        } else {
            fxSlider(g, if (e.fxOnly) Fx.BURBLE else Fx.EXH, if (e.fxOnly) "BURBLE" else "EXHAUST", gx, sy2, sw, s)
            fxSlider(g, Fx.POPS, "POPS + BANGS", x2, sy2, sw, s)
        }
        gas(g, W - pad - padW, stripY, padW, stripH, s)
    }

    private fun header(g: Gfx, W: Float, pad: Float, s: SoundState) {
        val on = pressed == "back"
        g.round(pad, pad - 4, 50f, 50f, 25f, if (on) 0xFF2A1114.toInt() else 0xFF131317.toInt()); g.roundStroke(pad, pad - 4, 50f, 50f, 25f, 1.5f, if (on) C.RED else 0xFF2A2A31.toInt())
        g.polyline(floatArrayOf(pad + 29, pad + 11, pad + 19, pad + 21, pad + 29, pad + 31), 3, 3.2f, C.TEXT)
        hits.add(Box("back", pad - 10, pad - 14, 70f, 70f))
        val x = pad + 66
        g.text("ENGINE SOUND", x, pad + 32, Face.COND_BLACK_IT, 36f, C.TEXT, Align.LEFT, 0.01f)
        val w = g.textWidth("ENGINE SOUND", Face.COND_BLACK_IT, 36f, 0.01f)
        for (i in 0 until 3) { val q = x + w + 12 + i * 11f; g.fillPoly(floatArrayOf(q + 8, pad + 5, q + 15, pad + 5, q + 7, pad + 33, q, pad + 33), 4, C.a(C.RED, 1f - i * 0.3f)) }

        // car list <-> tune
        val sx = pad + 428; val sw = 314f; val half = sw / 2
        g.round(sx, pad - 4, sw, 50f, 25f, 0xFF131317.toInt()); g.roundStroke(sx, pad - 4, sw, 50f, 25f, 1.5f, 0xFF2A2A31.toInt())
        for (i in 0..1) {
            val sel = s.tuning == (i == 1); val p = pressed == "mode:$i"
            if (sel || p) g.round(sx + 4 + i * half, pad, half - 8, 42f, 21f, if (sel) C.RED else 0xFF2A1114.toInt())
            g.text(if (i == 0) "CARS" else "TUNE", sx + half * i + half / 2, pad + 28, Face.COND_BOLD, 21f, if (sel) C.TEXT else C.DIM, Align.CENTER, 0.12f)
            hits.add(Box("mode:$i", sx + i * half, pad - 14, half, 66f))
        }

        // right side: menu, output, link
        var r = W - pad
        r -= 50; val m = pressed == "menu"
        g.round(r, pad - 4, 50f, 50f, 25f, if (m) 0xFF2A1114.toInt() else 0xFF131317.toInt()); g.roundStroke(r, pad - 4, 50f, 50f, 25f, 1.5f, if (m) C.RED else 0xFF2A2A31.toInt())
        for (i in -1..1) g.circle(r + 25, pad + 21 + i * 9f, 2.8f, C.TEXT)
        hits.add(Box("menu", r - 6, pad - 14, 66f, 70f))
        r = chip(g, "out", r - 12, pad, "OUT", s.out.ifEmpty { "HEAD UNIT" }, C.TEXT)
        val t = if (s.manual) "PEDAL" else s.link
        r = chip(g, "link", r - 10, pad, "", t + if (!s.manual && s.hz > 1) "  ${s.hz.roundToInt()} HZ" else "", if (s.manual) C.AMBER else s.linkColor)
        if (s.error.isNotEmpty()) g.text(s.error.take(40), W - pad, pad + 61, Face.SANS_SEMI, 11f, C.AMBER, Align.RIGHT, 0.08f)
    }

    private fun chip(g: Gfx, id: String, right: Float, pad: Float, key: String, v: String, col: Int): Float {
        val kw = if (key.isEmpty()) 18f else g.textWidth(key, Face.SANS_SEMI, 13f, 0.12f) + 10
        val w = kw + g.textWidth(v, Face.SANS_SEMI, 15f, 0.1f) + 34; val x = right - w; val on = pressed == id
        g.round(x, pad - 1, w, 44f, 22f, if (on) 0xFF2A1114.toInt() else 0xFF131317.toInt()); g.roundStroke(x, pad - 1, w, 44f, 22f, 1.5f, if (on) C.RED else 0xFF2A2A31.toInt())
        if (key.isEmpty()) g.circle(x + 21, pad + 21, 4.5f, col) else g.text(key, x + 17, pad + 26, Face.SANS_SEMI, 13f, C.DIMMER, Align.LEFT, 0.12f)
        g.text(v, x + 17 + kw, pad + 26.5f, Face.SANS_SEMI, 15f, if (key.isEmpty()) C.TEXT else col, Align.LEFT, 0.1f)
        hits.add(Box(id, x, pad - 10, w, 62f)); return x
    }

    private fun bar(g: Gfx, x: Float, y: Float, w: Float, label: String, v: Float, col: Int) {
        g.text(label, x, y + 8, Face.SANS_SEMI, 12.5f, C.DIMMER, Align.LEFT, 0.16f)
        g.text("${(v * 100).roundToInt()}", x + w, y + 9, Face.COND_SEMI, 19f, C.DIM, Align.RIGHT)
        g.round(x, y + 17, w, 7f, 3.5f, C.TRACK)
        if (v > 0.02f) g.round(x, y + 17, max(7f, w * v.coerceIn(0f, 1f)), 7f, 3.5f, col)
    }

    private fun tach(g: Gfx, cx: Float, cy: Float, R: Float, s: SoundState, e: EngineInfo) {
        val st = 140f; val sw = 260f; val mx = s.tachMax.toFloat()
        g.save(); g.translate(cx, cy)
        val red = s.redline / mx
        g.cached("snd-tach-${s.tachMax}-${s.redline}-${R.toInt()}", -R * 1.02f, -R * 1.02f, R * 2.04f, R * 2.04f) { q ->
            q.translate(R * 1.02f, R * 1.02f)
            q.radial(0f, 0f, R * 1.02f, 0xFF0D0D10.toInt(), 0xFF030304.toInt())
            q.ring(0f, 0f, R, R * 0.014f, 0xFF26262C.toInt())
            q.arc(0f, 0f, R * 0.9f, st, sw, R * 0.07f, C.TRACK)
            q.arc(0f, 0f, R * 0.9f, st + sw * red, sw * (1 - red), R * 0.07f, 0xFF5A1015.toInt())
            val n = s.tachMax / 1000
            for (i in 0..n * 5) {
                val f = i / (n * 5f); val a = st + sw * f; val rd = f >= red - 0.001f
                if (i % 5 == 0) {
                    q.line(px(R * 0.70f, a), py(R * 0.70f, a), px(R * 0.82f, a), py(R * 0.82f, a), R * 0.02f, if (rd) C.RED else C.TICK, false)
                    q.text("${i / 5}", px(R * 0.58f, a), py(R * 0.58f, a) + R * 0.045f, Face.COND_SEMI, R * 0.135f, if (rd) C.RED else 0xFFB4B4BA.toInt())
                } else q.line(px(R * 0.77f, a), py(R * 0.77f, a), px(R * 0.82f, a), py(R * 0.82f, a), R * 0.009f, if (rd) C.RED else 0xFF55555C.toInt(), false)
            }
        }
        val f = (s.carRpm / mx).coerceIn(0f, 1f); val a = st + sw * f
        val hot = s.carRpm >= s.redline - 400
        g.arc(0f, 0f, R * 0.9f, st, sw * f, R * 0.07f, if (hot) C.RED else 0xFFEDEDEF.toInt())
        g.line(px(R * 0.40f, a), py(R * 0.40f, a), px(R * 0.95f, a), py(R * 0.95f, a), R * 0.05f, 0xAA000000.toInt(), true)
        g.line(px(R * 0.42f, a), py(R * 0.42f, a), px(R * 0.95f, a), py(R * 0.95f, a), R * 0.028f, C.RED, true)
        val shown = if (s.carRpm < 50) "0" else "%,d".format((s.carRpm / 10).roundToInt() * 10)
        g.text(shown, 0f, R * 0.10f, Face.COND_BOLD, R * 0.36f, if (hot) C.RED else C.TEXT)
        g.text("RPM", 0f, R * 0.235f, Face.SANS_SEMI, R * 0.072f, C.DIMMER, Align.CENTER, 0.3f)
        // what you're hearing
        g.text(e.code, 0f, R * 0.60f, Face.COND_BLACK_IT, R * 0.20f, C.TEXT)
        g.text(if (e.fxOnly) "ADD-ONS ONLY" else if (s.simRpm < 50) "READY" else "%,d RPM".format((s.simRpm / 10).roundToInt() * 10), 0f, R * 0.735f, Face.COND_SEMI, R * 0.105f, C.RED, Align.CENTER, 0.06f)
        g.restore()
    }

    private fun myEngine(g: Gfx, x: Float, y: Float, w: Float, h: Float, s: SoundState) {
        val e = ENGINES[MY_K20]; val sel = s.engine == MY_K20; val on = pressed == "eng:$MY_K20"
        g.round(x, y, w, h, 18f, if (sel) 0xFF260B0E.toInt() else if (on) 0xFF1E0D0F.toInt() else 0xFF101014.toInt())
        g.roundStroke(x, y, w, h, 18f, if (sel) 2.4f else 1.4f, if (sel || on) C.RED else 0xFF26262C.toInt())
        g.text(e.code, x + 15, y + 36, Face.COND_BLACK_IT, 32f, if (sel) C.TEXT else 0xFFDADADD.toInt(), Align.LEFT, 0.01f)
        val tx = x + 15 + g.textWidth(e.code, Face.COND_BLACK_IT, 32f, 0.01f) + 20
        g.text(e.car, tx, y + 22, Face.SANS_SEMI, 13f, if (sel) C.TEXT else C.DIM, Align.LEFT, 0.05f)
        g.text(e.config, tx, y + 39, Face.SANS_MED, 11.5f, if (sel) C.RED else C.DIMMER, Align.LEFT, 0.06f)
        hits.add(Box("eng:$MY_K20", x, y, w, h))
        var r = x + w - 12
        // what's switched on
        if (sel) for (t in SoundTab.of(MY_K20).reversed()) {
            val name = t.title.substringBefore(" "); val lit = s.v(t.level) > 0; val tw = g.textWidth(name, Face.SANS_SEMI, 11.5f, 0.08f) + 18
            r -= tw
            g.round(r, y + 12, tw, 26f, 13f, if (lit) (if (sel) 0xFF6A1016.toInt() else 0xFF3A1216.toInt()) else 0xFF17171B.toInt())
            g.text(name, r + tw / 2, y + 29.5f, Face.SANS_SEMI, 11.5f, if (lit) C.TEXT else 0xFF55555C.toInt(), Align.CENTER, 0.08f)
            r -= 6
        }
    }

    private fun card(g: Gfx, x: Float, y: Float, w: Float, h: Float, i: Int, s: SoundState) {
        val e = ENGINES[i]; val sel = i == s.engine; val on = pressed == "eng:$i"
        g.round(x, y, w, h, 18f, if (sel) 0xFF260B0E.toInt() else if (on) 0xFF1E0D0F.toInt() else 0xFF101014.toInt())
        g.roundStroke(x, y, w, h, 18f, if (sel) 2.4f else 1.4f, if (sel || on) C.RED else 0xFF26262C.toInt())
        val tight = h < 92f                              // shorter screens
        g.text(e.code, x + 15, y + (if (tight) 30f else 37f), Face.COND_BLACK_IT, if (tight) 27f else 32f, if (sel) C.TEXT else 0xFFDADADD.toInt(), Align.LEFT, 0.01f)
        g.text(e.car, x + 16, y + h - (if (tight) 29f else 32f), Face.SANS_SEMI, 13f, if (sel) C.TEXT else C.DIM, Align.LEFT, 0.05f)
        g.text(e.config, x + 16, y + h - (if (tight) 12f else 14f), Face.SANS_MED, 11.5f, if (sel) C.RED else C.DIMMER, Align.LEFT, 0.06f)
        layout(g, x + w - 16, y + (if (tight) 21f else 27f), e.layout, if (sel && s.on) s.glow else null, sel)
        hits.add(Box("eng:$i", x, y, w, h))
    }

    /** Top-down cylinder map; each one lights when it fires. Right edge at x, centred on y. */
    private fun layout(g: Gfx, x: Float, y: Float, l: EngineInfo.Layout, glow: FloatArray?, sel: Boolean) {
        val (cols, rows) = when (l) {
            EngineInfo.Layout.I4 -> 4 to 1; EngineInfo.Layout.I6 -> 6 to 1; EngineInfo.Layout.FLAT4 -> 2 to 2; EngineInfo.Layout.FLAT6 -> 3 to 2
            EngineInfo.Layout.V8 -> 4 to 2; EngineInfo.Layout.V10 -> 5 to 2; EngineInfo.Layout.V12 -> 6 to 2; EngineInfo.Layout.ROTOR2 -> 2 to 1
        }
        val r = if (l == EngineInfo.Layout.ROTOR2) 8f else 4.1f; val dx = r * 2 + 3.2f
        val dy = if (l == EngineInfo.Layout.FLAT4 || l == EngineInfo.Layout.FLAT6) 9.5f else 6.2f
        for (c in 0 until cols) for (k in 0 until rows) {
            val n = c * rows + k; val cx = x - r - (cols - 1 - c) * dx; val cy = if (rows == 1) y else y + (if (k == 0) -dy else dy)
            val f = glow?.getOrNull(n) ?: 0f
            val base = if (sel) 0xFF6A2A2E.toInt() else 0xFF3A3A42.toInt()
            if (f > 0.05f) g.circle(cx, cy, r + 4 * f, C.a(C.RED, 0.28f * f))
            if (l == EngineInfo.Layout.ROTOR2) {
                val a0 = -90f + n * 60
                g.fillPoly(floatArrayOf(cx + px(r, a0), cy + py(r, a0), cx + px(r, a0 + 120), cy + py(r, a0 + 120), cx + px(r, a0 + 240), cy + py(r, a0 + 240)), 3, C.mix(base, C.RED, f))
            } else g.circle(cx, cy, r, C.mix(base, C.RED, f))
        }
    }

    /** One tab per sound, and that sound's own sliders. */
    private fun tune(g: Gfx, x: Float, y: Float, w: Float, h: Float, s: SoundState) {
        val tabs = SoundTab.of(s.engine); val open = s.shownTab()
        val cols = if (tabs.size > 6) 4 else 3; val gap = 8f; val tw = (w - gap * (cols - 1)) / cols; val th = 48f
        for ((i, t) in tabs.withIndex()) {
            val tx = x + (i % cols) * (tw + gap); val ty = y + (i / cols) * (th + gap); val sel = t == open; val p = pressed == "tab:${t.name}"; val lv = s.v(t.level)
            g.round(tx, ty, tw, th, 15f, if (sel) 0xFF3A0D11.toInt() else if (p) 0xFF1E0D0F.toInt() else 0xFF131317.toInt())
            g.roundStroke(tx, ty, tw, th, 15f, if (sel) 2.2f else 1.4f, if (sel || p) C.RED else 0xFF2A2A31.toInt())
            g.text(t.title, tx + 15, ty + 31, Face.COND_BOLD, 20f, if (sel) C.TEXT else if (lv > 0) 0xFFD2D2D6.toInt() else C.DIMMER, Align.LEFT, 0.04f)
            g.text(shown(t.level, lv, s.engine), tx + tw - 14, ty + 30.5f, Face.COND_SEMI, 17f, if (lv <= 0) 0xFF55555C.toInt() else if (sel) C.TEXT else C.DIM, Align.RIGHT)
            hits.add(Box("tab:${t.name}", tx - 2, ty - 4, tw + 4, th + 8))
        }
        val rows0 = (tabs.size + cols - 1) / cols; val py = y + rows0 * (th + gap) + 4; val ph = y + h - py
        g.round(x, py, w, ph, 18f, 0xFF0E0E11.toInt()); g.roundStroke(x, py, w, ph, 18f, 1.4f, 0xFF26262C.toInt())

        // sliders in two columns; on/off switches share one cell
        val sl = open.all.filter { it.kind != Fx.Kind.SWITCH }; val sw = open.all.filter { it.kind == Fx.Kind.SWITCH }
        val cells = sl.size + (if (sw.isEmpty()) 0 else 1); val rows = (cells + 1) / 2
        val inX = 24f; val cg = 40f; val cw = (w - inX * 2 - cg) / 2
        val rh = min(88f, (ph - 20) / rows); val y0 = py + (ph - rh * rows) / 2 + (rh - 54) / 2
        for ((i, f) in sl.withIndex()) fxSlider(g, f, name(open, f, s.engine), x + inX + (i % 2) * (cw + cg), y0 + (i / 2) * rh, cw, s)
        if (sw.isNotEmpty()) {
            val i = sl.size; val cx = x + inX + (i % 2) * (cw + cg); val cy = y0 + (i / 2) * rh
            val bov = open == SoundTab.BLOWOFF; val n = if (bov) 2 else sw.size; val bw = (cw - 8f * (n - 1)) / n
            g.text(if (bov) "STYLE" else "PLAY ON", cx, cy + 11, Face.SANS_SEMI, 13f, C.DIM, Align.LEFT, 0.16f)
            for (k in 0 until n) {
                val bx = cx + k * (bw + 8)
                if (bov) toggle(g, "bov:$k", if (k == 0) "PSSH" else "STU-TU-TU", bx, cy + 19, bw, 38f, (s.v(Fx.FLUTTER) > .5f) == (k == 1), false)
                else toggle(g, "tg:${sw[k].key}", when (sw[k]) { Fx.ON_DECEL, Fx.P_DECEL -> "DECEL"; Fx.ON_LIMIT -> "LIMITER"; else -> if (n > 2) "SHIFTS" else "SHIFTS + REVS" }, bx, cy + 19, bw, 38f, s.v(sw[k]) > .5f)
            }
        }
    }

    private fun name(t: SoundTab, f: Fx, engine: Int) = when (f) {
        Fx.BASS -> "BASS"; Fx.GROWL -> "GROWL"; Fx.RASP -> "RASP"; Fx.ROUGH -> "ROUGHNESS"
        Fx.B_AGGRO -> "AGGRESSION"; Fx.B_RPM, Fx.P_RPM -> "STARTS AT"; Fx.B_SECS -> "LASTS"; Fx.B_TONE, Fx.I_TONE -> "TONE"; Fx.S_PITCH -> "PITCH"
        Fx.P_RATE -> "HOW OFTEN"; Fx.P_BANG -> "BANG SIZE"; Fx.T_SIZE -> "TURBO SIZE"
        Fx.VALVES -> "VALVETRAIN"; Fx.STARTER -> "STARTER MOTOR"; Fx.GEAR -> if (t == SoundTab.GEARS) "LOUDNESS" else "GEAR WHINE"
        else -> if (t.level == f && engine != MY_K20 && f.def(engine) == 0f) "LOUDNESS  (ADD-ON)" else "LOUDNESS"
    }

    private fun shown(f: Fx, v: Float, engine: Int): String = when (f.kind) {
        Fx.Kind.RPM -> "%,d".format(v.roundToInt())
        Fx.Kind.SECS -> if (v > 5.9f) "WHOLE DECEL" else "%.1f s".format(v)
        Fx.Kind.TONE -> if (v < .4f) "DEEP" else if (v > .6f) "SHARP" else "MID"
        Fx.Kind.SIZE -> if (v < .4f) "SMALL" else if (v > .6f) "BIG" else "MID"
        Fx.Kind.TRIM -> ((v - .5f) * 200).roundToInt().let { if (it == 0) "STOCK" else if (it > 0) "+$it" else "$it" }
        else -> if (v <= 0f) "OFF" else if (f.real(engine)) "${(v * 200).roundToInt()}%" else "${(v * 100).roundToInt()}"
    }

    private fun button(g: Gfx, id: String, label: String, x: Float, y: Float, w: Float, h: Float) {
        val p = pressed == id
        g.round(x, y, w, h, h / 2, if (p) 0xFF2A1114.toInt() else 0xFF131317.toInt()); g.roundStroke(x, y, w, h, h / 2, 1.6f, if (p) C.RED else 0xFF34343B.toInt())
        g.text(label, x + w / 2, y + h / 2 + 7, Face.COND_BOLD, 19f, C.DIM, Align.CENTER, 0.08f)
        hits.add(Box(id, x, y - 4, w, h + 8))
    }

    private fun toggle(g: Gfx, id: String, label: String, x: Float, y: Float, w: Float, h: Float, on: Boolean, lamp: Boolean = true) {
        g.round(x, y, w, h, h / 2, if (on) 0xFF3A0D11.toInt() else 0xFF17171B.toInt()); g.roundStroke(x, y, w, h, h / 2, 1.7f, if (on || pressed == id) C.RED else 0xFF2E2E35.toInt())
        val tw = g.textWidth(label, Face.COND_BOLD, 18f, 0.05f); val lx = if (lamp) 18f else 0f; val sx = x + (w - tw - lx) / 2
        if (lamp) g.circle(sx + 4, y + h / 2, 4.5f, if (on) C.RED else 0xFF3A3A42.toInt())
        g.text(label, sx + lx, y + h / 2 + 6.5f, Face.COND_BOLD, 18f, if (on) C.TEXT else C.DIMMER, Align.LEFT, 0.05f)
        hits.add(Box(id, x, y - 6, w, h + 12))
    }

    private fun fxSlider(g: Gfx, f: Fx, label: String, x: Float, y: Float, w: Float, s: SoundState) {
        val d = f.norm(f.def(s.engine)); val kx = x + 12 + (w - 24) * d
        g.round(kx - 1.25f, y + 29, 2.5f, 24f, 1.2f, 0xFF5A5A62.toInt())          // where it sits from stock
        slider(g, "fx:${f.key}", label, x, y, w, f.norm(s.v(f)), "", "", shown(f, s.v(f), s.engine))
    }

    private fun slider(g: Gfx, id: String, label: String, x: Float, y: Float, w: Float, v: Float, lo: String, hi: String, shown: String? = null) {
        val on = pressed == "sl:$id"
        g.text(label, x, y + 15, Face.SANS_SEMI, 13f, C.DIM, Align.LEFT, 0.16f)
        g.text(shown ?: if (hi.isEmpty()) "${(v * 100).roundToInt()}" else if (v < 0.35f) lo else if (v > 0.65f) hi else "BLEND", x + w, y + 16, Face.COND_SEMI, 19f, if (on) C.RED else C.TEXT, Align.RIGHT, if (hi.isEmpty()) 0f else 0.06f)
        val ty = y + 36
        g.round(x, ty, w, 10f, 5f, C.TRACK); val kx = x + 12 + (w - 24) * v.coerceIn(0f, 1f)
        g.round(x, ty, max(10f, kx - x), 10f, 5f, C.RED)
        g.circle(kx, ty + 5, if (on) 15f else 12.5f, C.TEXT); g.circle(kx, ty + 5, 4f, C.BG)
        hits.add(Box("sl:$id", x - 8, y + 4, w + 16, 62f))
    }

    private fun gas(g: Gfx, x: Float, y: Float, w: Float, h: Float, s: SoundState) {
        val on = s.pedal > 0.01f
        g.round(x, y, w, h, 20f, 0xFF121216.toInt())
        if (on) { g.save(); g.clipRect(x, y + h * (1 - s.pedal), w, h * s.pedal); g.round(x, y, w, h, 20f, 0xFF7A1218.toInt()); g.restore() }
        for (i in 0 until 5) { val ly = y + 26 + i * (h - 74) / 4; g.round(x + 30, ly, w - 60, 5f, 2.5f, if (on && (y + h - ly) / h <= s.pedal) 0xFFFFB4B4.toInt() else 0xFF34343B.toInt()) }
        g.roundStroke(x, y, w, h, 20f, if (on) 2.4f else 1.6f, if (on) C.RED else 0xFF34343B.toInt())
        g.text("GAS", x + w / 2, y + h - 17, Face.COND_BOLD, 24f, C.TEXT, Align.CENTER, 0.16f)
        hits.add(Box("gas", x, y - 10, w, h + 20))
    }
}
