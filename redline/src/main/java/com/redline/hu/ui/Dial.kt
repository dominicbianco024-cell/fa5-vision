package com.redline.hu.ui

import com.redline.hu.gfx.Align
import com.redline.hu.gfx.C
import com.redline.hu.gfx.Face
import com.redline.hu.gfx.Gfx
import kotlin.math.cos
import kotlin.math.sin

/**
 * The round REDLINE faces, drawn around (0,0) with face radius R. Same layout as the M5Dial
 * screens: 270° scale, white rim needle, giant condensed numbers, tracked labels, page dots.
 */
object Dial {
    const val START = 135f
    const val SWEEP = 270f
    const val BEZEL = 1.16f            // outer radius of the orange knob, in R

    private fun px(r: Float, deg: Float) = r * cos(Math.toRadians(deg.toDouble())).toFloat()
    private fun py(r: Float, deg: Float) = r * sin(Math.toRadians(deg.toDouble())).toFloat()
    fun angle(f: Float) = START + SWEEP * f.coerceIn(0f, 1f)

    /** Orange ribbed knob + black face, drawn once and cached. */
    fun body(g: Gfx, R: Float, bezel: Boolean, redRim: Boolean = false) {
        val S = R * BEZEL + 2f
        g.cached("body:${R.toInt()}:$bezel:$redRim", -S, -S, 2 * S, 2 * S) { b ->
            b.translate(S, S)
            if (bezel) {
                b.circle(0f, 0f, R * 1.16f, 0xFF8A3510.toInt())
                b.radial(0f, 0f, R * 1.155f, 0xFFF0782F.toInt(), 0xFFD45A1A.toInt())
                val n = 132
                for (i in 0 until n) {
                    val a = i * 360f / n
                    val light = 0.5f + 0.5f * sin(Math.toRadians((a + 90).toDouble())).toFloat() * -1f
                    val col = if (i % 2 == 0) C.mix(0xFFFF9C55.toInt(), 0xFFFFC08A.toInt(), light * 0.6f)
                              else C.mix(0xFFB4440F.toInt(), 0xFFC95016.toInt(), light)
                    b.line(px(R * 1.035f, a), py(R * 1.035f, a), px(R * 1.145f, a), py(R * 1.145f, a), R * 0.017f, col, false)
                }
                // top light / bottom shade
                b.save(); b.clipCircle(0f, 0f, R * 1.16f)
                b.vgrad(-R * 1.2f, -R * 1.2f, R * 2.4f, R * 2.4f, C.a(0xFFFFFFFF.toInt(), 0.16f), C.a(0xFF000000.toInt(), 0.28f))
                b.restore()
                b.ring(0f, 0f, R * 1.155f, R * 0.012f, C.a(0xFF000000.toInt(), 0.35f))
                b.ring(0f, 0f, R * 1.03f, R * 0.035f, 0xFF1A0A03.toInt())
            } else {
                b.ring(0f, 0f, R * 1.02f, R * 0.025f, 0xFF19191D.toInt())
            }
            b.radial(0f, 0f, R * 1.012f, 0xFF0C0C0F.toInt(), 0xFF020203.toInt())
            if (redRim) b.ring(0f, 0f, R * 0.985f, R * 0.03f, C.RED)
        }
    }

    /** Arc track, ticks and numerals for a linear scale. Cached per scale. */
    fun scale(
        g: Gfx, R: Float, key: String, min: Float, max: Float, minorStep: Float, majorEvery: Int,
        labelEvery: Int, redFrom: Float, label: (Float) -> String, skipEnds: Boolean = false,
    ) {
        val S = R + 2f
        g.cached("scale:${R.toInt()}:$key", -S, -S, 2 * S, 2 * S) { b ->
            b.translate(S, S)
            b.arc(0f, 0f, R * 0.905f, START, SWEEP, R * 0.075f, C.TRACK)
            val steps = Math.round((max - min) / minorStep)
            for (i in 0..steps) {
                val v = min + i * minorStep
                val a = angle((v - min) / (max - min))
                val red = v >= redFrom - 0.001f
                val major = i % majorEvery == 0
                if (major) {
                    b.line(px(R * 0.725f, a), py(R * 0.725f, a), px(R * 0.815f, a), py(R * 0.815f, a), R * 0.017f,
                        if (red) C.RED else C.TICK, false)
                } else {
                    b.line(px(R * 0.77f, a), py(R * 0.77f, a), px(R * 0.815f, a), py(R * 0.815f, a), R * 0.011f,
                        if (red) C.RED else C.TICK_MINOR, false)
                }
                if (i % labelEvery == 0 && !(skipEnds && (i == 0 || i == steps))) {
                    val lr = R * 0.625f
                    b.text(label(v), px(lr, a), py(lr, a) + R * 0.032f, Face.COND_MED, R * 0.092f,
                        if (red) C.RED else 0xFF96969C.toInt())
                }
            }
            if (redFrom < max) {
                val f0 = (redFrom - min) / (max - min)
                b.arc(0f, 0f, R * 0.845f, angle(f0), SWEEP * (1 - f0), R * 0.016f, C.RED)
            }
        }
    }

