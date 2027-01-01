package com.fa5.home

import com.redline.hu.gfx.Align
import com.redline.hu.gfx.C
import com.redline.hu.gfx.Face
import com.redline.hu.gfx.Gfx
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class Tile(val label: String, val role: String)          // role: carplay, vision, radio, music, nav, settings, gauges, app, empty
class Box(val id: String, val x: Float, val y: Float, val w: Float, val h: Float) {
    fun has(px: Float, py: Float) = px >= x && px <= x + w && py >= y && py <= y + h
}

/** Draws the whole home screen in a 1280-wide virtual space. Pure drawing, so it can be previewed off the car. */
class HomeFace {
    val hits = ArrayList<Box>()
    val icons = ArrayList<Box>()       // where the view paints real app icons (id = tile index)
    var logoBox = Box("logo", 0f, 0f, 0f, 0f)
    var pressed = ""
    var customLogo = false
    var hasBackdrop = false
    /** 0 = off; while engine sound plays this follows its level so the SOUND button moves. */
    var soundLevel = 0f
    var soundOn = false

    private fun px(r: Float, d: Float) = r * cos(Math.toRadians(d.toDouble())).toFloat()
    private fun py(r: Float, d: Float) = r * sin(Math.toRadians(d.toDouble())).toFloat()

