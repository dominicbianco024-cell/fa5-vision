package com.fa5.vision

import android.graphics.RectF

/**
 * Classic bird's-eye lane finder, tuned to be cheap on a head-unit CPU:
 *  - inverse-perspective LUT (trapezoid on the road → 160×240 top-down grid)
 *  - "bright stripe" filter on (R+G)/2 so white AND yellow paint both pop
 *  - histogram base + sliding windows per side → quadratic fit x(t), t = v/BH
 *  - temporal smoothing, hold-over and single-side inference
 *
 * Output polylines are in the coordinates of the small detector image (caller maps to frame).
 */
class LaneResult(
    val left: FloatArray?, val right: FloatArray?,
    val inferredL: Boolean, val inferredR: Boolean,
    /** Lane-centre offset from car centre in metres (+ = lane centre is to the right → car drifting left). NaN if unknown. */
    val offsetM: Float,
    /** Calibration trapezoid TL,TR,BR,BL (x,y pairs) in small-image coords. */
    val trap: FloatArray,
)

class LaneDetector {
    private val lut = IntArray(BW * BH)
    private val hinv = DoubleArray(9)
    private var key = ""
    private val trap = FloatArray(8)
    private val bev = IntArray(BW * BH)
    private val bin = BooleanArray(BW * BH)
    private val hist = IntArray(BW)
    private val xs = FloatArray(BW * BH)
    private val ys = FloatArray(BW * BH)

    private var sL: DoubleArray? = null
    private var sR: DoubleArray? = null
    private var lastL = 0L
    private var lastR = 0L
    private var laneWidth = BW * 0.4

    fun process(px: IntArray, w: Int, h: Int, cr: RectF, p: Prefs, now: Long): LaneResult {
        val cx = cr.left + p.laneCx * cr.width()
        val top = cr.top + p.laneTop * cr.height()
        val bot = cr.top + p.laneBottom * cr.height()
        val thw = p.laneTopHW * cr.width()
        val bhw = p.laneBotHW * cr.width()
        val k = "$w,$h,$cx,$top,$bot,$thw,$bhw"
        if (k != key) {
            key = k
            trap[0] = cx - thw; trap[1] = top
            trap[2] = cx + thw; trap[3] = top
            trap[4] = cx + bhw; trap[5] = bot
            trap[6] = cx - bhw; trap[7] = bot
            buildLut(w, h)
            sL = null; sR = null
        }

        // ---- warp + stripe filter ----
        for (i in 0 until BW * BH) {
            val idx = lut[i]
            bev[i] = if (idx >= 0) {
                val q = px[idx]
                (((q shr 16) and 0xFF) + ((q shr 8) and 0xFF)) shr 1
            } else 0
        }
        java.util.Arrays.fill(bin, false)
        for (v in 0 until BH) {
            val row = v * BW
            for (u in D until BW - D) {
                val c = bev[row + u]
                val s = minOf(c - bev[row + u - D], c - bev[row + u + D])
                if (s > T) bin[row + u] = true
            }
        }
        java.util.Arrays.fill(hist, 0)
        for (v in BH / 2 until BH) {
            val row = v * BW
            for (u in 0 until BW) if (bin[row + u]) hist[u]++
        }

        val cL = fitSide(base((BW * 0.08).toInt(), BW / 2))
        val cR = fitSide(base(BW / 2, (BW * 0.92).toInt()))

        // ---- pair sanity ----
        var okL = cL != null
        var okR = cR != null
        if (cL != null && cR != null) {
            val w1 = x(cR, 1.0) - x(cL, 1.0)
            val w0 = x(cR, 0.0) - x(cL, 0.0)
            if (w1 < BW * 0.22 || w1 > BW * 0.70 || w0 < 0.5 * w1 || w0 > 1.8 * w1) {
                okL = false; okR = false
            } else {
                laneWidth = laneWidth * 0.8 + w1 * 0.2
            }
        }
        if (okL && cL != null) { sL = ema(sL, cL); lastL = now }
        if (okR && cR != null) { sR = ema(sR, cR); lastR = now }
        if (now - lastL > HOLD_MS) sL = null
        if (now - lastR > HOLD_MS) sR = null

        var outL = sL
        var outR = sR
        var infL = false
        var infR = false
        if (outL == null && outR != null) { outL = shift(outR, -laneWidth); infL = true }
        if (outR == null && outL != null && !infL) { outR = shift(outL, laneWidth); infR = true }

        var offset = Float.NaN
        if (outL != null && outR != null) {
            val xl = x(outL, 1.0)
            val xr = x(outR, 1.0)
            val wid = xr - xl
            if (wid > 1) offset = (((xl + xr) / 2 - BW / 2.0) / wid * 3.7).toFloat()
        }
        return LaneResult(outL?.let { poly(it) }, outR?.let { poly(it) }, infL, infR, offset, trap.copyOf())
    }

