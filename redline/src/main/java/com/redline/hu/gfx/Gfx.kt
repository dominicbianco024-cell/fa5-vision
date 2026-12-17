package com.redline.hu.gfx

/** Fonts bundled in assets/fonts (Barlow, same family the REDLINE dial uses). */
enum class Face(val file: String) {
    COND_MED("BarlowCondensed-Medium.ttf"),
    COND_SEMI("BarlowCondensed-SemiBold.ttf"),
    COND_BOLD("BarlowCondensed-Bold.ttf"),
    COND_BLACK_IT("BarlowCondensed-BlackItalic.ttf"),
    SANS_MED("Barlow-Medium.ttf"),
    SANS_SEMI("Barlow-SemiBold.ttf"),
}

enum class Align { LEFT, CENTER, RIGHT }

/**
 * The few drawing calls the gauges need. Android draws through Canvas; the JVM preview draws
 * through Java2D, so the same gauge code renders in both. Angles follow Android: 0° = 3 o'clock,
 * positive = clockwise. Colors are ARGB ints.
 */
interface Gfx {
    fun save()
    fun restore()
    fun translate(x: Float, y: Float)
    fun scale(s: Float)
    fun clipCircle(cx: Float, cy: Float, r: Float)
    fun clipRect(x: Float, y: Float, w: Float, h: Float)

    fun rect(x: Float, y: Float, w: Float, h: Float, color: Int)
    fun round(x: Float, y: Float, w: Float, h: Float, r: Float, color: Int)
    fun roundStroke(x: Float, y: Float, w: Float, h: Float, r: Float, width: Float, color: Int)
    fun circle(cx: Float, cy: Float, r: Float, color: Int)
    fun ring(cx: Float, cy: Float, r: Float, width: Float, color: Int)
    fun arc(cx: Float, cy: Float, r: Float, startDeg: Float, sweepDeg: Float, width: Float, color: Int, roundCap: Boolean = false)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, color: Int, roundCap: Boolean = true)
    fun polyline(xy: FloatArray, n: Int, width: Float, color: Int)
    fun fillPoly(xy: FloatArray, n: Int, color: Int)
    /** Circle filled with a radial gradient from [inner] at the centre to [outer] at r. */
    fun radial(cx: Float, cy: Float, r: Float, inner: Int, outer: Int)
    /** Rectangle filled with a vertical gradient. */
    fun vgrad(x: Float, y: Float, w: Float, h: Float, top: Int, bottom: Int)

    /** Text with its baseline at y. tracking is extra letter spacing in em. */
    fun text(s: String, x: Float, y: Float, face: Face, size: Float, color: Int, align: Align = Align.CENTER, tracking: Float = 0f)
    fun textWidth(s: String, face: Face, size: Float, tracking: Float = 0f): Float

    /**
     * Draws something that never changes (bezel, ticks, numerals) once into an offscreen image
     * and reuses it. [draw] gets a Gfx whose origin is (x, y).
     */
    fun cached(key: String, x: Float, y: Float, w: Float, h: Float, draw: (Gfx) -> Unit)
}

object C {
    const val BG = 0xFF08080A.toInt()
    const val FACE = 0xFF050507.toInt()
    const val PANEL = 0xFF0E0E11.toInt()
    const val PANEL_EDGE = 0xFF1E1E23.toInt()
    const val TRACK = 0xFF1B1C1F.toInt()
    const val TRACK_FILL = 0xFF36373C.toInt()
    const val TEXT = 0xFFF4F4F5.toInt()
    const val DIM = 0xFFA5A5AB.toInt()
    const val DIMMER = 0xFF6B6B72.toInt()
    const val FAINT = 0xFF2A2A2F.toInt()
    const val RED = 0xFFFF2D2D.toInt()
    const val RED_DEEP = 0xFFB3121A.toInt()
    const val BLUE = 0xFF47A6FF.toInt()
    const val ICE = 0xFFBFE9FF.toInt()
    const val GREEN = 0xFF34D17A.toInt()
    const val AMBER = 0xFFF2B53A.toInt()
    const val YELLOW = 0xFFFFC63D.toInt()
    const val ORANGE = 0xFFE8641E.toInt()
    const val TICK = 0xFFE8E8EA.toInt()
    const val TICK_MINOR = 0xFF7E7E85.toInt()

    fun a(color: Int, alpha: Float): Int =
        (((color ushr 24) * alpha.coerceIn(0f, 1f)).toInt() shl 24) or (color and 0xFFFFFF)

    fun mix(c1: Int, c2: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        fun ch(s: Int) = (((c1 ushr s) and 0xFF) * (1 - u) + ((c2 ushr s) and 0xFF) * u).toInt() shl s
        return ch(24) or ch(16) or ch(8) or ch(0)
    }
}
