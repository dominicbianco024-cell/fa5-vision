package com.fa5.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.widget.ImageView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/** Something that produces frames. grab() is always called on the UI thread. */
interface FrameSource {
    val label: String
    var onStatus: ((String) -> Unit)?
    fun start()
    fun stop()
    fun grab(): Bitmap?
}

/** Owns the TextureView's SurfaceTexture lifecycle so sources can just ask for it. */
class VideoSurface(val view: TextureView) : TextureView.SurfaceTextureListener {
    private var pending: ((SurfaceTexture) -> Unit)? = null
    init { view.surfaceTextureListener = this }
    fun whenReady(cb: (SurfaceTexture) -> Unit) {
        val st = view.surfaceTexture
        if (view.isAvailable && st != null) cb(st) else pending = cb
    }
    fun cancel() { pending = null }
    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { pending?.let { pending = null; it(st) } }
    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
}

/** Capture size for a w×h video, limited to maxW wide (keeps aspect). */
fun captureSize(w: Int, h: Int, maxW: Int): IntArray {
    if (w <= maxW) return intArrayOf(w, h)
    return intArrayOf(maxW, (h.toLong() * maxW / w).toInt().coerceAtLeast(2))
}

/** RTSP stream or a local video file, decoded by the platform MediaPlayer into the TextureView. */
class MediaPlayerSource(
    private val ctx: Context,
    private val vs: VideoSurface,
    private val url: String,
    private val isFile: Boolean,
    private val maxW: () -> Int,
    private val onVideoSize: (Int, Int) -> Unit,
) : FrameSource {
    override val label = if (isFile) "FILE" else "RTSP"
    override var onStatus: ((String) -> Unit)? = null
    private var mp: MediaPlayer? = null
    private var surface: Surface? = null
    private var buf: Bitmap? = null
    @Volatile private var playing = false
    private var vw = 0
    private var vh = 0
    private val main = Handler(Looper.getMainLooper())
    private var stopped = true
    private var retries = 0

    override fun start() {
        stopped = false
        vs.whenReady { open(it) }
    }

    private fun open(st: SurfaceTexture) {
        if (stopped) return
        release()
        onStatus?.invoke(if (isFile) "Opening video…" else "Connecting to $url")
        try {
            val s = Surface(st)
            surface = s
            val p = MediaPlayer()
            mp = p
            p.setSurface(s)
            if (isFile) p.setDataSource(ctx, Uri.parse(url)) else p.setDataSource(url)
            p.setVolume(0f, 0f)
            p.isLooping = isFile
            p.setOnPreparedListener {
                it.start()
                playing = true
                retries = 0
                onStatus?.invoke(if (isFile) "Playing file" else "LIVE")
            }
            p.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0) { vw = w; vh = h; onVideoSize(w, h) }
            }
            p.setOnErrorListener { _, what, extra ->
                playing = false
                onStatus?.invoke("Stream error ($what/$extra) — retrying")
                retry()
                true
            }
            p.setOnCompletionListener { if (!isFile) { playing = false; retry() } }
            p.prepareAsync()
        } catch (e: Exception) {
            onStatus?.invoke("Can't open: ${e.message}")
            retry()
        }
    }

    private fun retry() {
        if (stopped) return
        retries++
        val delay = (1500L * retries).coerceAtMost(8000L)
        main.postDelayed({ vs.whenReady { open(it) } }, delay)
    }

    private fun release() {
        playing = false
        try { mp?.release() } catch (_: Exception) { }
        mp = null
        try { surface?.release() } catch (_: Exception) { }
        surface = null
    }

    override fun stop() {
        stopped = true
        vs.cancel()
        main.removeCallbacksAndMessages(null)
        release()
    }

    override fun grab(): Bitmap? {
        if (!playing || vw == 0 || vh == 0 || !vs.view.isAvailable) return null
        val cs = captureSize(vw, vh, maxW())
        var b = buf
        if (b == null || b.width != cs[0] || b.height != cs[1]) {
            b = Bitmap.createBitmap(cs[0], cs[1], Bitmap.Config.ARGB_8888)
            buf = b
        }
        return vs.view.getBitmap(b!!)
    }
}