    /** Lit part of the track plus the white needle across the rim. */
    fun needle(g: Gfx, R: Float, f: Float, color: Int = C.TEXT) {
        val ff = f.coerceIn(0f, 1f)
        if (ff > 0.002f) g.arc(0f, 0f, R * 0.905f, START, SWEEP * ff, R * 0.075f, C.TRACK_FILL)
        val a = angle(ff)
        g.line(px(R * 0.69f, a), py(R * 0.69f, a), px(R * 0.955f, a), py(R * 0.955f, a), R * 0.026f, C.a(0xFF000000.toInt(), 0.6f), true)
        g.line(px(R * 0.70f, a), py(R * 0.70f, a), px(R * 0.95f, a), py(R * 0.95f, a), R * 0.02f, color, true)
    }

    fun dots(g: Gfx, R: Float, n: Int, active: Int) {
        if (n <= 1) return
        val step = R * 0.075f
        val w = step * (n - 1)
        for (i in 0 until n) {
            val x = -w / 2 + i * step
            if (i == active) g.round(x - R * 0.045f, R * 0.855f - R * 0.018f, R * 0.09f, R * 0.036f, R * 0.018f, C.RED)
            else g.circle(x, R * 0.855f, R * 0.02f, 0xFF2E2E33.toInt())
        }
    }

    fun title(g: Gfx, R: Float, s: String, color: Int = 0xFFD2D2D6.toInt()) =
        g.text(s, 0f, R * 0.77f, Face.SANS_MED, R * 0.085f, color, Align.CENTER, 0.12f)

    fun bar(g: Gfx, x: Float, y: Float, w: Float, h: Float, f: Float, fill: Int = 0xFFC9C9CD.toInt()) {
        g.round(x, y, w, h, h / 2, 0xFF26262B.toInt())
        val ff = if (f.isNaN()) 0f else f.coerceIn(0f, 1f)
        if (ff > 0.01f) g.round(x, y, w * ff, h, h / 2, fill)
    }

    // ------------------------------------------------------------------ faces