    fun draw(g: Gfx, W: Float, H: Float, tiles: List<Tile>, time: String, ampm: String, date: String, sec: Float) {
        hits.clear(); icons.clear()
        if (!hasBackdrop) {
            g.rect(0f, 0f, W, H, C.BG)
            g.radial(W * 0.17f, H * 0.56f, H * 0.95f, 0xFF1D0C0E.toInt(), C.BG)
            g.radial(W * 0.80f, -H * 0.25f, H * 0.9f, 0xFF12131A.toInt(), C.a(C.BG, 0f))
        } else g.rect(0f, 0f, W, H, 0xB0050507.toInt())

        val pad = 26f
        val LW = 380f
        val lx = pad

        // ---- logo
        val logoH = 92f
        logoBox = Box("logo", lx, pad - 6, LW, logoH)
        hits.add(logoBox)
        if (!customLogo) {
            val cx = lx + LW / 2
            val w1 = g.textWidth("FA5", Face.COND_BLACK_IT, 74f, 0.01f)
            g.text("FA5", cx - 46, pad + 58, Face.COND_BLACK_IT, 74f, C.TEXT, Align.CENTER, 0.01f)
            val sx = cx - 46 + w1 / 2 + 16
            for (i in 0 until 3) {                               // three speed slashes
                val x = sx + i * 15f
                g.fillPoly(floatArrayOf(x + 13, pad + 8, x + 22, pad + 8, x + 9, pad + 58, x, pad + 58), 4, if (i == 0) C.RED else C.a(C.RED, 0.55f - i * 0.2f))
            }
            g.text("CIVIC Si", sx + 50, pad + 56, Face.SANS_SEMI, 15f, C.RED, Align.LEFT, 0.34f)
            g.text("K20Z3", sx + 50, pad + 32, Face.SANS_SEMI, 13f, C.DIMMER, Align.LEFT, 0.34f)
        }

        // ---- bottom pills
        val pillH = 54f
        val rowGap = 10f
        val lowY = H - pad - pillH
        val pillY = lowY - rowGap - pillH
        val half = (LW - 12f) / 2
        pill(g, "redline", lx, pillY, half, pillH, "REDLINE", true)
        pill(g, "sound", lx + half + 12, pillY, half, pillH, "SOUND", true)
        val gearW = 66f
        pill(g, "apps", lx, lowY, LW - gearW - 12, pillH, "APPS", false)
        pill(g, "setup", lx + LW - gearW, lowY, gearW, pillH, "", false)
        gear(g, lx + LW - gearW / 2, lowY + pillH / 2, 15f, if (pressed == "setup") C.RED else C.TEXT)

        // ---- clock dial (REDLINE tach face: the needle sweeps the seconds)
        val top = pad + logoH + 8
        val room = pillY - 16 - top
        val R = min(LW / 2 - 6, room / 2 / 1.02f)
        val cx = lx + LW / 2
        val cy = top + room / 2
        g.save(); g.translate(cx, cy)
        g.radial(0f, 0f, R * 1.02f, 0xFF0D0D10.toInt(), 0xFF030304.toInt())
        g.ring(0f, 0f, R * 1.0f, R * 0.014f, 0xFF232329.toInt())
        val st = 135f; val sw = 270f
        g.arc(0f, 0f, R * 0.9f, st, sw, R * 0.07f, C.TRACK)
        val f = (sec / 60f).coerceIn(0f, 1f)
        if (f > 0.003f) g.arc(0f, 0f, R * 0.9f, st, sw * f, R * 0.07f, C.TRACK_FILL)
        for (i in 0..60) {
            val a = st + sw * i / 60f
            val red = i >= 50
            when {
                i % 10 == 0 -> {
                    g.line(px(R * 0.71f, a), py(R * 0.71f, a), px(R * 0.81f, a), py(R * 0.81f, a), R * 0.018f, if (red) C.RED else C.TICK, false)
                    g.text((i / 10).toString(), px(R * 0.60f, a), py(R * 0.60f, a) + R * 0.035f, Face.COND_SEMI, R * 0.105f, if (red) C.RED else 0xFF8E8E95.toInt())
                }
                i % 5 == 0 -> g.line(px(R * 0.75f, a), py(R * 0.75f, a), px(R * 0.81f, a), py(R * 0.81f, a), R * 0.012f, if (red) C.RED else C.TICK_MINOR, false)
                else -> g.line(px(R * 0.785f, a), py(R * 0.785f, a), px(R * 0.81f, a), py(R * 0.81f, a), R * 0.008f, if (red) C.RED else 0xFF4A4A51.toInt(), false)
            }
        }
        g.arc(0f, 0f, R * 0.84f, st + sw * 50f / 60f, sw * 10f / 60f, R * 0.016f, C.RED)
        val na = st + sw * f
        g.line(px(R * 0.69f, na), py(R * 0.69f, na), px(R * 0.96f, na), py(R * 0.96f, na), R * 0.032f, 0xAA000000.toInt(), true)
        g.line(px(R * 0.70f, na), py(R * 0.70f, na), px(R * 0.95f, na), py(R * 0.95f, na), R * 0.022f, if (sec >= 50f) C.RED else C.TEXT, true)
        // time, with AM/PM tucked beside it
        val ts = R * 0.47f
        val tw = g.textWidth(time, Face.COND_SEMI, ts)
        val aw = if (ampm.isEmpty()) 0f else g.textWidth(ampm, Face.SANS_SEMI, R * 0.09f, 0.1f) + R * 0.04f
        g.text(time, -(tw + aw) / 2, R * 0.16f, Face.COND_SEMI, ts, C.TEXT, Align.LEFT)
        if (ampm.isNotEmpty()) g.text(ampm, -(tw + aw) / 2 + tw + R * 0.04f, R * 0.16f, Face.SANS_SEMI, R * 0.09f, C.RED, Align.LEFT, 0.1f)
        g.text(date, 0f, R * 0.33f, Face.SANS_SEMI, R * 0.082f, C.DIM, Align.CENTER, 0.2f)
        g.line(-R * 0.2f, R * 0.47f, R * 0.2f, R * 0.47f, R * 0.012f, 0xFF2A2A30.toInt(), true)
        g.line(-R * 0.2f, R * 0.47f, -R * 0.2f + R * 0.4f * f, R * 0.47f, R * 0.012f, C.RED, true)
        g.restore()

        // ---- tiles
        val gx = lx + LW + 26
        val gap = 16f
        val cols = 3; val rows = 2
        val tw2 = (W - pad - gx - gap * (cols - 1)) / cols
        val th = (H - pad * 2 - gap * (rows - 1)) / rows
        for (i in 0 until cols * rows) {
            val x = gx + (i % cols) * (tw2 + gap)
            val y = pad + (i / cols) * (th + gap)
            val t = tiles.getOrNull(i) ?: Tile("", "empty")
            val id = "tile:$i"
            val on = pressed == id
            g.round(x, y, tw2, th, 24f, if (on) 0xFF1E0D0F.toInt() else 0xF2101014.toInt())
            g.save(); g.clipRect(x, y, tw2, th * 0.5f)
            g.round(x, y, tw2, th, 24f, if (on) 0xFF2A1114.toInt() else 0xF217171C.toInt())
            g.restore()
            g.roundStroke(x, y, tw2, th, 24f, if (on) 2.5f else 1.5f, if (on) C.RED else 0xFF2A2A31.toInt())
            g.line(x + 26, y + 1.5f, x + tw2 - 26, y + 1.5f, 1.2f, 0x22FFFFFF, false)
            g.text(String.format("%02d", i + 1), x + 20, y + 36, Face.COND_SEMI, 22f, C.RED, Align.LEFT)
            val icx = x + tw2 / 2; val icy = y + th * 0.44f
            val s = min(tw2, th) * 0.17f
            if (t.role == "empty") {
                g.line(icx - s * 0.6f, icy, icx + s * 0.6f, icy, 3f, C.DIMMER); g.line(icx, icy - s * 0.6f, icx, icy + s * 0.6f, 3f, C.DIMMER)
                g.text("HOLD TO SET", icx, y + th - 30, Face.SANS_SEMI, 13f, C.DIMMER, Align.CENTER, 0.2f)
            } else {
                g.radial(icx, icy, s * 2.3f, if (on) 0x55FF2D2D else 0x1EFFFFFF, 0x00000000)
                if (t.role == "app") icons.add(Box(i.toString(), icx - s * 1.25f, icy - s * 1.25f, s * 2.5f, s * 2.5f))
                else { g.save(); g.translate(icx, icy); glyph(g, t.role, s); g.restore() }
                g.text(t.label.uppercase().take(16), icx, y + th - 34, Face.SANS_SEMI, 18f, C.TEXT, Align.CENTER, 0.16f)
                g.round(icx - 14, y + th - 22, 28f, 4f, 2f, if (on) C.RED else 0xFF3A3A42.toInt())
            }
            hits.add(Box(id, x, y, tw2, th))
        }
    }

