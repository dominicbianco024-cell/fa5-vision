package com.redline.hu.ui

import com.redline.hu.core.Brain
import com.redline.hu.core.DtcText
import com.redline.hu.core.Sig
import com.redline.hu.gfx.Align
import com.redline.hu.gfx.C
import com.redline.hu.gfx.Face
import com.redline.hu.gfx.Gfx
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The whole head-unit screen, laid out in a virtual landscape space (about 1280 x 720). */
object Hud {
    const val TOP = 66f
    const val BOT = 60f

    fun draw(g: Gfx, W: Float, H: Float, s: Snap, ui: Ui) {
        ui.hits.clear()
        g.rect(0f, 0f, W, H, C.BG)
        g.radial(W / 2, H * 0.55f, max(W, H) * 0.62f, 0xFF120A0B.toInt(), C.BG)
        val t = (s.now - ui.t0) / 1000f
        if (t < 1.3f) { boot(g, W, H, t); return }

        when (ui.page) {
            0 -> dash(g, W, H, s, ui)
            1 -> gauges(g, W, H, s, ui)
            2 -> track(g, W, H, s, ui)
            3 -> data(g, W, H, s, ui)
            4 -> codes(g, W, H, s, ui)
        }
        if (ui.page >= 2 && takeover(s, ui) >= 0f) {
            // VTEC banner on pages without a tach
            val a = 1f - takeover(s, ui) / 1.3f
            g.round(W / 2 - 120, TOP + 8, 240f, 54f, 27f, C.a(C.RED, 0.95f * a + 0.05f))
            g.text("VTEC", W / 2, TOP + 50, Face.COND_BLACK_IT, 44f, C.a(C.TEXT, a), Align.CENTER, 0.02f)
        }
        topBar(g, W, s, ui)
        tabs(g, W, H, ui)
        if (ui.toast.isNotEmpty() && s.now < ui.toastUntil) {
            val tw = g.textWidth(ui.toast, Face.SANS_SEMI, 22f) + 56
            g.round(W / 2 - tw / 2, H - BOT - 74, tw, 50f, 25f, 0xF01A1A1F.toInt())
            g.text(ui.toast, W / 2, H - BOT - 41, Face.SANS_SEMI, 22f, C.TEXT)
        }
    }

    /** Seconds into a VTEC takeover, or -1. */
    private fun takeover(s: Snap, ui: Ui): Float {
        val at = s.brain.vtecEventAt
        if (ui.vtecMode != 2 || at == 0L) return -1f
        val t = (s.now - at) / 1000f
        return if (t in 0f..1.3f) t else -1f
    }

    // ------------------------------------------------------------------ chrome

    fun logo(g: Gfx, x: Float, y: Float, k: Float) {
        // tach mark
        val cx = x + 20 * k; val cy = y + 26 * k
        g.arc(cx, cy, 17 * k, 160f, 220f, 3.2f * k, 0xFFD8D8DC.toInt())
        g.arc(cx, cy, 17 * k, 335f, 45f, 3.2f * k, C.RED)
        g.line(cx, cy, cx + 13 * k, cy - 9 * k, 3f * k, C.RED, true)
        g.circle(cx, cy, 3.2f * k, C.TEXT)
        g.text("REDLINE", x + 44 * k, y + 30 * k, Face.COND_BLACK_IT, 33 * k, C.TEXT, Align.LEFT, 0.02f)
        g.text("INSTRUMENTS", x + 46 * k, y + 44 * k, Face.SANS_SEMI, 9.5f * k, C.RED, Align.LEFT, 0.42f)
    }

    private fun boot(g: Gfx, W: Float, H: Float, t: Float) {
        val R = min(W, H) * 0.3f
        g.save(); g.translate(W / 2, H / 2 - 20)
        val f = min(1f, t / 0.9f)
        g.arc(0f, 0f, R, 160f, 220f * f, R * 0.05f, 0xFF2A2A30.toInt())
        if (f > 0.75f) g.arc(0f, 0f, R, 335f, 45f * ((f - 0.75f) / 0.25f), R * 0.05f, C.RED)
        val a = Math.toRadians((160 + 220 * f).toDouble())
        g.line(0f, 0f, (R * 0.8f * Math.cos(a)).toFloat(), (R * 0.8f * Math.sin(a)).toFloat(), R * 0.04f, C.RED, true)
        g.circle(0f, 0f, R * 0.06f, C.TEXT)
        g.text("REDLINE", 0f, R * 0.62f, Face.COND_BLACK_IT, R * 0.5f, C.a(C.TEXT, f), Align.CENTER, 0.02f)
        g.text("INSTRUMENTS", 0f, R * 0.82f, Face.SANS_SEMI, R * 0.1f, C.a(C.RED, f), Align.CENTER, 0.5f)
        g.restore()
    }

