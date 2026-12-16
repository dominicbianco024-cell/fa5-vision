package com.fa5.vision

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Feeds RTSP NAL units into a hardware decoder that renders onto the TextureView's surface. */
class NalDecoder(
    private val surface: Surface,
    private val onSize: (Int, Int) -> Unit,
    private val onFirstFrame: () -> Unit,
    private val log: (String) -> Unit,
) : RtspSink {
    private var hevc = false
    private var vps: ByteArray? = null
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private val au = ByteArrayOutputStream(1 shl 18)
    private var auKey = false
    private var codec: MediaCodec? = null
    private var firstTs = -1L
    private var lastRaw = -1L
    private var wrap = 0L
    @Volatile var frames = 0L
        private set
    private var warnedParams = false
    private val info = MediaCodec.BufferInfo()

    override fun onSetup(codec: String, params: List<ByteArray>) {
        hevc = codec == "H265"
        for (p in params) remember(p)
    }

    private fun type(n: ByteArray) = if (hevc) (n[0].toInt() shr 1) and 0x3F else n[0].toInt() and 0x1F

    private fun remember(n: ByteArray) {
        if (n.isEmpty()) return
        val t = type(n)
        if (hevc) {
            when (t) { 32 -> vps = n; 33 -> sps = n; 34 -> pps = n }
        } else {
            when (t) { 7 -> sps = n; 8 -> pps = n }
        }
    }

    override fun onNal(nal: ByteArray, rtpTs: Long) {
        remember(nal)
        val t = type(nal)
        if (if (hevc) t in 16..21 else t == 5) auKey = true
        au.write(SC)
        au.write(nal)
    }

    override fun onAccessUnitEnd(rtpTs: Long) {
        if (au.size() == 0) return
        val data = au.toByteArray()
        au.reset()
        val key = auKey
        auKey = false
        var c = codec
        if (c == null) {
            if (!key) return // wait for a keyframe
            if (sps == null || pps == null || (hevc && vps == null)) {
                if (!warnedParams) { log("Keyframe arrived but no SPS/PPS yet — waiting"); warnedParams = true }
                return
            }
            c = configure() ?: return
        }
        try {
            feed(c, data, pts(rtpTs))
            drain(c)
        } catch (e: Exception) {
            log("Decoder error: ${e.message ?: e.javaClass.simpleName} — restarting decoder")
            release()
        }
    }

    private fun pts(raw: Long): Long {
        if (lastRaw >= 0 && raw < lastRaw - 0x7FFFFFFFL) wrap += 1L shl 32
        lastRaw = raw
        val ext = raw + wrap
        if (firstTs < 0) firstTs = ext
        return (ext - firstTs) * 1_000_000L / 90_000L
    }

    private fun configure(): MediaCodec? {
        val mime = if (hevc) "video/hevc" else "video/avc"
        return try {
            val f = MediaFormat.createVideoFormat(mime, 1920, 1080)
            if (hevc) {
                f.setByteBuffer("csd-0", ByteBuffer.wrap(SC + vps!! + SC + sps!! + SC + pps!!))
            } else {
                f.setByteBuffer("csd-0", ByteBuffer.wrap(SC + sps!!))
                f.setByteBuffer("csd-1", ByteBuffer.wrap(SC + pps!!))
            }
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 shl 20)
            if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            val c = MediaCodec.createDecoderByType(mime)
            c.configure(f, surface, null, 0)
            c.start()
            codec = c
            log("Decoder started: ${c.name} ($mime)")
            c
        } catch (e: Exception) {
            log("Decoder failed to start: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    private fun feed(c: MediaCodec, data: ByteArray, pts: Long) {
        val idx = c.dequeueInputBuffer(30_000)
        if (idx < 0) return
        val ib = c.getInputBuffer(idx) ?: return
        ib.clear()
        if (data.size > ib.remaining()) {
            c.queueInputBuffer(idx, 0, 0, pts, 0)
            log("Frame too big for decoder (${data.size} bytes) — skipped")
            return
        }
        ib.put(data)
        c.queueInputBuffer(idx, 0, data.size, pts, 0)
    }

    private fun drain(c: MediaCodec) {
        while (true) {
            val o = c.dequeueOutputBuffer(info, 0)
            when {
                o >= 0 -> {
                    c.releaseOutputBuffer(o, true)
                    frames++
                    if (frames == 1L) onFirstFrame()
                }
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val of = c.outputFormat
                    var w = of.getInteger(MediaFormat.KEY_WIDTH)
                    var h = of.getInteger(MediaFormat.KEY_HEIGHT)
                    if (of.containsKey("crop-right") && of.containsKey("crop-left")) w = of.getInteger("crop-right") - of.getInteger("crop-left") + 1
                    if (of.containsKey("crop-bottom") && of.containsKey("crop-top")) h = of.getInteger("crop-bottom") - of.getInteger("crop-top") + 1
                    log("Video size ${w}×$h")
                    onSize(w, h)
                }
                else -> return
            }
        }
    }

    fun release() {
        try { codec?.stop() } catch (_: Exception) { }
        try { codec?.release() } catch (_: Exception) { }
        codec = null
    }

    companion object { val SC = byteArrayOf(0, 0, 0, 1) }
}