/** USB (UVC) or head-unit camera exposed through Camera2. */
class CameraSource(
    private val ctx: Context,
    private val vs: VideoSurface,
    private val wantedId: String,
    private val maxW: () -> Int,
    private val onVideoSize: (Int, Int) -> Unit,
) : FrameSource {
    override val label = "CAM"
    override var onStatus: ((String) -> Unit)? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var surface: Surface? = null
    private var thread: HandlerThread? = null
    private var buf: Bitmap? = null
    @Volatile private var live = false
    private var size = Size(1280, 720)
    private var stopped = true

    override fun start() {
        stopped = false
        vs.whenReady { open(it) }
    }

    private fun open(st: SurfaceTexture) {
        if (stopped) return
        try {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val ids = cm.cameraIdList
            if (ids.isEmpty()) { onStatus?.invoke("No cameras found on this unit"); return }
            val id = if (wantedId.isNotEmpty() && ids.contains(wantedId)) wantedId else ids[0]
            val map = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray()
            size = sizes.minByOrNull { abs(it.width - 1280) + abs(it.height - 720) * 2 } ?: Size(1280, 720)
            st.setDefaultBufferSize(size.width, size.height)
            val s = Surface(st)
            surface = s
            val th = HandlerThread("cam").also { it.start() }
            thread = th
            val h = Handler(th.looper)
            onStatus?.invoke("Opening camera $id…")
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (stopped) { d.close(); return }
                    device = d
                    @Suppress("DEPRECATION")
                    d.createCaptureSession(listOf(s), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(cs: CameraCaptureSession) {
                            session = cs
                            try {
                                val req = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                req.addTarget(s)
                                cs.setRepeatingRequest(req.build(), null, h)
                                live = true
                                onVideoSize(size.width, size.height)
                                onStatus?.invoke("LIVE camera $id ${size.width}×${size.height}")
                            } catch (e: Exception) { onStatus?.invoke("Camera start failed: ${e.message}") }
                        }
                        override fun onConfigureFailed(cs: CameraCaptureSession) { onStatus?.invoke("Camera configure failed") }
                    }, h)
                }
                override fun onDisconnected(d: CameraDevice) { live = false; d.close(); onStatus?.invoke("Camera disconnected") }
                override fun onError(d: CameraDevice, error: Int) { live = false; d.close(); onStatus?.invoke("Camera error $error") }
            }, h)
        } catch (e: SecurityException) {
            onStatus?.invoke("Camera permission needed")
        } catch (e: Exception) {
            onStatus?.invoke("Camera failed: ${e.message}")
        }
    }

    override fun stop() {
        stopped = true
        live = false
        vs.cancel()
        try { session?.close() } catch (_: Exception) { }
        try { device?.close() } catch (_: Exception) { }
        session = null; device = null
        try { surface?.release() } catch (_: Exception) { }
        surface = null
        thread?.quitSafely(); thread = null
    }

    override fun grab(): Bitmap? {
        if (!live || !vs.view.isAvailable) return null
        val cs = captureSize(size.width, size.height, maxW())
        var b = buf
        if (b == null || b.width != cs[0] || b.height != cs[1]) {
            b = Bitmap.createBitmap(cs[0], cs[1], Bitmap.Config.ARGB_8888)
            buf = b
        }
        return vs.view.getBitmap(b!!)
    }
}

/** HTTP MJPEG (multipart/x-mixed-replace) stream, e.g. Novatek's :8192 preview. */
class MjpegSource(
    private val url: String,
    private val view: ImageView,
    private val onVideoSize: (Int, Int) -> Unit,
) : FrameSource {
    override val label = "MJPEG"
    override var onStatus: ((String) -> Unit)? = null
    @Volatile private var running = false
    @Volatile private var latest: Bitmap? = null
    @Volatile private var fresh = false
    private var thread: Thread? = null
    private var conn: HttpURLConnection? = null
    private val main = Handler(Looper.getMainLooper())
    private var lastW = 0
    private var lastH = 0

    override fun start() {
        running = true
        val t = Thread({ loop() }, "mjpeg")
        thread = t
        t.start()
    }

    private fun loop() {
        var backoff = 1000L
        while (running) {
            try {
                onStatus?.invoke("Connecting to $url")
                val c = URL(url).openConnection() as HttpURLConnection
                conn = c
                c.connectTimeout = 4000
                c.readTimeout = 6000
                c.useCaches = false
                val input = BufferedInputStream(c.inputStream, 1 shl 16)
                val jpg = ByteArrayOutputStream(1 shl 18)
                var prev = -1
                var inJpeg = false
                onStatus?.invoke("LIVE")
                backoff = 1000L
                while (running) {
                    val b = input.read()
                    if (b < 0) break
                    if (!inJpeg) {
                        if (prev == 0xFF && b == 0xD8) { inJpeg = true; jpg.reset(); jpg.write(0xFF); jpg.write(0xD8) }
                    } else {
                        jpg.write(b)
                        if (prev == 0xFF && b == 0xD9) {
                            inJpeg = false
                            val bytes = jpg.toByteArray()
                            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            if (bmp != null) publish(bmp)
                        }
                        if (jpg.size() > 8 shl 20) { inJpeg = false; jpg.reset() }
                    }
                    prev = b
                }
            } catch (e: Exception) {
                if (running) onStatus?.invoke("MJPEG error: ${e.message} — retrying")
            } finally {
                try { conn?.disconnect() } catch (_: Exception) { }
            }
            if (!running) break
            try { Thread.sleep(backoff) } catch (_: InterruptedException) { break }
            backoff = (backoff * 2).coerceAtMost(8000L)
        }
    }

    private fun publish(b: Bitmap) {
        latest = b
        fresh = true
        main.post {
            view.setImageBitmap(b)
            if (b.width != lastW || b.height != lastH) { lastW = b.width; lastH = b.height; onVideoSize(b.width, b.height) }
        }
    }

    override fun stop() {
        running = false
        try { conn?.disconnect() } catch (_: Exception) { }
        thread?.interrupt()
        thread = null
        main.removeCallbacksAndMessages(null)
    }

    override fun grab(): Bitmap? {
        if (!fresh) return null
        fresh = false
        return latest
    }
}