    /** 01 PERFORMANCE: tach, big rpm, speed, shift lights, VTEC tag. */
    fun performance(g: Gfx, R: Float, s: Snap, dotsN: Int = 0, dot: Int = 0) {
        val car = s.car
        val max = car.tachMax.toFloat()
        scale(g, R, "tach:${car.id}", 0f, max, 500f, 2, 2, car.redline.toFloat(), { (it / 1000).toInt().toString() }, skipEnds = false)
        if (s.cold) {
            // warm-up guard: soft limit shown in blue
            val f0 = s.warmLimit / max
            g.arc(0f, 0f, R * 0.845f, angle(f0), SWEEP * (1 - f0), R * 0.016f, C.BLUE)
        }
        needle(g, R, s.rpm / max, if (s.rpm >= car.redline) C.RED else C.TEXT)

        // shift lights
        val n = 7
        for (i in 0 until n) {
            val x = (i - 3) * R * 0.082f
            val y = -R * 0.44f + (x * x) / (R * 2.2f)
            val lit = s.shift * n > i + 0.01f
            val col = when {
                s.shiftFlash -> if ((s.now / 90) % 2 == 0L) C.RED else C.BLUE
                !lit -> 0xFF2B2B30.toInt()
                i < 3 -> C.GREEN
                i < 5 -> C.YELLOW
                else -> C.RED
            }
            if (lit || s.shiftFlash) g.circle(0f + x, y, R * 0.045f, C.a(col, 0.18f))
            g.circle(x, y, R * 0.028f, col)
        }
        if (s.vtecOn) {
            g.round(-R * 0.13f, -R * 0.345f, R * 0.26f, R * 0.085f, R * 0.02f, C.RED)
            g.text("VTEC", 0f, -R * 0.282f, Face.COND_BLACK_IT, R * 0.075f, C.TEXT, Align.CENTER, 0.04f)
        } else if (s.cold) {
            g.text("WARM-UP", 0f, -R * 0.282f, Face.SANS_SEMI, R * 0.06f, C.BLUE, Align.CENTER, 0.14f)
        }
        val rpmTxt = if (s.rpmValid) (Math.round(s.rpm / 10f) * 10).toString() else "– –"
        g.text(rpmTxt, 0f, R * 0.145f, Face.COND_SEMI, R * 0.44f, if (s.rpm >= car.redline) C.RED else C.TEXT)
        g.text("RPM", 0f, R * 0.245f, Face.SANS_MED, R * 0.07f, C.DIM, Align.CENTER, 0.16f)
        // [gear] speed unit, as one centred group
        val sp = if (s.speedValid) Math.round(s.speed).toString() else "–"
        val w1 = g.textWidth(sp, Face.COND_SEMI, R * 0.2f)
        val w2 = g.textWidth(s.speedUnit, Face.SANS_MED, R * 0.07f, 0.1f)
        val gap = R * 0.035f
        val bs = R * 0.15f
        val wg = if (s.gear > 0) bs + gap * 1.6f else 0f
        val x0 = -(wg + w1 + gap + w2) / 2
        if (s.gear > 0) {
            g.roundStroke(x0, R * 0.475f - bs * 0.95f, bs, bs, R * 0.03f, R * 0.012f, 0xFF4A4A52.toInt())
            g.text(s.gear.toString(), x0 + bs / 2, R * 0.475f - bs * 0.2f, Face.COND_SEMI, R * 0.12f, C.TEXT)
        }
        g.text(sp, x0 + wg, R * 0.475f, Face.COND_SEMI, R * 0.2f, C.TEXT, Align.LEFT)
        g.text(s.speedUnit, x0 + wg + w1 + gap, R * 0.475f, Face.SANS_MED, R * 0.07f, C.DIM, Align.LEFT, 0.1f)
        bar(g, -R * 0.2f, R * 0.525f, R * 0.4f, R * 0.024f, s.throttle / 100f)
        dots(g, R, dotsN, dot)
    }

    /** 02 BOOST: boost / vacuum with peak hold. */
    fun boost(g: Gfx, R: Float, s: Snap, dotsN: Int = 0, dot: Int = 0) {
        val car = s.car
        val lo = car.boostMin.toFloat(); val hi = car.boostMax.toFloat()
        scale(g, R, "boost:$lo:$hi", lo, hi, 2.5f, 2, 2, hi + 1, { Math.round(it).toString().replace("-", "−") })
        needle(g, R, (s.boost - lo) / (hi - lo))
        val vac = s.boostValid && s.boost < -0.5f
        val big = when {
            !s.boostValid -> "– –"
            vac -> "%.1f".format(-s.boost * 2.036f)           // psi -> inHg
            else -> "%.1f".format(s.boost)
        }
        g.text(big, 0f, R * 0.12f, Face.COND_SEMI, R * 0.42f, C.TEXT)
        g.text(if (vac) "inHg VACUUM" else "PSI BOOST", 0f, R * 0.225f, Face.SANS_MED, R * 0.075f, C.DIM, Align.CENTER, 0.12f)
        val pk = if (s.peakBoost.isNaN()) "– –" else "%.1f".format(s.peakBoost).replace("-", "−") + if (s.car.turbo) "" else " PSI"
        g.text("PEAK $pk", 0f, R * 0.39f, Face.SANS_MED, R * 0.115f, C.BLUE, Align.CENTER, 0.02f)
        title(g, R, if (car.turbo) "BOOST" else "VACUUM")
        dots(g, R, dotsN, dot)
    }

    /** 03 CRUISE: speed with coolant and intake temps. */
    fun cruise(g: Gfx, R: Float, s: Snap, dotsN: Int = 0, dot: Int = 0) {
        val max = if (s.metric) 260f else 160f
        val step = if (s.metric) 10f else 10f
        scale(g, R, "speed:$max", 0f, max, step, 2, if (s.metric) 4 else 4, max + 1, { Math.round(it).toString() }, skipEnds = true)
        needle(g, R, s.speed / max)
        g.text(if (s.speedValid) Math.round(s.speed).toString() else "–", 0f, R * 0.1f, Face.COND_SEMI, R * 0.44f, C.TEXT)
        g.text(s.speedUnit, 0f, R * 0.2f, Face.SANS_MED, R * 0.075f, C.DIM, Align.CENTER, 0.12f)
        split(g, R, "COOLANT", temp(s.coolant), "INTAKE", temp(s.iat), coolColor(s))
        title(g, R, "CRUISE")
        dots(g, R, dotsN, dot)
    }

