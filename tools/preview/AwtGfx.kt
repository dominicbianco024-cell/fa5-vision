// Draws the app's real screens on a PC, through the same Gfx calls the head unit uses.
import com.redline.hu.gfx.*
import java.awt.*
import java.awt.font.TextAttribute
import java.awt.geom.*
import java.awt.image.BufferedImage
import java.io.File

class AwtGfx(private var g: Graphics2D, private val fonts: Map<Face, Font>) : Gfx {
    private val stack = ArrayDeque<Graphics2D>()
    init { hints(g) }
    private fun hints(q: Graphics2D) {
        q.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); q.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        q.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON); q.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    }
    private fun col(c: Int) = Color(c, true)
    override fun save() { stack.addLast(g); g = g.create() as Graphics2D }
    override fun restore() { g.dispose(); g = stack.removeLast() }
    override fun translate(x: Float, y: Float) { g.translate(x.toDouble(), y.toDouble()) }
    override fun scale(s: Float) { g.scale(s.toDouble(), s.toDouble()) }
    override fun clipCircle(cx: Float, cy: Float, r: Float) { g.clip(Ellipse2D.Float(cx - r, cy - r, 2 * r, 2 * r)) }
    override fun clipRect(x: Float, y: Float, w: Float, h: Float) { g.clip(Rectangle2D.Float(x, y, w, h)) }
    override fun rect(x: Float, y: Float, w: Float, h: Float, color: Int) { g.color = col(color); g.fill(Rectangle2D.Float(x, y, w, h)) }
    override fun round(x: Float, y: Float, w: Float, h: Float, r: Float, color: Int) { g.color = col(color); g.fill(RoundRectangle2D.Float(x, y, w, h, 2 * r, 2 * r)) }
    override fun roundStroke(x: Float, y: Float, w: Float, h: Float, r: Float, width: Float, color: Int) { st(width, color, false); g.draw(RoundRectangle2D.Float(x, y, w, h, 2 * r, 2 * r)) }
    override fun circle(cx: Float, cy: Float, r: Float, color: Int) { g.color = col(color); g.fill(Ellipse2D.Float(cx - r, cy - r, 2 * r, 2 * r)) }
    override fun ring(cx: Float, cy: Float, r: Float, width: Float, color: Int) { st(width, color, false); g.draw(Ellipse2D.Float(cx - r, cy - r, 2 * r, 2 * r)) }
    override fun arc(cx: Float, cy: Float, r: Float, startDeg: Float, sweepDeg: Float, width: Float, color: Int, roundCap: Boolean) { st(width, color, roundCap); g.draw(Arc2D.Float(cx - r, cy - r, 2 * r, 2 * r, -startDeg, -sweepDeg, Arc2D.OPEN)) }
    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, color: Int, roundCap: Boolean) { st(width, color, roundCap); g.draw(Line2D.Float(x1, y1, x2, y2)) }
    private fun path(xy: FloatArray, n: Int) = Path2D.Float().apply { moveTo(xy[0], xy[1]); for (i in 1 until n) lineTo(xy[2 * i], xy[2 * i + 1]) }
    override fun polyline(xy: FloatArray, n: Int, width: Float, color: Int) { g.stroke = BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.color = col(color); g.draw(path(xy, n)) }
    override fun fillPoly(xy: FloatArray, n: Int, color: Int) { g.color = col(color); g.fill(path(xy, n).apply { closePath() }) }
    override fun radial(cx: Float, cy: Float, r: Float, inner: Int, outer: Int) { g.paint = RadialGradientPaint(cx, cy, r, floatArrayOf(0f, 1f), arrayOf(col(inner), col(outer))); g.fill(Ellipse2D.Float(cx - r, cy - r, 2 * r, 2 * r)) }
    override fun vgrad(x: Float, y: Float, w: Float, h: Float, top: Int, bottom: Int) { g.paint = GradientPaint(0f, y, col(top), 0f, y + h, col(bottom)); g.fill(Rectangle2D.Float(x, y, w, h)) }
    private fun f(face: Face, size: Float, tr: Float) = fonts[face]!!.deriveFont(mapOf(TextAttribute.SIZE to size, TextAttribute.TRACKING to tr))
    override fun text(s: String, x: Float, y: Float, face: Face, size: Float, color: Int, align: Align, tracking: Float) {
        g.font = f(face, size, tracking); g.color = col(color); val w = if (align == Align.LEFT) 0f else textWidth(s, face, size, tracking)
        g.drawString(s, if (align == Align.LEFT) x else if (align == Align.CENTER) x - w / 2 else x - w, y)
    }
    override fun textWidth(s: String, face: Face, size: Float, tracking: Float): Float = f(face, size, tracking).getStringBounds(s, g.fontRenderContext).width.toFloat()
    override fun cached(key: String, x: Float, y: Float, w: Float, h: Float, draw: (Gfx) -> Unit) { save(); translate(x, y); draw(this); restore() }
    private fun st(w: Float, c: Int, round: Boolean) { g.stroke = BasicStroke(w, if (round) BasicStroke.CAP_ROUND else BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER); g.color = col(c) }

    companion object {
        fun fonts(dir: String) = Face.values().associateWith { Font.createFont(Font.TRUETYPE_FONT, File(dir, it.file)) }
        fun image(w: Int, h: Int, fonts: Map<Face, Font>, scale: Double = 1.0, draw: (AwtGfx) -> Unit): BufferedImage {
            val im = BufferedImage((w * scale).toInt(), (h * scale).toInt(), BufferedImage.TYPE_INT_RGB); val q = im.createGraphics(); q.scale(scale, scale); draw(AwtGfx(q, fonts)); q.dispose(); return im
        }
    }
}