    private fun pill(g: Gfx, id: String, x: Float, y: Float, w: Float, h: Float, label: String, hot: Boolean) {
        val on = pressed == id; val live = id == "sound" && soundOn
        g.round(x, y, w, h, h / 2, if (live) C.RED_DEEP else if (on) 0xFF2A1114.toInt() else if (hot) 0xFF1C0A0C.toInt() else 0xF2131317.toInt())
        g.roundStroke(x, y, w, h, h / 2, 1.5f, if (on || hot) C.RED else 0xFF2A2A31.toInt())
        if (label.isNotEmpty()) {
            val size = if (hot) 16f else 17f; val tr = if (hot) 0.14f else 0.18f
            val tw = g.textWidth(label, Face.SANS_SEMI, size, tr); val iw = 24f
            val ix = x + (w - tw - iw - 10) / 2 + iw / 2; val iy = y + h / 2
            when (id) {
                "redline" -> { g.arc(ix, iy + 3, 11f, 150f, 240f, 2.6f, C.TEXT, true); g.line(ix, iy + 3, ix + 7, iy - 5, 2.6f, C.RED) }
                "sound" -> for (i in 0 until 4) {                       // level bars
                    val rest = floatArrayOf(9f, 18f, 13f, 7f)[i]
                    val bh = if (live) 6f + 18f * (soundLevel * (0.55f + 0.45f * sin(soundLevel * 40 + i * 1.9f))).coerceIn(0f, 1f) else rest
                    g.round(ix - 11 + i * 6f, iy - bh / 2, 3.6f, bh, 1.8f, if (live || i % 2 == 1) C.TEXT else C.RED)
                }
                else -> for (r in 0 until 2) for (c in 0 until 2) g.round(ix - 9 + c * 11f, iy - 10 + r * 11f, 8f, 8f, 2f, C.RED)
            }
            g.text(label, ix + iw / 2 + 10, iy + 6, Face.SANS_SEMI, size, C.TEXT, Align.LEFT, tr)
        }
        hits.add(Box(id, x, y, w, h))
    }