/** RTSP via [RtspLite] + [NalDecoder]. Runs in this app's process, alternating TCP/UDP on retries. */
class RtspLiteSource(
    private val vs: VideoSurface,
    private val url: String,
    private val forceTcp: Boolean,
    private val maxW: () -> Int,
    private val onVideoSize: (Int, Int) -> Unit,
) : FrameSource {
    override val label = "RTSP"
    override var onStatus: ((String) -> Unit)? = null
    @Volatile private var stopped = true
    @Volatile private var live = false
    @Volatile private var client: RtspLite? = null
    private var thread: Thread? = null
    @Volatile private var vw = 0
    @Volatile private var vh = 0
    private var buf: Bitmap? = null

    override fun start() {
        stopped = false
        vs.whenReady { st ->
            if (stopped) return@whenReady
            val s = Surface(st)
            val t = Thread({ loop(s) }, "rtsp")
            thread = t
            t.start()
        }
    }

    private fun loop(s: Surface) {
        var attempt = 0
        StreamDebug.add("=== RTSP $url")
        while (!stopped) {
            val tcp = forceTcp || attempt % 2 == 0
            val dec = NalDecoder(
                s,
                onSize = { w, h -> vw = w; vh = h; onVideoSize(w, h) },
                onFirstFrame = { live = true; onStatus?.invoke("LIVE") },
                log = { StreamDebug.add(it) },
            )
            val c = RtspLite(url, dec) { line ->
                StreamDebug.add(line)
                if (!live && (line.startsWith("→") || line.startsWith("Playing") || line.startsWith("First RTP") || line.startsWith("Connecting"))) {
                    onStatus?.invoke(line.removePrefix("→ ").take(70))
                }
            }
            client = c
            try {
                c.play(tcp, !forceTcp)
            } catch (e: Exception) {
                if (!stopped) {
                    val msg = e.message ?: e.javaClass.simpleName
                    StreamDebug.add("✖ $msg")
                    onStatus?.invoke("$msg — retrying")
                }
            } finally {
                live = false
                try { c.stop() } catch (_: Exception) { }
                dec.release()
            }
            attempt++
            if (!stopped) {
                try { Thread.sleep((800L * attempt).coerceAtMost(4000L)) } catch (_: InterruptedException) { break }
            }
        }
        try { s.release() } catch (_: Exception) { }
    }

    override fun stop() {
        stopped = true
        live = false
        vs.cancel()
        try { client?.stop() } catch (_: Exception) { }
        thread?.interrupt()
        thread = null
    }

    override fun grab(): Bitmap? {
        if (!live || vw == 0 || vh == 0 || !vs.view.isAvailable) return null
        val cs = captureSize(vw, vh, maxW())
        var b = buf
        if (b == null || b.width != cs[0] || b.height != cs[1]) {
            b = Bitmap.createBitmap(cs[0], cs[1], Bitmap.Config.ARGB_8888)
            buf = b
        }
        return vs.view.getBitmap(b!!)
    }
}
