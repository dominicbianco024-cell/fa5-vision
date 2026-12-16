package com.fa5.vision

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PlateRead(val text: String, val conf: Float, val minConf: Float, val box: RectF)

/**
 * Two-stage plate reader:
 *  1. YOLOv9-t plate detector (end-to-end NMS, 256×256) on the lower part of a vehicle box.
 *  2. CCT-XS plate OCR (64×128 RGB uint8 → 10 slots × 37 chars, softmax).
 */
class PlateReader(ctx: Context, threads: Int) : AutoCloseable {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val det: OrtSession
    private val ocr: OrtSession
    private val detIn: String
    private val ocrIn: String

    private val lb = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888)
    private val lbCanvas = Canvas(lb)
    private val pc = Bitmap.createBitmap(OW, OH, Bitmap.Config.ARGB_8888)
    private val pcCanvas = Canvas(pc)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val px = IntArray(S * S)
    private val pcPx = IntArray(OW * OH)
    private val fb = ByteBuffer.allocateDirect(4 * 3 * S * S).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val bb = ByteBuffer.allocateDirect(OW * OH * 3).order(ByteOrder.nativeOrder())
    private val src = Rect()
    private val dst = RectF()

    init {
        val opts = OrtSession.SessionOptions()
        opts.setIntraOpNumThreads(threads.coerceIn(1, 4))
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        det = env.createSession(Assets.bytes(ctx, "models/plate_det_256.onnx"), opts)
        ocr = env.createSession(Assets.bytes(ctx, "models/plate_ocr.onnx"), opts)
        detIn = det.inputNames.iterator().next()
        ocrIn = ocr.inputNames.iterator().next()
    }

    /** @param tryMirror also read the plate flipped left-right and keep the better read (mirrored rear views). */
    fun read(frame: Bitmap, b: RectF, tryMirror: Boolean = false): PlateRead? {
        val fw = frame.width
        val fh = frame.height
        val bw = b.width()
        val bh = b.height()
        // Plates live in the lower ~70% of a vehicle box.
        val cx1 = max(0, (b.left - 0.05f * bw).toInt())
        val cx2 = min(fw, (b.right + 0.05f * bw).toInt())
        val cy1 = max(0, (b.top + 0.30f * bh).toInt())
        val cy2 = min(fh, (b.bottom + 0.05f * bh).toInt())
        val cw = cx2 - cx1
        val ch = cy2 - cy1
        if (cw < 16 || ch < 16) return null

        // ---- stage 1: letterbox crop to 256 and find the plate ----
        val r = min(S.toFloat() / cw, S.toFloat() / ch)
        val nw = (cw * r).roundToInt()
        val nh = (ch * r).roundToInt()
        val dx = (S - nw) / 2
        val dy = (S - nh) / 2
        lbCanvas.drawColor(GRAY)
        src.set(cx1, cy1, cx2, cy2)
        dst.set(dx.toFloat(), dy.toFloat(), (dx + nw).toFloat(), (dy + nh).toFloat())
        lbCanvas.drawBitmap(frame, src, dst, paint)
        lb.getPixels(px, 0, S, 0, 0, S, S)
        val n = S * S
        for (i in 0 until n) {
            val p = px[i]
            fb.put(i, ((p shr 16) and 0xFF) * Detector.INV255)
            fb.put(n + i, ((p shr 8) and 0xFF) * Detector.INV255)
            fb.put(2 * n + i, (p and 0xFF) * Detector.INV255)
        }
        fb.rewind()

        val best = FloatArray(5) // x1,y1,x2,y2,score (in 256 space)
        OnnxTensor.createTensor(env, fb, longArrayOf(1, 3, S.toLong(), S.toLong())).use { t ->
            det.run(mapOf(detIn to t)).use { res ->
                val o = res.get(0) as OnnxTensor
                val rows = o.info.shape[0].toInt()
                val f = o.floatBuffer
                for (k in 0 until rows) {
                    val s = f.get(k * 7 + 6)
                    if (s >= 0.35f && s > best[4]) {
                        best[0] = f.get(k * 7 + 1); best[1] = f.get(k * 7 + 2)
                        best[2] = f.get(k * 7 + 3); best[3] = f.get(k * 7 + 4)
                        best[4] = s
                    }
                }
            }
        }
        if (best[4] <= 0f) return null

        val px1 = (best[0] - dx) / r + cx1
        val py1 = (best[1] - dy) / r + cy1
        val px2 = (best[2] - dx) / r + cx1
        val py2 = (best[3] - dy) / r + cy1
        val pw = px2 - px1
        val ph = py2 - py1
        val qx1 = max(0, (px1 - 0.06f * pw).toInt())
        val qx2 = min(fw, (px2 + 0.06f * pw).toInt())
        val qy1 = max(0, (py1 - 0.12f * ph).toInt())
        val qy2 = min(fh, (py2 + 0.12f * ph).toInt())
        if (qx2 - qx1 < 8 || qy2 - qy1 < 4) return null

        // ---- stage 2: OCR on a 128×64 RGB crop (and mirrored, if asked) ----
        src.set(qx1, qy1, qx2, qy2)
        dst.set(0f, 0f, OW.toFloat(), OH.toFloat())
        val box = RectF(qx1.toFloat(), qy1.toFloat(), qx2.toFloat(), qy2.toFloat())
        pcCanvas.drawBitmap(frame, src, dst, paint)
        val a = readCrop(box)
        if (!tryMirror) return a
        pcCanvas.save()
        pcCanvas.scale(-1f, 1f, OW / 2f, 0f)
        pcCanvas.drawBitmap(frame, src, dst, paint)
        pcCanvas.restore()
        val m = readCrop(box)
        return when {
            a == null -> m
            m == null -> a
            m.conf > a.conf -> m
            else -> a
        }
    }

    /** OCR whatever is currently drawn in the 128×64 crop. */
    private fun readCrop(box: RectF): PlateRead? {
        pc.getPixels(pcPx, 0, OW, 0, 0, OW, OH)
        bb.clear()
        for (p in pcPx) {
            bb.put(((p shr 16) and 0xFF).toByte())
            bb.put(((p shr 8) and 0xFF).toByte())
            bb.put((p and 0xFF).toByte())
        }
        bb.rewind()
        val sb = StringBuilder()
        var sum = 0f
        var mn = 1f
        OnnxTensor.createTensor(env, bb, longArrayOf(1, OH.toLong(), OW.toLong(), 3), OnnxJavaType.UINT8).use { t ->
            ocr.run(mapOf(ocrIn to t)).use { res ->
                val o = res.get(0) as OnnxTensor
                val shape = o.info.shape
                val slots = shape[1].toInt()
                val nc = shape[2].toInt()
                val f = o.floatBuffer
                for (s in 0 until slots) {
                    var bi = 0
                    var bp = -1f
                    for (c in 0 until nc) {
                        val v = f.get(s * nc + c)
                        if (v > bp) { bp = v; bi = c }
                    }
                    if (bi >= ALPHABET.length) continue
                    val ch = ALPHABET[bi]
                    if (ch == '_') continue
                    sb.append(ch)
                    sum += bp
                    if (bp < mn) mn = bp
                }
            }
        }
        if (sb.isEmpty()) return null
        return PlateRead(sb.toString(), sum / sb.length, mn, box)
    }

    override fun close() {
        det.close(); ocr.close()
    }

    companion object {
        const val S = 256
        const val OW = 128
        const val OH = 64
        const val GRAY = 0xFF727272.toInt()
        const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_"
    }
}