    private fun gear(g: Gfx, cx: Float, cy: Float, r: Float, col: Int) {
        for (i in 0 until 8) {
            val a = i * 45f
            g.line(cx + px(r * 0.6f, a), cy + py(r * 0.6f, a), cx + px(r, a), cy + py(r, a), r * 0.34f, col, false)
        }
        g.ring(cx, cy, r * 0.6f, r * 0.3f, col)
    }

    /** Line icons, drawn around (0,0) at scale s. */
    private fun glyph(g: Gfx, role: String, s: Float) {
        val w = s * 0.13f
        val c = C.TEXT
        when (role) {
            "carplay" -> {
                g.roundStroke(-s * 1.15f, -s * 0.85f, s * 2.3f, s * 1.7f, s * 0.42f, w, c)
                g.fillPoly(floatArrayOf(-s * 0.3f, -s * 0.42f, s * 0.48f, 0f, -s * 0.3f, s * 0.42f), 3, C.RED)
            }
            "vision" -> {
                g.ring(0f, 0f, s * 0.72f, w, c); g.circle(0f, 0f, s * 0.24f, C.RED)
                for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
                    val x = sx * s * 1.2f; val y = sy * s * 1.0f
                    g.line(x, y, x - sx * s * 0.4f, y, w, c); g.line(x, y, x, y - sy * s * 0.4f, w, c)
                }
            }
            "radio" -> {
                g.circle(0f, -s * 0.25f, s * 0.17f, C.RED)
                g.line(0f, -s * 0.1f, 0f, s * 1.0f, w, c); g.line(-s * 0.45f, s * 1.0f, s * 0.45f, s * 1.0f, w, c)
                for (r in floatArrayOf(0.55f, 1.0f)) {
                    g.arc(0f, -s * 0.25f, s * r, -50f, 100f, w, c, true); g.arc(0f, -s * 0.25f, s * r, 130f, 100f, w, c, true)
                }
            }
            "music" -> {
                g.circle(-s * 0.55f, s * 0.65f, s * 0.33f, c); g.circle(s * 0.55f, s * 0.42f, s * 0.33f, c)
                g.line(-s * 0.26f, s * 0.65f, -s * 0.26f, -s * 0.75f, w, c, false); g.line(s * 0.84f, s * 0.42f, s * 0.84f, -s * 0.98f, w, c, false)
                g.line(-s * 0.26f, -s * 0.66f, s * 0.84f, -s * 0.89f, s * 0.3f, C.RED, false)
            }
            "nav" -> {
                g.fillPoly(floatArrayOf(0f, -s * 1.05f, s * 0.82f, s * 0.95f, 0f, s * 0.48f, -s * 0.82f, s * 0.95f), 4, c)
                g.fillPoly(floatArrayOf(0f, -s * 1.05f, s * 0.82f, s * 0.95f, 0f, s * 0.48f), 3, C.RED)
            }
            "settings" -> { gear(g, 0f, 0f, s * 1.0f, c); g.circle(0f, 0f, s * 0.16f, C.RED) }
            "gauges" -> {
                g.arc(0f, s * 0.2f, s * 1.0f, 150f, 240f, w, c, true)
                g.arc(0f, s * 0.2f, s * 1.0f, 330f, 60f, w, C.RED, true)
                g.line(0f, s * 0.2f, s * 0.55f, -s * 0.4f, w, C.RED); g.circle(0f, s * 0.2f, s * 0.15f, c)
            }
            "phone" -> {
                g.roundStroke(-s * 0.6f, -s * 1.05f, s * 1.2f, s * 2.1f, s * 0.25f, w, c)
                g.line(-s * 0.18f, s * 0.75f, s * 0.18f, s * 0.75f, w, C.RED)
            }
        }
    }
}