    private fun base(lo: Int, hi: Int): Int {
        var bi = -1
        var bv = 3
        for (u in lo until hi) if (hist[u] > bv) { bv = hist[u]; bi = u }
        return bi
    }

    /** Sliding windows from the base up; returns (a,b,c) of x = a t² + b t + c, t = v/BH. */
    private fun fitSide(x0: Int): DoubleArray? {
        if (x0 < 0) return null
        val wh = BH / NWIN
        var xc = x0
        var cnt = 0
        var vmin = BH
        var vmax = 0
        for (k in 0 until NWIN) {
            val v1 = BH - (k + 1) * wh
            val v2 = BH - k * wh
            var sx = 0
            var nn = 0
            val ulo = maxOf(0, xc - MARGIN)
            val uhi = minOf(BW, xc + MARGIN)
            for (v in v1 until v2) {
                val row = v * BW
                for (u in ulo until uhi) {
                    if (bin[row + u]) {
                        xs[cnt] = u.toFloat(); ys[cnt] = v.toFloat(); cnt++
                        sx += u; nn++
                        if (v < vmin) vmin = v
                        if (v > vmax) vmax = v
                    }
                }
            }
            if (nn >= 5) xc = sx / nn
        }
        if (cnt < 25) return null
        // normal equations in t
        var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var s3 = 0.0; var s4 = 0.0
        var t0 = 0.0; var t1 = 0.0; var t2 = 0.0
        for (i in 0 until cnt) {
            val t = ys[i] / BH.toDouble()
            val xv = xs[i].toDouble()
            val tt = t * t
            s0 += 1; s1 += t; s2 += tt; s3 += tt * t; s4 += tt * tt
            t0 += xv; t1 += xv * t; t2 += xv * tt
        }
        return if (vmax - vmin < BH * 0.35) {
            val det = s2 * s0 - s1 * s1
            if (kotlin.math.abs(det) < 1e-9) return null
            val b = (t1 * s0 - s1 * t0) / det
            val c = (s2 * t0 - s1 * t1) / det
            doubleArrayOf(0.0, b, c)
        } else {
            solve3(s4, s3, s2, s3, s2, s1, s2, s1, s0, t2, t1, t0)
        }
    }

    private fun solve3(a11: Double, a12: Double, a13: Double, a21: Double, a22: Double, a23: Double,
                       a31: Double, a32: Double, a33: Double, b1: Double, b2: Double, b3: Double): DoubleArray? {
        val det = a11 * (a22 * a33 - a23 * a32) - a12 * (a21 * a33 - a23 * a31) + a13 * (a21 * a32 - a22 * a31)
        if (kotlin.math.abs(det) < 1e-12) return null
        val d1 = b1 * (a22 * a33 - a23 * a32) - a12 * (b2 * a33 - a23 * b3) + a13 * (b2 * a32 - a22 * b3)
        val d2 = a11 * (b2 * a33 - a23 * b3) - b1 * (a21 * a33 - a23 * a31) + a13 * (a21 * b3 - b2 * a31)
        val d3 = a11 * (a22 * b3 - b2 * a32) - a12 * (a21 * b3 - b2 * a31) + b1 * (a21 * a32 - a22 * a31)
        return doubleArrayOf(d1 / det, d2 / det, d3 / det)
    }