    private fun coolColor(s: Snap) = if (s.cold) C.BLUE else if (s.hot) C.RED else C.TEXT

    fun temp(v: Float) = if (v.isNaN()) "– –" else "${Math.round(v)}°"

    private fun split(g: Gfx, R: Float, l1: String, v1: String, l2: String, v2: String, c1: Int = C.TEXT, c2: Int = C.TEXT) {
        g.line(0f, R * 0.29f, 0f, R * 0.6f, R * 0.008f, 0xFF2A2A2F.toInt(), false)
        g.text(l1, -R * 0.25f, R * 0.35f, Face.SANS_MED, R * 0.07f, C.DIM, Align.CENTER, 0.1f)
        g.text(l2, R * 0.25f, R * 0.35f, Face.SANS_MED, R * 0.07f, C.DIM, Align.CENTER, 0.1f)
        g.text(v1, -R * 0.25f, R * 0.555f, Face.COND_SEMI, R * 0.2f, c1)
        g.text(v2, R * 0.25f, R * 0.555f, Face.COND_SEMI, R * 0.2f, c2)
    }

    /** 04 ECONOMY: live MPG, trip average, decel fuel cut. */
    fun economy(g: Gfx, R: Float, s: Snap, dotsN: Int = 0, dot: Int = 0) {
        val max = if (s.metric) 30f else 60f
        scale(g, R, "mpg:$max", 0f, max, if (s.metric) 2.5f else 5f, 2, 2, max + 1, { Math.round(it).toString() }, skipEnds = true)
        val v = if (s.fuelCut) max else s.mpg
        needle(g, R, if (v.isNaN()) 0f else v / max, if (s.fuelCut) C.GREEN else C.TEXT)
        if (s.fuelCut) {
            g.text("CUT", 0f, R * 0.1f, Face.COND_SEMI, R * 0.42f, C.GREEN)
            g.text("DECEL FUEL CUT", 0f, R * 0.2f, Face.SANS_MED, R * 0.07f, C.GREEN, Align.CENTER, 0.12f)
        } else {
            g.text(if (s.mpg.isNaN()) "– –" else "%.1f".format(s.mpg), 0f, R * 0.1f, Face.COND_SEMI, R * 0.42f, C.TEXT)
            g.text(s.econUnit, 0f, R * 0.2f, Face.SANS_MED, R * 0.075f, C.DIM, Align.CENTER, 0.12f)
        }
        split(g, R, "TRIP AVG", if (s.tripAvg.isNaN()) "– –" else "%.1f".format(s.tripAvg),
            "TRIP", "%.1f".format(s.trip))
        title(g, R, "ECONOMY")
        dots(g, R, dotsN, dot)
    }

    /** 05 VITALS: coolant, intake, load, fuel trim, battery. */
    fun vitals(g: Gfx, R: Float, s: Snap, dotsN: Int = 0, dot: Int = 0) {
        val line = 0xFF26262B.toInt()
        g.line(0f, -R * 0.5f, 0f, R * 0.44f, R * 0.008f, line, false)
        g.line(-R * 0.8f, -R * 0.02f, R * 0.8f, -R * 0.02f, R * 0.008f, line, false)
        fun cell(cx: Float, top: Float, label: String, value: String, f: Float, col: Int) {
            g.text(label, cx, top, Face.SANS_MED, R * 0.072f, C.DIM, Align.CENTER, 0.1f)
            g.text(value, cx, top + R * 0.24f, Face.COND_SEMI, R * 0.24f, col)
            bar(g, cx - R * 0.17f, top + R * 0.29f, R * 0.34f, R * 0.022f, f)
        }
        val tempMax = if (s.metric) 120f else 250f
        cell(-R * 0.36f, -R * 0.4f, "COOLANT", temp(s.coolant), s.coolant / tempMax, coolColor(s))
        cell(R * 0.36f, -R * 0.4f, "INTAKE", temp(s.iat), s.iat / (if (s.metric) 80f else 180f), C.TEXT)
        cell(-R * 0.36f, R * 0.1f, "LOAD", if (s.load.isNaN()) "– –" else "${Math.round(s.load)}%", s.load / 100f, C.TEXT)
        val trim = if (s.trim.isNaN()) "– –" else (if (s.trim >= 0) "+" else "−") + "%.1f%%".format(kotlin.math.abs(s.trim))
        cell(R * 0.36f, R * 0.1f, "FUEL TRIM", trim, 0.5f + (if (s.trim.isNaN()) 0f else s.trim / 50f), C.TEXT)
        val bv = if (s.battery.isNaN()) "– –" else "%.1f V".format(s.battery)
        val bcol = if (!s.battery.isNaN() && (s.battery < 12.2f || s.battery > 15.2f)) C.AMBER else C.DIM
        g.text("BATTERY  $bv", 0f, R * 0.61f, Face.SANS_MED, R * 0.072f, bcol, Align.CENTER, 0.12f)
        title(g, R, "VITALS")
        dots(g, R, dotsN, dot)
    }