    private fun topBar(g: Gfx, W: Float, s: Snap, ui: Ui) {
        g.vgrad(0f, 0f, W, TOP, 0xFF0B0B0D.toInt(), C.a(C.BG, 0f))
        logo(g, 20f, 8f, 1f)
        hit(ui, "logo", 10f, 0f, 220f, TOP)

        // right side: settings, CarPlay, clock, status (laid out right to left)
        var x = W - 18f
        x -= 52f; gear(g, x + 26, 33f, 15f, if (pressed(ui, "settings", s.now)) C.RED else C.DIM)
        hit(ui, "settings", x - 4, 4f, 60f, TOP - 8)
        x -= 14f
        val cpW = g.textWidth("CARPLAY", Face.SANS_SEMI, 17f, 0.12f) + 34
        x -= cpW
        button(g, ui, s.now, "carplay", x, 13f, cpW, 40f, "CARPLAY", 17f)
        x -= 16f
        g.text(ui.clock, x, 42f, Face.COND_SEMI, 30f, C.TEXT, Align.RIGHT)
        x -= g.textWidth(ui.clock, Face.COND_SEMI, 30f) + 18f
        val label = ui.linkText + if (ui.linkHz > 0.5f) "  ${Math.round(ui.linkHz)} Hz" else ""
        val lw = g.textWidth(label, Face.SANS_SEMI, 15f, 0.12f) + 44
        x -= lw
        g.round(x, 15f, lw, 36f, 18f, C.a(ui.linkColor, 0.14f))
        g.roundStroke(x, 15f, lw, 36f, 18f, 1.5f, C.a(ui.linkColor, 0.55f))
        val pulse = if (ui.linkText == "LIVE") 1f else 0.4f + 0.6f * abs(sin(s.now / 300.0)).toFloat()
        g.circle(x + 19, 33f, 5.5f, C.a(ui.linkColor, pulse))
        g.text(label, x + 31, 38.5f, Face.SANS_SEMI, 15f, C.TEXT, Align.LEFT, 0.12f)
        hit(ui, "status", x, 8f, lw, TOP - 16)

        // shift light bar in the space that's left
        val left = 215f; val right = x - 28f
        val n = 15
        val span = min(560f, right - left - 24f)
        if (span > 150f) {
            val x0 = (left + right) / 2 - span / 2
            val rr = min(8.5f, span / (n - 1) * 0.36f)
            for (i in 0 until n) {
                val lx = x0 + span * i / (n - 1)
                val lit = s.shift * n > i + 0.01f
                val col = when {
                    s.shiftFlash -> if ((s.now / 90) % 2 == 0L) C.RED else C.BLUE
                    !lit -> 0xFF1C1C21.toInt()
                    i < 6 -> C.GREEN
                    i < 11 -> C.YELLOW
                    else -> C.RED
                }
                if (lit || s.shiftFlash) g.circle(lx, 31f, rr * 1.75f, C.a(col, 0.16f))
                g.circle(lx, 31f, rr, col)
            }
        }
    }