/**
 * RTSP through Media3 ExoPlayer. Runs inside this app's process, so it follows the app-only
 * dashcam Wi-Fi link (the platform MediaPlayer lives in another process and wouldn't).
 * Small buffers keep the live view close to real time.
 */
class ExoRtspSource(
    private val ctx: Context,
    private val vs: VideoSurface,
    private val url: String,
    private val forceTcp: Boolean,
    private val maxW: () -> Int,
    private val onVideoSize: (Int, Int) -> Unit,
) : FrameSource {
    override val label = "RTSP"
    override var onStatus: ((String) -> Unit)? = null
    private var player: ExoPlayer? = null
    private var surface: Surface? = null
    private var buf: Bitmap? = null
    @Volatile private var playing = false
    private var vw = 0
    private var vh = 0
    private val main = Handler(Looper.getMainLooper())
    private var stopped = true
    private var retries = 0

    override fun start() {
        stopped = false
        vs.whenReady { open(it) }
    }

    private fun open(st: SurfaceTexture) {
        if (stopped) return
        release()
        onStatus?.invoke("Connecting to $url")
        try {
            val s = Surface(st)
            surface = s
            val lc = DefaultLoadControl.Builder().setBufferDurationsMs(300, 1500, 100, 200).build()
            val pl = ExoPlayer.Builder(ctx).setLoadControl(lc).build()
            player = pl
            pl.setVideoSurface(s)
            pl.setVolume(0f)
            pl.addListener(object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        vw = videoSize.width; vh = videoSize.height
                        onVideoSize(vw, vh)
                    }
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        playing = true
                        retries = 0
                        onStatus?.invoke("LIVE")
                    } else if (playbackState == Player.STATE_ENDED) {
                        playing = false
                        retry()
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    playing = false
                    onStatus?.invoke("Stream error (${error.errorCodeName}) — retrying")
                    retry()
                }
            })
            val ms = RtspMediaSource.Factory()
                .setForceUseRtpTcp(forceTcp)
                .setTimeoutMs(8000)
                .createMediaSource(MediaItem.fromUri(url))
            pl.setMediaSource(ms)
            pl.prepare()
            pl.setPlayWhenReady(true)
        } catch (e: Exception) {
            onStatus?.invoke("Can't open: ${e.message}")
            retry()
        }
    }

    private fun retry() {
        if (stopped) return
        retries++
        val delay = (1500L * retries).coerceAtMost(8000L)
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ vs.whenReady { open(it) } }, delay)
    }

    private fun release() {
        playing = false
        try { player?.release() } catch (_: Exception) { }
        player = null
        try { surface?.release() } catch (_: Exception) { }
        surface = null
    }

    override fun stop() {
        stopped = true
        vs.cancel()
        main.removeCallbacksAndMessages(null)
        release()
    }

    override fun grab(): Bitmap? {
        if (!playing || vw == 0 || vh == 0 || !vs.view.isAvailable) return null
        val cs = captureSize(vw, vh, maxW())
        var b = buf
        if (b == null || b.width != cs[0] || b.height != cs[1]) {
            b = Bitmap.createBitmap(cs[0], cs[1], Bitmap.Config.ARGB_8888)
            buf = b
        }
        return vs.view.getBitmap(b!!)
    }
}