    /** 06 RECORDS: best 0-60, best dyno, top rpm, over-revs. */
    fun records(g: Gfx, R: Float, s: Snap, dotsN: Int = 0, dot: Int = 0) {
        val b = s.brain
        g.text("RECORDS", 0f, -R * 0.55f, Face.SANS_SEMI, R * 0.085f, C.RED, Align.CENTER, 0.14f)
        g.text(s.car.name, 0f, -R * 0.42f, Face.SANS_MED, R * 0.08f, C.DIMMER, Align.CENTER, 0.04f)
        val rows = listOf(
            "0-60 MPH" to (if (b.best060.isNaN()) null else "%.2fs".format(b.best060)),
            "BEST DYNO" to (b.bestDyno?.let { "${Math.round(it.peakWhp)} WHP" }),
            "TOP RPM" to (if (b.topRpm > 0) "%,d".format(b.topRpm) else null),
            "OVER-REVS" to (if (b.overRevs > 0) b.overRevs.toString() else null),
        )
        var y = -R * 0.24f
        for ((i, r) in rows.withIndex()) {
            g.text(r.first, -R * 0.66f, y + R * 0.035f, Face.SANS_SEMI, R * 0.08f, 0xFFDADADE.toInt(), Align.LEFT, 0.08f)
            if (r.second != null) g.text(r.second!!, R * 0.68f, y + R * 0.05f, Face.COND_SEMI, R * 0.13f, C.RED, Align.RIGHT)
            else g.text("– –", R * 0.68f, y + R * 0.04f, Face.COND_SEMI, R * 0.1f, C.DIMMER, Align.RIGHT, 0.1f)
            if (i < rows.size - 1) g.line(-R * 0.7f, y + R * 0.095f, R * 0.7f, y + R * 0.095f, R * 0.006f, 0xFF26262B.toInt(), false)
            y += R * 0.19f
        }
        val last = b.lastOverRev
        if (last != null) g.text("LAST: %,d  %.1fs  %s".format(last.rpm, last.secs, last.context), 0f, R * 0.56f,
            Face.SANS_MED, R * 0.062f, C.DIMMER, Align.CENTER, 0.08f)
        dots(g, R, dotsN, dot)
    }

    /** The VTEC takeover screen. */
    fun vtec(g: Gfx, R: Float, rpm: Int, t: Float) {
        g.radial(0f, 0f, R * 1.01f, 0xFFFF4A4A.toInt(), 0xFFC4141A.toInt())
        g.ring(0f, 0f, R * 0.8f, R * 0.11f, C.a(0xFFFF8A8A.toInt(), 0.35f))
        for (i in 0 until 12) {
            val a = i * 30f + 15f
            g.line(px(R * 0.7f, a), py(R * 0.7f, a), px(R * 0.79f, a), py(R * 0.79f, a), R * 0.014f, C.a(0xFFFFFFFF.toInt(), 0.45f), false)
        }
        val pop = 1f + 0.08f * kotlin.math.max(0f, 1f - t * 4f)
        g.save(); g.scale(pop)
        val sz = R * 0.46f
        for (i in 9 downTo 1) g.text("VTEC", R * 0.007f * i, R * 0.12f + R * 0.007f * i, Face.COND_BLACK_IT, sz, 0xFF6E0A0E.toInt(), Align.CENTER, 0.01f)
        g.text("VTEC", 0f, R * 0.12f, Face.COND_BLACK_IT, sz, 0xFFFFF5F2.toInt(), Align.CENTER, 0.01f)
        g.restore()
        g.round(-R * 0.5f, R * 0.25f, R * 1.0f, R * 0.13f, R * 0.065f, C.a(0xFF2A0004.toInt(), 0.75f))
        g.text("ENGAGED · %,d RPM".format(rpm), 0f, R * 0.34f, Face.SANS_SEMI, R * 0.068f, 0xFFFFB0B0.toInt(), Align.CENTER, 0.12f)
    }
}
