package com.redline.hu.gfx

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface

/** Gfx on an Android Canvas. Static layers are rendered once into bitmaps at screen resolution. */
class AndroidGfx private constructor(private val faces: Map<Face, Typeface>, private val cache: HashMap<String, Bitmap>) : Gfx {
    constructor(assets: AssetManager) : this(load(assets), HashMap())

    lateinit var c: Canvas
    /** Device pixels per virtual unit, so cached bitmaps are pixel-sharp. */
    var baseScale = 1f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val bmpP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val r = RectF()
    private val path = Path()

    fun clearCache() { for (b in cache.values) b.recycle(); cache.clear() }

    override fun save() { c.save() }
    override fun restore() { c.restore() }
    override fun translate(x: Float, y: Float) { c.translate(x, y) }
    override fun scale(s: Float) { c.scale(s, s) }
    override fun clipCircle(cx: Float, cy: Float, r: Float) {
        path.reset(); path.addCircle(cx, cy, r, Path.Direction.CW); c.clipPath(path)
    }
    override fun clipRect(x: Float, y: Float, w: Float, h: Float) { c.clipRect(x, y, x + w, y + h) }

    override fun rect(x: Float, y: Float, w: Float, h: Float, color: Int) {
        fill.color = color; c.drawRect(x, y, x + w, y + h, fill)
    }
    override fun round(x: Float, y: Float, w: Float, h: Float, r: Float, color: Int) {
        fill.color = color; this.r.set(x, y, x + w, y + h); c.drawRoundRect(this.r, r, r, fill)
    }
    override fun roundStroke(x: Float, y: Float, w: Float, h: Float, r: Float, width: Float, color: Int) {
        st(width, color, false); this.r.set(x, y, x + w, y + h); c.drawRoundRect(this.r, r, r, stroke)
    }
    override fun circle(cx: Float, cy: Float, r: Float, color: Int) { fill.color = color; c.drawCircle(cx, cy, r, fill) }
    override fun ring(cx: Float, cy: Float, r: Float, width: Float, color: Int) { st(width, color, false); c.drawCircle(cx, cy, r, stroke) }
    override fun arc(cx: Float, cy: Float, r: Float, startDeg: Float, sweepDeg: Float, width: Float, color: Int, roundCap: Boolean) {
        st(width, color, roundCap); this.r.set(cx - r, cy - r, cx + r, cy + r)
        c.drawArc(this.r, startDeg, sweepDeg, false, stroke)
    }
    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, color: Int, roundCap: Boolean) {
        st(width, color, roundCap); c.drawLine(x1, y1, x2, y2, stroke)
    }
    override fun polyline(xy: FloatArray, n: Int, width: Float, color: Int) {
        if (n < 2) return
        path.reset(); path.moveTo(xy[0], xy[1])
        for (i in 1 until n) path.lineTo(xy[i * 2], xy[i * 2 + 1])
        st(width, color, true); stroke.strokeJoin = Paint.Join.ROUND
        c.drawPath(path, stroke)
    }
    override fun fillPoly(xy: FloatArray, n: Int, color: Int) {
        if (n < 3) return
        path.reset(); path.moveTo(xy[0], xy[1])
        for (i in 1 until n) path.lineTo(xy[i * 2], xy[i * 2 + 1])
        path.close(); fill.color = color; c.drawPath(path, fill)
    }
    override fun radial(cx: Float, cy: Float, r: Float, inner: Int, outer: Int) {
        if (r <= 0f) return
        fill.shader = RadialGradient(cx, cy, r, inner, outer, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, fill); fill.shader = null
    }
    override fun vgrad(x: Float, y: Float, w: Float, h: Float, top: Int, bottom: Int) {
        fill.shader = LinearGradient(0f, y, 0f, y + h, top, bottom, Shader.TileMode.CLAMP)
        c.drawRect(x, y, x + w, y + h, fill); fill.shader = null
    }

    private fun tp(face: Face, size: Float, tracking: Float): Paint {
        textP.typeface = faces[face]; textP.textSize = size; textP.letterSpacing = tracking
        return textP
    }
    override fun text(s: String, x: Float, y: Float, face: Face, size: Float, color: Int, align: Align, tracking: Float) {
        val p = tp(face, size, tracking); p.color = color
        val w = when (align) { Align.LEFT -> 0f; else -> p.measureText(s) }
        c.drawText(s, when (align) { Align.LEFT -> x; Align.CENTER -> x - w / 2; Align.RIGHT -> x - w }, y, p)
    }
    override fun textWidth(s: String, face: Face, size: Float, tracking: Float): Float = tp(face, size, tracking).measureText(s)

    override fun cached(key: String, x: Float, y: Float, w: Float, h: Float, draw: (Gfx) -> Unit) {
        val k = "$key@$baseScale"
        var b = cache[k]
        if (b == null || b.isRecycled) {
            if (cache.size > 48) clearCache()
            val bw = Math.ceil((w * baseScale).toDouble()).toInt().coerceAtLeast(1)
            val bh = Math.ceil((h * baseScale).toDouble()).toInt().coerceAtLeast(1)
            b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val sub = AndroidGfx(faces, cache)
            sub.c = Canvas(b); sub.baseScale = baseScale
            sub.c.scale(baseScale, baseScale)
            draw(sub)
            cache[k] = b
        }
        r.set(x, y, x + w, y + h)
        c.drawBitmap(b, null, r, bmpP)
    }

    private fun st(width: Float, color: Int, roundCap: Boolean) {
        stroke.strokeWidth = width; stroke.color = color
        stroke.strokeCap = if (roundCap) Paint.Cap.ROUND else Paint.Cap.BUTT
        stroke.strokeJoin = Paint.Join.MITER
    }

    companion object {
        private fun load(assets: AssetManager): Map<Face, Typeface> {
            val m = HashMap<Face, Typeface>()
            for (f in Face.values()) m[f] = try { Typeface.createFromAsset(assets, "fonts/${f.file}") } catch (e: Exception) {
                if (f.name.startsWith("COND")) Typeface.create("sans-serif-condensed", Typeface.BOLD) else Typeface.DEFAULT_BOLD
            }
            return m
        }
    }
}
