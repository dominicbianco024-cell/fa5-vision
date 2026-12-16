package com.fa5.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.RectF
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/** One detection, in source-frame pixel coordinates. */
class Det(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val score: Float, val cls: Int)

object Labels {
    /** COCO ids we care about on the road. */
    val ids = intArrayOf(0, 1, 2, 3, 5, 7, 9, 11)
    fun name(c: Int): String = when (c) {
        0 -> "PERSON"; 1 -> "BIKE"; 2 -> "CAR"; 3 -> "MOTO"; 5 -> "BUS"; 7 -> "TRUCK"
        9 -> "LIGHT"; 11 -> "STOP"; else -> "OBJ"
    }
    fun isVehicle(c: Int) = c == 2 || c == 3 || c == 5 || c == 7
    /** Car/truck/bus/moto share one NMS + tracking group so a pickup isn't boxed twice. */
    fun group(c: Int) = if (isVehicle(c)) 100 else c
}

object Geo {
    fun iou(ax1: Float, ay1: Float, ax2: Float, ay2: Float, bx1: Float, by1: Float, bx2: Float, by2: Float): Float {
        val iw = max(0f, min(ax2, bx2) - max(ax1, bx1))
        val ih = max(0f, min(ay2, by2) - max(ay1, by1))
        val inter = iw * ih
        val u = (ax2 - ax1) * (ay2 - ay1) + (bx2 - bx1) * (by2 - by1) - inter
        return if (u <= 0f) 0f else inter / u
    }
    fun iou(a: Det, b: Det) = iou(a.x1, a.y1, a.x2, a.y2, b.x1, b.y1, b.x2, b.y2)
    fun iou(a: RectF, b: Det) = iou(a.left, a.top, a.right, a.bottom, b.x1, b.y1, b.x2, b.y2)
}

object Assets {
    fun bytes(ctx: Context, path: String): ByteArray = ctx.assets.open(path).use { it.readBytes() }
}

/**
 * YOLO11n (COCO) running on ONNX Runtime.
 * Input: letterboxed RGB, NCHW float 0..1. Output: [1, 84, anchors] = cx,cy,w,h + 80 class scores.
 */
class Detector(ctx: Context, threads: Int, nnapi: Boolean) : AutoCloseable {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private var buf: FloatBuffer? = null
    var lastMs = 0L
        private set

    init {
        val opts = OrtSession.SessionOptions()
        opts.setIntraOpNumThreads(threads.coerceIn(1, 8))
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        if (nnapi) {
            try { opts.addNnapi() } catch (_: Throwable) { }
        }
        session = env.createSession(Assets.bytes(ctx, "models/yolo11n.onnx"), opts)
        inputName = session.inputNames.iterator().next()
    }

    /**
     * @param px ARGB pixels of the w×h letterboxed image
     * @param r, dx, dy letterbox scale/offset, used to map boxes back to the source frame
     */
    fun detect(px: IntArray, w: Int, h: Int, conf: Float, r: Float, dx: Float, dy: Float): List<Det> {
        val n = w * h
        var fb = buf
        if (fb == null || fb.capacity() != 3 * n) {
            fb = ByteBuffer.allocateDirect(12 * n).order(ByteOrder.nativeOrder()).asFloatBuffer()
            buf = fb
        }
        val f = fb!!
        for (i in 0 until n) {
            val p = px[i]
            f.put(i, ((p shr 16) and 0xFF) * INV255)
            f.put(n + i, ((p shr 8) and 0xFF) * INV255)
            f.put(2 * n + i, (p and 0xFF) * INV255)
        }
        f.rewind()

        val t0 = SystemClock.elapsedRealtime()
        val pair = OnnxTensor.createTensor(env, f, longArrayOf(1, 3, h.toLong(), w.toLong())).use { input ->
            session.run(mapOf(inputName to input)).use { res ->
                val t = res.get(0) as OnnxTensor
                val anchors = t.info.shape[2].toInt()
                val ob = t.floatBuffer
                val arr = FloatArray(ob.remaining())
                ob.get(arr)
                Pair(anchors, arr)
            }
        }
        lastMs = SystemClock.elapsedRealtime() - t0
        val anchors = pair.first
        val out = pair.second

        val cand = ArrayList<Det>()
        for (i in 0 until anchors) {
            var bc = -1
            var bs = conf
            for (c in Labels.ids) {
                val s = out[(4 + c) * anchors + i]
                if (s > bs) { bs = s; bc = c }
            }
            if (bc < 0) continue
            val cx = out[i]
            val cy = out[anchors + i]
            val bw = out[2 * anchors + i]
            val bh = out[3 * anchors + i]
            cand.add(Det((cx - bw / 2 - dx) / r, (cy - bh / 2 - dy) / r, (cx + bw / 2 - dx) / r, (cy + bh / 2 - dy) / r, bs, bc))
        }
        return nms(cand, 0.5f)
    }

    private fun nms(c: ArrayList<Det>, thr: Float): List<Det> {
        c.sortByDescending { it.score }
        val keep = ArrayList<Det>()
        for (d in c) {
            var ok = true
            for (k in keep) {
                if (Labels.group(k.cls) == Labels.group(d.cls) && Geo.iou(k, d) > thr) { ok = false; break }
            }
            if (ok) keep.add(d)
            if (keep.size >= 60) break
        }
        return keep
    }

    override fun close() { session.close() }

    companion object { const val INV255 = 1f / 255f }
}