    private fun x(c: DoubleArray, t: Double) = c[0] * t * t + c[1] * t + c[2]
    private fun ema(prev: DoubleArray?, cur: DoubleArray): DoubleArray =
        if (prev == null) cur.copyOf() else DoubleArray(3) { prev[it] * 0.65 + cur[it] * 0.35 }
    private fun shift(c: DoubleArray, d: Double) = doubleArrayOf(c[0], c[1], c[2] + d)

    /** 17 points from far (t=0) to near (t=1), mapped back into the small image. */
    private fun poly(c: DoubleArray): FloatArray {
        val out = FloatArray(34)
        for (i in 0..16) {
            val t = i / 16.0
            val u = x(c, t)
            val v = t * BH
            val z = hinv[6] * u + hinv[7] * v + hinv[8]
            out[2 * i] = ((hinv[0] * u + hinv[1] * v + hinv[2]) / z).toFloat()
            out[2 * i + 1] = ((hinv[3] * u + hinv[4] * v + hinv[5]) / z).toFloat()
        }
        return out
    }

    private fun buildLut(w: Int, h: Int) {
        val dst = doubleArrayOf(BW * 0.3, 0.0, BW * 0.7, 0.0, BW * 0.7, BH.toDouble(), BW * 0.3, BH.toDouble())
        val src = DoubleArray(8) { trap[it].toDouble() }
        val hm = homography(dst, src) // bird's-eye (u,v) → image (x,y)
        System.arraycopy(hm, 0, hinv, 0, 9)
        for (v in 0 until BH) for (u in 0 until BW) {
            val z = hm[6] * u + hm[7] * v + hm[8]
            val xx = ((hm[0] * u + hm[1] * v + hm[2]) / z).toInt()
            val yy = ((hm[3] * u + hm[4] * v + hm[5]) / z).toInt()
            lut[v * BW + u] = if (xx in 0 until w && yy in 0 until h) yy * w + xx else -1
        }
    }

    companion object {
        const val BW = 160
        const val BH = 240
        const val D = 5
        const val T = 18
        const val NWIN = 12
        const val MARGIN = 12
        const val HOLD_MS = 800L

        /** 3×3 homography mapping 4 points a → b (each x0,y0..x3,y3), via 8×8 Gaussian elimination. */
        fun homography(a: DoubleArray, b: DoubleArray): DoubleArray {
            val m = Array(8) { DoubleArray(9) }
            for (i in 0 until 4) {
                val x = a[2 * i]; val y = a[2 * i + 1]; val u = b[2 * i]; val v = b[2 * i + 1]
                m[2 * i][0] = x; m[2 * i][1] = y; m[2 * i][2] = 1.0; m[2 * i][6] = -u * x; m[2 * i][7] = -u * y; m[2 * i][8] = u
                m[2 * i + 1][3] = x; m[2 * i + 1][4] = y; m[2 * i + 1][5] = 1.0; m[2 * i + 1][6] = -v * x; m[2 * i + 1][7] = -v * y; m[2 * i + 1][8] = v
            }
            for (col in 0 until 8) {
                var piv = col
                for (r in col + 1 until 8) if (kotlin.math.abs(m[r][col]) > kotlin.math.abs(m[piv][col])) piv = r
                val tmp = m[col]; m[col] = m[piv]; m[piv] = tmp
                val d = m[col][col]
                if (kotlin.math.abs(d) < 1e-12) continue
                for (c in col..8) m[col][c] /= d
                for (r in 0 until 8) if (r != col) {
                    val f = m[r][col]
                    if (f != 0.0) for (c in col..8) m[r][c] -= f * m[col][c]
                }
            }
            return doubleArrayOf(m[0][8], m[1][8], m[2][8], m[3][8], m[4][8], m[5][8], m[6][8], m[7][8], 1.0)
        }
    }
}