    private fun gear(g: Gfx, cx: Float, cy: Float, r: Float, col: Int) {
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            g.line(cx + (r * 0.55f * Math.cos(a)).toFloat(), cy + (r * 0.55f * Math.sin(a)).toFloat(),
                cx + (r * Math.cos(a)).toFloat(), cy + (r * Math.sin(a)).toFloat(), r * 0.32f, col, false)
        }
        g.ring(cx, cy, r * 0.62f, r * 0.3f, col)
    }

    private fun tabs(g: Gfx, W: Float, H: Float, ui: Ui) {
        val y = H - BOT
        g.vgrad(0f, y - 10, W, BOT + 10, C.a(C.BG, 0f), 0xFF0B0B0D.toInt())
        val n = Ui.PAGES.size
        val tw = min(190f, (W - 80) / n)
        val x0 = W / 2 - tw * n / 2
        for ((i, name) in Ui.PAGES.withIndex()) {
            val x = x0 + i * tw
            val on = i == ui.page
            g.text(name, x + tw / 2, y + 33, Face.SANS_SEMI, 18f, if (on) C.TEXT else C.DIMMER, Align.CENTER, 0.16f)
            if (on) g.round(x + tw / 2 - 22, y + 44, 44f, 6f, 3f, C.RED)
            hit(ui, "tab:$i", x, y, tw, BOT)
        }
    }

    // ------------------------------------------------------------------ widgets

    private fun hit(ui: Ui, id: String, x: Float, y: Float, w: Float, h: Float) { ui.hits.add(Hit(id, x, y, w, h)) }
    private fun pressed(ui: Ui, id: String, now: Long) = ui.pressId == id && now - ui.pressAt < 220

    fun button(g: Gfx, ui: Ui, now: Long, id: String, x: Float, y: Float, w: Float, h: Float, label: String,
               size: Float = 20f, accent: Int = C.TEXT, enabled: Boolean = true) {
        val p = pressed(ui, id, now)
        g.round(x, y, w, h, h / 2, if (p) C.a(C.RED, 0.35f) else 0xFF141418.toInt())
        g.roundStroke(x, y, w, h, h / 2, 1.5f, if (p) C.RED else 0xFF2C2C33.toInt())
        g.text(label, x + w / 2, y + h / 2 + size * 0.36f, Face.SANS_SEMI, size, if (enabled) accent else C.DIMMER, Align.CENTER, 0.12f)
        if (enabled) hit(ui, id, x, y, w, h)
    }

    fun panel(g: Gfx, x: Float, y: Float, w: Float, h: Float) {
        g.round(x, y, w, h, 22f, C.PANEL)
        g.roundStroke(x, y, w, h, 22f, 1.5f, C.PANEL_EDGE)
    }

    private fun chip(g: Gfx, x: Float, y: Float, w: Float, h: Float, label: String, value: String, unit: String,
                     f: Float, col: Int = C.TEXT) {
        panel(g, x, y, w, h)
        g.text(label, x + 16, y + 28, Face.SANS_MED, 15f, C.DIM, Align.LEFT, 0.14f)
        val vs = min(52f, h * 0.48f)
        g.text(value, x + 14, y + h - 24, Face.COND_SEMI, vs, col, Align.LEFT)
        if (unit.isNotEmpty()) g.text(unit, x + 20 + g.textWidth(value, Face.COND_SEMI, vs), y + h - 24, Face.SANS_MED, 15f, C.DIM, Align.LEFT, 0.1f)
        Dial.bar(g, x + 16, y + h - 14, w - 32, 4f, f)
    }

    // ------------------------------------------------------------------ faces

    fun face(g: Gfx, idx: Int, R: Float, s: Snap, ui: Ui, dotsN: Int = 0, dot: Int = 0) {
        val tk = takeover(s, ui)
        val codesOn = s.live.mil == true
        Dial.body(g, R, ui.bezel, redRim = idx == 0 && codesOn && tk < 0f && false)
        if (idx == 0 && tk >= 0f) {
            g.save(); g.clipCircle(0f, 0f, R * 1.01f)
            Dial.vtec(g, R, s.car.vtec, tk)
            g.restore()
            return
        }
        when (idx) {
            0 -> Dial.performance(g, R, s, dotsN, dot)
            1 -> Dial.boost(g, R, s, dotsN, dot)
            2 -> Dial.cruise(g, R, s, dotsN, dot)
            3 -> Dial.economy(g, R, s, dotsN, dot)
            4 -> Dial.vitals(g, R, s, dotsN, dot)
            5 -> Dial.records(g, R, s, dotsN, dot)
        }
    }

    private val FACE_NAMES = listOf("PERFORMANCE", "BOOST", "CRUISE", "ECONOMY", "VITALS", "RECORDS")

    // ------------------------------------------------------------------ DASH

    private fun dash(g: Gfx, W: Float, H: Float, s: Snap, ui: Ui) {
        val top = TOP; val bot = H - BOT
        val ch = bot - top
        val R = min(ch * 0.5f / Dial.BEZEL * 0.97f, W * 0.23f)
        val cx = W / 2; val cy = top + ch / 2 + 4
        g.save(); g.translate(cx, cy); face(g, 0, R, s, ui); g.restore()
        hit(ui, "face:0", cx - R, cy - R, 2 * R, 2 * R)

        val colL = 22f; val colW = cx - R * Dial.BEZEL - 22 - colL
        val r2 = min(colW / 2 / Dial.BEZEL, ch * 0.27f)
        val sideCy = top + r2 * Dial.BEZEL + 14
        for ((i, fidx) in listOf(1, 3).withIndex()) {
            val x = if (i == 0) colL + colW / 2 else W - colL - colW / 2
            g.save(); g.translate(x, sideCy); face(g, fidx, r2, s, ui); g.restore()
            hit(ui, "face:$fidx", x - r2, sideCy - r2, 2 * r2, 2 * r2)
        }
        // vitals chips under the side dials
        val chipTop = sideCy + r2 * Dial.BEZEL + 16
        val chipH = (bot - 12 - chipTop - 12) / 2
        val chipW = (colW - 12) / 2
        val L = s.live
        fun tempF(v: Float) = if (v.isNaN()) 0f else v / (if (s.metric) 120f else 250f)
        val leftChips = listOf(
            Triple("COOLANT", Dial.temp(s.coolant), tempF(s.coolant)),
            Triple("INTAKE", Dial.temp(s.iat), tempF(s.iat)),
            Triple("LOAD", if (s.load.isNaN()) "– –" else "${Math.round(s.load)}%", s.load / 100f),
            Triple("FUEL TRIM", if (s.trim.isNaN()) "– –" else "%+.1f%%".format(s.trim), 0.5f + (if (s.trim.isNaN()) 0f else s.trim / 50f)),
        )
        val lam = L[Sig.LAMBDA]
        val rightChips = listOf(
            Triple("BATTERY", if (s.battery.isNaN()) "– –" else "%.1fV".format(s.battery), (s.battery - 11f) / 4f),
            Triple("TIMING", if (s.timing.isNaN()) "– –" else "%.0f°".format(s.timing), (s.timing + 10f) / 60f),
            Triple("THROTTLE", "${Math.round(s.throttle)}%", s.throttle / 100f),
            if (!lam.isNaN()) Triple("AIR / FUEL", "%.1f".format(lam * 14.7f), (lam - 0.6f) / 0.8f)
            else Triple("TRIP", "%.1f".format(s.trip), 0f),
        )
        for ((side, list) in listOf(colL to leftChips, (W - colL - colW) to rightChips)) {
            for ((k, c) in list.withIndex()) {
                val x = side + (k % 2) * (chipW + 12)
                val y = chipTop + (k / 2) * (chipH + 12)
                val col = if (c.first == "COOLANT" && s.cold) C.BLUE else if (c.first == "COOLANT" && s.hot) C.RED
                          else if (c.first == "BATTERY" && !s.battery.isNaN() && (s.battery < 12.2f || s.battery > 15.2f)) C.AMBER else C.TEXT
                chip(g, x, y, chipW, chipH, c.first, c.second, "", c.third, col)
            }
        }
    }

    // ------------------------------------------------------------------ GAUGES (all six)

    private fun gauges(g: Gfx, W: Float, H: Float, s: Snap, ui: Ui) {
        val top = TOP; val bot = H - BOT
        if (ui.focus >= 0) {
            val R = (bot - top) * 0.5f / Dial.BEZEL * 0.97f
            val cx = W / 2; val cy = (top + bot) / 2
            g.save(); g.translate(cx, cy); face(g, ui.focus, R, s, ui, Ui.FACES, ui.focus); g.restore()
            // twist arrows
            val ax = R * Dial.BEZEL + 70
            for ((dir, id) in listOf(-1 to "knob:-1", 1 to "knob:1")) {
                val x = cx + dir * ax
                g.circle(x, cy, 38f, 0xFF141418.toInt())
                g.ring(x, cy, 38f, 1.5f, 0xFF2C2C33.toInt())
                g.line(x - dir * 8, cy - 14, x + dir * 8, cy, 5f, C.TEXT, true)
                g.line(x + dir * 8, cy, x - dir * 8, cy + 14, 5f, C.TEXT, true)
                hit(ui, id, x - 50, cy - 60, 100f, 120f)
            }
            val nx = 36f
            g.text(String.format("%02d", ui.focus + 1), nx, top + 70, Face.COND_SEMI, 64f, C.RED, Align.LEFT)
            g.text(FACE_NAMES[ui.focus], nx, top + 100, Face.SANS_SEMI, 18f, C.TEXT, Align.LEFT, 0.16f)
            g.text("TAP THE DIAL TO GO BACK", nx, top + 126, Face.SANS_MED, 13f, C.DIMMER, Align.LEFT, 0.14f)
            hit(ui, "face:back", cx - R, cy - R, 2 * R, 2 * R)
            return
        }
        val cols = 3; val rows = 2
        val cw = (W - 40) / cols; val chh = (bot - top) / rows
        val R = min(cw, chh) * 0.5f / Dial.BEZEL * 0.93f
        for (i in 0 until 6) {
            val cx = 20 + cw * (i % cols) + cw / 2
            val cy = top + chh * (i / cols) + chh / 2
            g.save(); g.translate(cx, cy); face(g, i, R, s, ui); g.restore()
            g.text(String.format("%02d", i + 1), cx - R * Dial.BEZEL - 4, cy - R * 0.92f, Face.COND_SEMI, 22f, C.RED, Align.RIGHT)
            hit(ui, "face:$i", cx - R * Dial.BEZEL, cy - R * Dial.BEZEL, 2 * R * Dial.BEZEL, 2 * R * Dial.BEZEL)
        }
    }

    // ------------------------------------------------------------------ TRACK (timer, dyno, records)

    private fun track(g: Gfx, W: Float, H: Float, s: Snap, ui: Ui) {
        val b = s.brain
        val top = TOP + 10; val bot = H - BOT - 10
        val recH = 120f
        val ph = bot - top - recH - 14
        val lw = W * 0.36f
        val lx = 20f; val rx = lx + lw + 14; val rw = W - 20 - rx

        // --- 0-60 timer
        panel(g, lx, top, lw, ph)
        g.text("0-60 TIMER", lx + 24, top + 38, Face.SANS_SEMI, 17f, C.RED, Align.LEFT, 0.16f)
        val mph = s.speed
        val (state, stateCol) = when (b.run) {
            Brain.Run.READY -> "READY — LAUNCH" to C.GREEN
            Brain.Run.RUN -> "RUNNING" to C.RED
            Brain.Run.DONE -> (if (b.new060Best) "NEW BEST!" else "DONE") to (if (b.new060Best) C.GREEN else C.DIM)
            Brain.Run.IDLE -> "STOP TO ARM" to C.DIMMER
        }
        g.text(state, lx + lw - 24, top + 38, Face.SANS_SEMI, 17f, stateCol, Align.RIGHT, 0.14f)
        val big = when (b.run) {
            Brain.Run.RUN -> if (!b.last060.isNaN()) "%.2f".format(b.last060) else "%.2f".format(b.runElapsed)
            else -> if (!b.last060.isNaN()) "%.2f".format(b.last060) else if (b.run == Brain.Run.READY) "0.00" else "– –"
        }
        val bigSize = min(ph * 0.42f, lw * 0.42f)
        val bw = g.textWidth(big, Face.COND_SEMI, bigSize)
        val bx = lx + lw / 2 - (bw + 30) / 2
        g.text(big, bx, top + 52 + bigSize * 0.82f, Face.COND_SEMI, bigSize,
            if (b.run == Brain.Run.READY) C.GREEN else C.TEXT, Align.LEFT)
        g.text("SEC", bx + bw + 8, top + 52 + bigSize * 0.82f, Face.SANS_MED, 20f, C.DIM, Align.LEFT, 0.14f)
        var ry = top + 52 + bigSize * 0.82f + 46
        fun row(label: String, v: String, col: Int = C.TEXT) {
            g.text(label, lx + 26, ry, Face.SANS_MED, 17f, C.DIM, Align.LEFT, 0.12f)
            g.text(v, lx + lw - 26, ry + 2, Face.COND_SEMI, 32f, col, Align.RIGHT)
            ry += 44
        }
        row("SPEED", if (s.speedValid) "${Math.round(mph)} ${s.speedUnit}" else "– –")
        row("0-30", if (b.last030.isNaN()) "– –" else "%.2f s".format(b.last030))
        row("1/4 MILE", if (b.lastQt.isNaN()) "– –" else "%.2f s @ %d".format(b.lastQt, Math.round(spd(s, b.lastTrap))))

        // --- dyno
        panel(g, rx, top, rw, ph)
        dyno(g, rx, top, rw, ph, s)

        // --- records strip
        val y = top + ph + 14
        val n = 6; val tw = (W - 40 - (n - 1) * 12) / n
        val tiles = listOf(
            "BEST 0-60" to (if (b.best060.isNaN()) "– –" else "%.2fs".format(b.best060)),
            "BEST 1/4" to (if (b.bestQt.isNaN()) "– –" else "%.2fs".format(b.bestQt)),
            "BEST DYNO" to (b.bestDyno?.let { "${Math.round(it.peakWhp)} WHP" } ?: "– –"),
            "TOP RPM" to (if (b.topRpm > 0) "%,d".format(b.topRpm) else "– –"),
            "TOP SPEED" to (if (b.topSpeed > 0) "${Math.round(spd(s, b.topSpeed))}" else "– –"),
            "OVER-REVS" to (if (b.overRevs > 0) "${b.overRevs}" else "0"),
        )
        for ((i, t) in tiles.withIndex()) {
            val x = 20 + i * (tw + 12)
            panel(g, x, y, tw, recH)
            g.text(t.first, x + tw / 2, y + 34, Face.SANS_SEMI, 15f, C.DIM, Align.CENTER, 0.14f)
            g.text(t.second, x + tw / 2, y + 88, Face.COND_SEMI, 46f, if (t.second.startsWith("–")) C.DIMMER else C.RED)
            hit(ui, "records", x, y, tw, recH)
        }
        g.text("HOLD A RECORD TO RESET", W - 24, y + recH + 22, Face.SANS_MED, 11f, C.DIMMER, Align.RIGHT, 0.14f)
    }

    private fun spd(s: Snap, kmh: Float) = if (s.metric) kmh else kmh * 0.621371f

    private fun dyno(g: Gfx, x: Float, y: Float, w: Float, h: Float, s: Snap) {
        val b = s.brain
        val r = b.lastDyno ?: b.bestDyno
        g.text("DYNO", x + 24, y + 38, Face.SANS_SEMI, 17f, C.RED, Align.LEFT, 0.16f)
        if (b.pullActive) {
            val blink = (s.now / 350) % 2 == 0L
            g.circle(x + w - 160, y + 32, 7f, if (blink) C.RED else C.a(C.RED, 0.3f))
            g.text("RECORDING ${Brain.ordinal(b.pullGear).uppercase()}", x + w - 24, y + 38, Face.SANS_SEMI, 15f, C.RED, Align.RIGHT, 0.14f)
        } else if (r != null && (b.dynoMsg.startsWith("Pull too short") || b.dynoMsg.startsWith("Noisy"))) {
            g.text(b.dynoMsg.uppercase(), x + w - 24, y + 38, Face.SANS_SEMI, 13f, C.AMBER, Align.RIGHT, 0.12f)
        } else if (r != null && b.newDynoBest && r === b.lastDyno) {
            val tw = g.textWidth("NEW BEST", Face.SANS_SEMI, 15f, 0.14f) + 30
            g.round(x + w - 24 - tw, y + 16, tw, 32f, 16f, C.a(C.GREEN, 0.16f))
            g.text("NEW BEST", x + w - 24 - tw / 2, y + 37, Face.SANS_SEMI, 15f, C.GREEN, Align.CENTER, 0.14f)
        }
        // big numbers
        val hp = r?.let { Math.round(it.peakWhp).toString() } ?: "– –"
        val tq = r?.let { Math.round(it.peakTq).toString() } ?: "– –"
        g.text(hp, x + 26, y + 112, Face.COND_SEMI, 78f, C.RED, Align.LEFT)
        val hw = g.textWidth(hp, Face.COND_SEMI, 78f)
        g.text("WHP", x + 34 + hw, y + 112, Face.SANS_SEMI, 18f, C.RED, Align.LEFT, 0.12f)
        val tx = x + 70 + hw + g.textWidth("WHP", Face.SANS_SEMI, 18f, 0.12f)
        g.text(tq, tx, y + 112, Face.COND_SEMI, 78f, C.ICE, Align.LEFT)
        g.text("LB-FT", tx + 8 + g.textWidth(tq, Face.COND_SEMI, 78f), y + 112, Face.SANS_SEMI, 18f, C.ICE, Align.LEFT, 0.12f)

        // graph
        val gx = x + 56; val gy = y + 134; val gw = w - 84; val gh = h - 134 - 78
        val lo = 2000f; val hi = s.car.tachMax.toFloat()
        for (i in 0..4) g.line(gx, gy + gh * i / 4, gx + gw, gy + gh * i / 4, 1.2f, 0xFF232328.toInt(), false)
        var k = lo
        while (k <= hi) {
            val px = gx + gw * (k - lo) / (hi - lo)
            g.line(px, gy, px, gy + gh, 1.2f, 0xFF1C1C21.toInt(), false)
            g.text("${(k / 1000).toInt()}", px, gy + gh + 26, Face.COND_MED, 20f, C.DIMMER)
            k += 1000f
        }
        val maxHp = max(200f, ((r?.whp?.maxOrNull() ?: 150f) * 1.15f))
        val maxTq = max(160f, ((r?.tq?.maxOrNull() ?: 120f) * 1.3f))
        fun curve(rpm: FloatArray, v: FloatArray, vmax: Float, col: Int, width: Float) {
            val pts = FloatArray(rpm.size * 2)
            for (i in rpm.indices) {
                pts[i * 2] = gx + gw * ((rpm[i] - lo) / (hi - lo)).coerceIn(0f, 1f)
                pts[i * 2 + 1] = gy + gh * (1 - (v[i] / vmax).coerceIn(0f, 1f))
            }
            g.polyline(pts, rpm.size, width, col)
        }
        val best = b.bestDyno
        if (best != null && r !== best) curve(best.rpm, best.whp, maxHp, 0xFF4A1A1D.toInt(), 3f)
        if (r != null) {
            curve(r.rpm, r.tq, maxTq, C.ICE, 2.6f)
            curve(r.rpm, r.whp, maxHp, C.RED, 4f)
            val ti = r.tq.indices.maxByOrNull { r.tq[it] } ?: 0
            g.circle(gx + gw * ((r.rpm[ti] - lo) / (hi - lo)), gy + gh * (1 - r.tq[ti] / maxTq), 7f, C.ICE)
            val hi2 = r.whp.indices.maxByOrNull { r.whp[it] } ?: 0
            val hx = gx + gw * ((r.rpm[hi2] - lo) / (hi - lo)); val hy = gy + gh * (1 - r.whp[hi2] / maxHp)
            g.circle(hx, hy, 8f, C.RED); g.circle(hx, hy, 3.5f, C.TEXT)
            g.text("@ %,d  ·  @ %,d RPM".format(r.peakWhpRpm, r.peakTqRpm), x + w / 2, y + h - 34, Face.SANS_SEMI, 18f, C.TEXT, Align.CENTER, 0.08f)
            g.text("CRANK ~ %d HP  ·  SAE  ·  %s GEAR".format(Math.round(r.crankHp), Brain.ordinal(r.gear).uppercase()),
                x + w / 2, y + h - 12, Face.SANS_MED, 13f, C.DIMMER, Align.CENTER, 0.1f)
        } else {
            g.text(b.dynoMsg.uppercase(), gx + gw / 2, gy + gh / 2, Face.SANS_SEMI, 18f, C.DIM, Align.CENTER, 0.12f)
            g.text("WIDE OPEN, ONE GEAR, 2,500 TO REDLINE", gx + gw / 2, gy + gh / 2 + 30, Face.SANS_MED, 13f, C.DIMMER, Align.CENTER, 0.12f)
        }
    }

    // ------------------------------------------------------------------ DATA (every sensor)

    private class Item(val key: String, val label: String, val value: String, val unit: String, val f: Float, val lo: Float, val hi: Float, val conv: (Float) -> Float)

    private fun items(s: Snap): List<Item> {
        val L = s.live
        val out = ArrayList<Item>()
        fun add(sig: Sig, label: String, unit: String, conv: (Float) -> Float, fmt: (Float) -> String, lo: Float, hi: Float) {
            if (!L.has(sig)) return
            val v = conv(L[sig])
            out.add(Item(sig.name, label, fmt(v), unit, (v - lo) / (hi - lo), lo, hi, conv))
        }
        val tu = if (s.metric) "°C" else "°F"
        val tc: (Float) -> Float = { if (s.metric) it else it * 9f / 5f + 32f }
        val id: (Float) -> Float = { it }
        val i0: (Float) -> String = { Math.round(it).toString() }
        val f1: (Float) -> String = { "%.1f".format(it) }
        add(Sig.RPM, "RPM", "", id, i0, 0f, s.car.tachMax.toFloat())
        add(Sig.SPEED, "SPEED", s.speedUnit, { if (s.metric) it else it * 0.621371f }, i0, 0f, if (s.metric) 240f else 150f)
        add(Sig.THROTTLE, "THROTTLE", "%", id, i0, 0f, 100f)
        add(Sig.PEDAL, "PEDAL", "%", id, i0, 0f, 100f)
        add(Sig.LOAD, "ENGINE LOAD", "%", id, i0, 0f, 100f)
        if (L.has(Sig.MAP)) {
            val bpsi = s.brain.boostPsi
            out.add(Item("BOOST", if (s.car.turbo) "BOOST" else "VAC / BOOST", "%.1f".format(bpsi), "PSI", (bpsi + 15f) / 40f, -15f, 25f, id))
        }
        add(Sig.MAP, "MAP", "kPa", id, i0, 0f, 250f)
        add(Sig.COOLANT, "COOLANT", tu, tc, i0, tc(0f), tc(115f))
        add(Sig.IAT, "INTAKE AIR", tu, tc, i0, tc(-10f), tc(70f))
        add(Sig.OIL, "OIL TEMP", tu, tc, i0, tc(0f), tc(140f))
        add(Sig.TIMING, "TIMING", "°", id, f1, -10f, 50f)
        add(Sig.STFT, "SHORT TRIM", "%", id, { "%+.1f".format(it) }, -25f, 25f)
        add(Sig.LTFT, "LONG TRIM", "%", id, { "%+.1f".format(it) }, -25f, 25f)
        add(Sig.MAF, "AIRFLOW", "g/s", id, f1, 0f, 150f)
        add(Sig.LAMBDA, "CMD AIR/FUEL", "AFR", { it * 14.7f }, f1, 10f, 18f)
        add(Sig.O2S1, "O2 FRONT", "V", id, { "%.2f".format(it) }, 0f, 1.1f)
        add(Sig.O2S2, "O2 REAR", "V", id, { "%.2f".format(it) }, 0f, 1.1f)
        add(Sig.BATT_V, "BATTERY", "V", id, f1, 11f, 15.5f)
        add(Sig.ECU_V, "ECU VOLTS", "V", id, f1, 11f, 15.5f)
        add(Sig.FUEL, "FUEL LEVEL", "%", id, i0, 0f, 100f)
        add(Sig.CAT, "CAT TEMP", tu, tc, i0, tc(0f), tc(900f))
        add(Sig.AMBIENT, "OUTSIDE", tu, tc, i0, tc(-20f), tc(45f))
        add(Sig.BARO, "BARO", "kPa", id, i0, 70f, 105f)
        add(Sig.RUNTIME, "RUN TIME", "", id, { "%d:%02d".format(it.toInt() / 60, it.toInt() % 60) }, 0f, 3600f)
        add(Sig.DIST_CLR, "SINCE CLEAR", if (s.metric) "km" else "mi", { if (s.metric) it else it * 0.621371f }, i0, 0f, 1000f)
        if (L.has(Sig.FUEL_STATUS)) {
            val fs = L[Sig.FUEL_STATUS].toInt()
            val t = when { fs and 2 != 0 -> "CLOSED"; fs and 4 != 0 -> "DECEL CUT"; fs and 1 != 0 -> "OPEN · COLD"; fs and 8 != 0 -> "OPEN · FAULT"; else -> "–" }
            out.add(Item("FUEL_STATUS", "FUEL LOOP", t, "", Float.NaN, 0f, 1f, id))
        }
        return out
    }

    private fun data(g: Gfx, W: Float, H: Float, s: Snap, ui: Ui) {
        val list = items(s)
        val top = TOP + 10; val bot = H - BOT - 10
        if (list.isEmpty()) {
            g.text("NO DATA YET", W / 2, (top + bot) / 2, Face.SANS_SEMI, 24f, C.DIM, Align.CENTER, 0.16f)
            g.text("Waiting for the OBD adapter", W / 2, (top + bot) / 2 + 34, Face.SANS_MED, 16f, C.DIMMER)
            return
        }
        val cols = 5
        val rows = 4
        val gap = 12f
        val tw = (W - 40 - gap * (cols - 1)) / cols
        val th = (bot - top - gap * (rows - 1)) / rows
        for ((i, it) in list.take(cols * rows).withIndex()) {
            val x = 20 + (i % cols) * (tw + gap)
            val y = top + (i / cols) * (th + gap)
            panel(g, x, y, tw, th)
            g.text(it.label, x + 16, y + 27, Face.SANS_MED, 14f, C.DIM, Align.LEFT, 0.14f)
            val vs = min(48f, th * 0.36f)
            g.text(it.value, x + 15, y + 27 + vs + 4, Face.COND_SEMI, vs, C.TEXT, Align.LEFT)
            if (it.unit.isNotEmpty()) g.text(it.unit, x + 21 + g.textWidth(it.value, Face.COND_SEMI, vs), y + 27 + vs + 4, Face.SANS_MED, 14f, C.DIM, Align.LEFT, 0.08f)
            // sparkline
            val h = ui.hist[it.key] ?: continue
            val sx = x + 14; val sw = tw - 28; val sy = y + th - 12; val sh = th - 27 - vs - 22
            if (sh < 10) continue
            val pts = FloatArray(ui.histLen * 2); var n = 0
            var mn = Float.MAX_VALUE; var mx = -Float.MAX_VALUE
            for (k in 0 until ui.histLen) {
                val v = h[(ui.histPos + 1 + k) % ui.histLen]
                if (v.isNaN()) continue
                val cv = it.conv(v); mn = min(mn, cv); mx = max(mx, cv)
            }
            if (mn == Float.MAX_VALUE) continue
            val lo = min(mn, it.lo.coerceAtMost(mn)); val hi = max(mx, lo + (it.hi - it.lo) * 0.25f)
            for (k in 0 until ui.histLen) {
                val v = h[(ui.histPos + 1 + k) % ui.histLen]
                if (v.isNaN()) continue
                pts[n * 2] = sx + sw * k / (ui.histLen - 1)
                pts[n * 2 + 1] = sy - sh * ((it.conv(v) - lo) / (hi - lo)).coerceIn(0f, 1f)
                n++
            }
            if (n > 1) g.polyline(pts, n, 2.2f, C.a(C.RED, 0.9f))
        }
    }

    // ------------------------------------------------------------------ CODES + SMOG

    private fun codes(g: Gfx, W: Float, H: Float, s: Snap, ui: Ui) {
        val L = s.live
        val top = TOP + 10; val bot = H - BOT - 10
        val lw = W * 0.55f
        val lx = 20f; val rx = lx + lw + 14; val rw = W - 20 - rx
        val ph = bot - top

        panel(g, lx, top, lw, ph)
        if (L.mil == true) g.roundStroke(lx, top, lw, ph, 22f, 2.5f, C.a(C.RED, 0.8f))
        g.text("ENGINE CODES", lx + 26, top + 40, Face.SANS_SEMI, 18f, C.RED, Align.LEFT, 0.16f)
        val milTxt = when (L.mil) { true -> "ON"; false -> "OFF"; else -> "– –" }
        g.text("Check engine light", lx + lw - 80, top + 40, Face.SANS_MED, 18f, 0xFFD8D8DC.toInt(), Align.RIGHT, 0.04f)
        g.text(milTxt, lx + lw - 26, top + 41, Face.COND_SEMI, 28f, if (L.mil == true) C.RED else if (L.mil == false) C.GREEN else C.DIMMER, Align.RIGHT)
        var y = top + 70
        val rowH = 78f
        val maxRows = ((ph - 70 - 86) / rowH).toInt().coerceAtLeast(1)
        if (L.dtcsReadAt == 0L) {
            g.text(if (ui.codesBusy) "READING…" else "NOT READ YET", lx + lw / 2, top + ph / 2 - 10, Face.SANS_SEMI, 22f, C.DIM, Align.CENTER, 0.14f)
        } else if (L.dtcs.isEmpty()) {
            g.text("NO CODES", lx + lw / 2, top + ph / 2 - 20, Face.COND_SEMI, 64f, C.GREEN)
            g.text("Nothing stored, pending or permanent", lx + lw / 2, top + ph / 2 + 16, Face.SANS_MED, 17f, C.DIM)
        } else {
            for ((i, d) in L.dtcs.take(maxRows).withIndex()) {
                if (i == 0) g.round(lx + 14, y, lw - 28, rowH - 4, 20f, 0xFF16161A.toInt())
                val col = when (d.status) { "Pending" -> C.BLUE; "Permanent" -> C.RED; else -> C.AMBER }
                g.text(d.code, lx + 34, y + 41, Face.COND_SEMI, 44f, C.TEXT, Align.LEFT)
                g.text(d.status, lx + 34 + g.textWidth(d.code, Face.COND_SEMI, 44f) + 16, y + 41, Face.COND_SEMI, 34f, col, Align.LEFT)
                g.text(DtcText.describe(d.code), lx + 36, y + 63, Face.SANS_MED, 15f, C.DIM, Align.LEFT, 0.06f)
                y += rowH
            }
            if (L.dtcs.size > maxRows) g.text("+ ${L.dtcs.size - maxRows} MORE", lx + lw / 2, y + 10, Face.SANS_SEMI, 14f, C.DIMMER, Align.CENTER, 0.14f)
        }
        val bw = (lw - 26 * 2 - 14) / 2
        button(g, ui, s.now, "codes:read", lx + 26, top + ph - 70, bw, 50f, if (ui.codesBusy) "READING…" else "READ CODES", 18f)
        button(g, ui, s.now, "codes:clear", lx + 26 + bw + 14, top + ph - 70, bw, 50f, "CLEAR CODES", 18f, C.RED,
            enabled = L.dtcs.isNotEmpty() || L.mil == true)

        // smog readiness
        panel(g, rx, top, rw, ph)
        g.text("SMOG CHECK", rx + 26, top + 40, Face.SANS_SEMI, 18f, C.RED, Align.LEFT, 0.16f)
        val mons = L.monitors.filter { it.supported }
        val nonCont = mons.filter { it.name !in setOf("Misfire", "Fuel system", "Components") }
        val incomplete = nonCont.count { !it.complete }
        val verdict = when {
            mons.isEmpty() -> "– –" to C.DIMMER
            L.mil == true -> "NOT READY" to C.RED
            incomplete <= 1 -> "READY" to C.GREEN
            else -> "NOT READY" to C.RED
        }
        g.text(verdict.first, rx + rw / 2, top + 116, Face.COND_SEMI, 70f, verdict.second)
        g.text(if (mons.isEmpty()) "Waiting for monitor data" else "$incomplete of ${nonCont.size} monitors incomplete · 1 allowed",
            rx + rw / 2, top + 146, Face.SANS_MED, 15f, C.DIM, Align.CENTER, 0.04f)
        var my = top + 186
        val rowStep = min(40f, (ph - 186 - 70) / max(1, mons.size))
        for (m in mons) {
            val cx = rx + 40; val cy = my - 7
            if (m.complete) {
                g.line(cx - 8, cy, cx - 2, cy + 7, 3.2f, C.GREEN); g.line(cx - 2, cy + 7, cx + 10, cy - 8, 3.2f, C.GREEN)
            } else {
                g.line(cx - 7, cy - 7, cx + 7, cy + 7, 3.2f, C.RED); g.line(cx - 7, cy + 7, cx + 7, cy - 7, 3.2f, C.RED)
            }
            g.text(m.name, rx + 64, my, Face.SANS_MED, 18f, if (m.complete) 0xFFD8D8DC.toInt() else C.TEXT, Align.LEFT, 0.04f)
            g.text(if (m.complete) "READY" else "INCOMPLETE", rx + rw - 26, my, Face.SANS_SEMI, 13f, if (m.complete) C.DIMMER else C.RED, Align.RIGHT, 0.14f)
            my += rowStep
        }
        // warm-up guard
        val cool = L[Sig.COOLANT]
        val wy = top + ph - 46
        val warmF = if (cool.isNaN()) 0f else ((cool - 20f) / 60f).coerceIn(0f, 1f)
        g.text(if (cool.isNaN()) "WARM-UP  – –" else if (s.cold) "WARMING UP · KEEP IT UNDER %,d".format(s.warmLimit.toInt()) else "ENGINE WARM",
            rx + 26, wy, Face.SANS_SEMI, 14f, if (s.cold) C.BLUE else C.GREEN, Align.LEFT, 0.12f)
        Dial.bar(g, rx + 26, wy + 14, rw - 52, 6f, warmF, if (s.cold) C.BLUE else C.GREEN)
        val since = L[Sig.DIST_CLR]
        if (!since.isNaN()) g.text("%d %s SINCE CLEAR".format(Math.round(if (s.metric) since else since * 0.621371f), if (s.metric) "KM" else "MI"),
            rx + rw - 26, wy, Face.SANS_MED, 12f, C.DIMMER, Align.RIGHT, 0.12f)
    }
}
