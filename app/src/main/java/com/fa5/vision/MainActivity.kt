package com.fa5.vision

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var p: Prefs
    private lateinit var logger: PlateLogger
    private lateinit var videoBox: FrameLayout
    private lateinit var videoView: TextureView
    private lateinit var vs: VideoSurface
    private lateinit var mjpegView: ImageView
    private lateinit var overlay: OverlayView
    private lateinit var logPanel: LinearLayout
    private lateinit var logTitle: TextView
    private lateinit var logAdapter: LogAdapter
    private val buttons = HashMap<String, TextView>()

    private val main = Handler(Looper.getMainLooper())
    private val worker = HandlerThread("vision")
    private lateinit var wh: Handler
    @Volatile private var engine: VisionEngine? = null
    private var source: FrameSource? = null
    @Volatile private var busy = false
    private var running = false
    private var videoW = 16
    private var videoH = 9
    private var frames = 0
    private var fpsT0 = 0L
    private var location: Location? = null
    private var tone: ToneGenerator? = null
    private var lastFcwBeep = 0L
    private var lastLdwBeep = 0L
    private var lastLogCount = -1
    private lateinit var camWifi: CamWifi
    private var linkBusy = false
    private var scanning = false
    private var pickerShown = false
    private var joinFails = 0
    private var candidates: List<StreamScanner.Found> = emptyList()
    private var candIdx = 0
    private var srcStartedAt = 0L
    private var lastLive = 0L
    private var lastAutoScan = -60_000L
    private lateinit var wizPanel: LinearLayout
    private lateinit var wizText: TextView
    private var wizList: List<StreamScanner.Found> = emptyList()
    private var wizIdx = 0
    private var wizFront = false
    private var wizRear = false
    /** While the camera-setup wizard runs, the stream being previewed. */
    private var previewUrl: String? = null
    private var previewCmd = ""
    private var lastRearBeep = 0L
    private val d: Float get() = resources.displayMetrics.density

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Prefs(this)
        if (p.sp.getInt("setupVersion", 1) < 2) {
            if (p.rearUrl.isEmpty() && p.rearCmd.isEmpty()) p.camSetupDone = false
            p.sp.edit().putInt("setupVersion", 2).apply()
        }
        camWifi = CamWifi(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        logger = PlateLogger(this)
        buildUi()
        worker.start()
        wh = Handler(worker.looper)
        loadEngine()
        logger.onChange = { main.post { refreshLog() } }
        main.post { refreshLog() }
        try { tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90) } catch (_: Exception) { }
        askPermissions()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            main.postDelayed({ maybeAskAutoStart() }, 1500)
        }
        val unset = when (p.sourceType) {
            "camera" -> false
            "file" -> p.fileUri.isEmpty()
            else -> p.streamUrl.isEmpty()
        }
        if (unset && !autoMode()) main.postDelayed({ showSourceDialog() }, 700)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        when (i?.action) {
            ACTION_LOG -> main.post { if (logPanel.visibility != View.VISIBLE) toggleLog() }
            ACTION_FIND -> {
                p.autoConnect = true
                p.streamUrl = ""
                p.sourceType = "rtsp"
                pickerShown = false
                lastAutoScan = -60_000L
                main.post { if (running) ensureLink() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        running = true
        main.removeCallbacks(releaseLink)
        if (autoMode()) ensureLink() else startSource()
        startGps()
        main.removeCallbacks(loop)
        main.post(loop)
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, 3000)
    }

    override fun onPause() {
        running = false
        main.removeCallbacks(loop)
        main.removeCallbacks(retryLink)
        main.removeCallbacks(watchdog)
        stopSource()
        stopGps()
        // Hand the Wi-Fi back to the hotspot if we're not back within 20 s.
        main.postDelayed(releaseLink, 20_000)
        super.onPause()
    }

    override fun onDestroy() {
        val e = engine
        engine = null
        wh.post { try { e?.close() } catch (_: Exception) { } }
        worker.quitSafely()
        tone?.release()
        main.removeCallbacks(releaseLink)
        camWifi.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (logPanel.visibility == View.VISIBLE) {
            toggleLog()
        } else {
            super.onBackPressed()
        }
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
    }

    // ------------------------------------------------------------------ engine + frame loop

    private fun loadEngine() {
        overlay.status = "Loading models…"
        overlay.invalidate()
        wh.post {
            val old = engine
            engine = null
            try { old?.close() } catch (_: Exception) { }
            val e = try {
                VisionEngine(this, p, logger)
            } catch (t: Throwable) {
                Log.e(TAG, "engine", t)
                main.post { overlay.status = "Model load failed: ${t.message}"; overlay.invalidate() }
                null
            }
            e?.location = location
            engine = e
            if (e != null) main.post {
                if (source == null) overlay.status = "No source — tap SRC"
                overlay.invalidate()
            }
        }
    }

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            tick()
            main.postDelayed(this, 10)
        }
    }

    private fun tick() {
        if (busy) return
        val src = source ?: return
        val eng = engine ?: return
        val bmp = try { src.grab() } catch (_: Throwable) { null } ?: return
        busy = true
        wh.post {
            val res = try { eng.process(bmp) } catch (t: Throwable) { Log.e(TAG, "process", t); null }
            main.post {
                busy = false
                if (res != null) onResult(res)
            }
        }
    }

    private fun onResult(r: FrameResult) {
        overlay.result = r
        overlay.drawBoxes = p.showObjects
        overlay.drawLaneOverlay = p.showLanes
        frames++
        val now = SystemClock.elapsedRealtime()
        if (fpsT0 == 0L) fpsT0 = now
        if (now - fpsT0 >= 1000) {
            overlay.fps = frames * 1000f / (now - fpsT0)
            frames = 0
            fpsT0 = now
        }
        val loc = location
        overlay.mph = if (loc != null && loc.hasSpeed()) loc.speed * 2.23694f else Float.NaN
        if (p.sound) {
            if (r.fcw && r.rear) {
                if (now - lastRearBeep > 3000) { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 200); lastRearBeep = now }
            } else if (r.fcw && now - lastFcwBeep > 1200) {
                tone?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 350); lastFcwBeep = now
            } else if (r.ldw != 0 && now - lastLdwBeep > 2500) {
                tone?.startTone(ToneGenerator.TONE_PROP_BEEP2, 250); lastLdwBeep = now
            }
        }
        overlay.invalidate()
    }

    // ------------------------------------------------------------------ sources

    private fun startSource() {
        stopSource()
        val maxW = { p.captureWidth }
        val src: FrameSource? = when (p.sourceType) {
            "rtsp", "mjpeg" -> {
                val url = previewUrl ?: p.currentUrl()
                when {
                    url.startsWith("http", true) -> MjpegSource(url, mjpegView, ::onVideoSize)
                    url.startsWith("rtsp", true) ->
                        if (p.rtspEngine == "exo") ExoRtspSource(this, vs, url, p.forceTcp, maxW, ::onVideoSize)
                        else RtspLiteSource(vs, url, p.forceTcp, maxW, ::onVideoSize)
                    else -> null
                }
            }
            "camera" ->
                if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                    CameraSource(this, vs, p.cameraId, maxW, ::onVideoSize)
                else null
            "file" -> if (p.fileUri.isNotEmpty()) MediaPlayerSource(this, vs, p.fileUri, true, maxW, ::onVideoSize) else null
            else -> null
        }
        val isMjpeg = src is MjpegSource
        mjpegView.visibility = if (isMjpeg) View.VISIBLE else View.GONE
        videoView.visibility = if (isMjpeg) View.INVISIBLE else View.VISIBLE
        overlay.result = null
        overlay.live = false
        overlay.view = when {
            previewUrl != null -> "SETUP"
            p.rear -> "REAR"
            else -> "FRONT"
        }
        if (src == null) {
            overlay.status = if (p.sourceType == "camera") "Camera permission needed — SRC → camera" else "No source — tap SRC"
            overlay.invalidate()
            return
        }
        src.onStatus = { msg ->
            main.post {
                if (source === src) {
                    overlay.status = "${src.label}  $msg"
                    overlay.live = msg.startsWith("LIVE") || msg.startsWith("Playing")
                    if (overlay.live) lastLive = SystemClock.elapsedRealtime()
                    if (overlay.live && !p.lvTuned && !tuning && previewUrl == null && p.sourceType == "rtsp" && StreamScanner.novatekHost != null)
                        main.postDelayed({ if (running && !p.lvTuned) tuneLiveView() }, 4000)
                    overlay.invalidate()
                }
            }
        }
        source = src
        srcStartedAt = SystemClock.elapsedRealtime()
        wh.post { engine?.reset() }
        val url = previewUrl ?: p.currentUrl()
        val switchCmd = when {
            previewUrl != null -> previewCmd
            p.rearUrl.isNotEmpty() -> ""
            p.rear -> p.rearCmd
            else -> p.frontCmd
        }
        if ((p.sourceType == "rtsp" || p.sourceType == "mjpeg") && (p.novatekWake || switchCmd.isNotEmpty() || p.lvPar >= 0)) {
            Thread {
                val nv = Novatek.parse(switchCmd)
                if (nv != null) {
                    // Novatek: pauses recording if the cam refuses the change, then restarts live view.
                    val st = Novatek.change(nv.first, nv.second, nv.third)
                    if (st != null && st < 0) main.post { toast("Dashcam refused view ${nv.third + 1} (code $st)") }
                    try { Thread.sleep(700) } catch (_: InterruptedException) { }
                } else if (switchCmd.isNotEmpty()) {
                    val r = StreamScanner.httpGet(switchCmd, 2000)
                    StreamDebug.add("Switch command $switchCmd → ${r?.replace(Regex("\\s+"), " ")?.take(200) ?: "no reply"}")
                    try { Thread.sleep(800) } catch (_: InterruptedException) { }
                }
                val host = Uri.parse(url).host
                if (host != null && !tuning && p.lvPar >= 0 && lvApplied != p.lvPar && previewUrl == null && StreamScanner.novatekHost != null) {
                    Novatek.change(host, Novatek.LIVEVIEW_SIZE, p.lvPar); lvApplied = p.lvPar
                }
                if (p.novatekWake) Uri.parse(url).host?.let { StreamScanner.httpGet("http://$it/?custom=1&cmd=2015&par=1", 1200) }
                main.post { if (source === src && running) src.start() }
            }.start()
        } else src.start()
    }

    private fun stopSource() {
        source?.let { try { it.stop() } catch (_: Exception) { } }
        source = null
        busy = false
    }

    private fun onVideoSize(w: Int, h: Int) {
        lastSize = w to h
        sizeLatch?.countDown()
        main.post {
            videoW = w; videoH = h
            layoutVideo()
        }
    }

    private fun layoutVideo() {
        val bw = videoBox.width
        val bh = videoBox.height
        if (bw == 0 || bh == 0) return
        val ar = videoW.toFloat() / videoH
        var w = bw
        var h = (bw / ar).toInt()
        if (h > bh) { h = bh; w = (bh * ar).toInt() }
        for (v in arrayOf<View>(videoView, mjpegView)) {
            val lp = v.layoutParams as FrameLayout.LayoutParams
            if (lp.width != w || lp.height != h) v.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        }
        val l = (bw - w) / 2f
        val t = (bh - h) / 2f
        overlay.content.set(l, t, l + w, t + h)
        overlay.invalidate()
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.BLACK) }
        videoBox = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(videoBox, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))

        videoView = TextureView(this)
        vs = VideoSurface(videoView)
        videoBox.addView(videoView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        mjpegView = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_XY; visibility = View.GONE }
        videoBox.addView(mjpegView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        overlay = OverlayView(this)
        videoBox.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        logPanel = buildLogPanel()
        logPanel.visibility = View.GONE
        videoBox.addView(logPanel, FrameLayout.LayoutParams((360 * d).toInt(), MATCH_PARENT, Gravity.END))
        wizPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(225, 8, 8, 10))
            val pd = (12 * d).toInt()
            setPadding(pd, pd, pd, pd)
            visibility = View.GONE
            isClickable = true
        }
        wizText = TextView(this).apply {
            textSize = 17f; setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        }
        wizPanel.addView(wizText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        wizPanel.addView(bigBtn("THIS IS FRONT", true) { wizPick("front") })
        wizPanel.addView(bigBtn("THIS IS REAR", true) { wizPick("rear") })
        wizPanel.addView(bigBtn("SKIP (CABIN)", false) { wizPick("skip") })
        wizPanel.addView(bigBtn("USE CAM'S BUTTON", false) { wizPick("button") })
        videoBox.addView(wizPanel, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        videoBox.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutVideo() }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(10, 10, 12))
            val pd = (6 * d).toInt()
            setPadding(pd, pd, pd, pd)
        }
        root.addView(bar, LinearLayout.LayoutParams((92 * d).toInt(), MATCH_PARENT))
        addBtn(bar, "src", "SRC") { showSourceDialog() }
        addBtn(bar, "view", "VIEW\nFRONT") { toggleView() }
        addBtn(bar, "obj", "OBJ") { p.showObjects = !p.showObjects; refreshButtons() }
        addBtn(bar, "lane", "LANE") { p.showLanes = !p.showLanes; refreshButtons() }
        addBtn(bar, "plate", "PLATE") { p.platesOn = !p.platesOn; refreshButtons() }
        addBtn(bar, "log", "LOG") { toggleLog() }
        addBtn(bar, "set", "SET") { showSettings() }
        addBtn(bar, "cp", "CAR\nPLAY") { openSwitchApp() }
        buttons["cp"]?.setOnLongClickListener { pickSwitchApp(); true }
        setContentView(root)
        refreshButtons()
    }

    private fun addBtn(bar: LinearLayout, key: String, label: String, onClick: () -> Unit) {
        val b = TextView(this).apply {
            text = label
            textSize = 16f
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setOnClickListener { onClick() }
        }
        val lp = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        val m = (4 * d).toInt()
        lp.setMargins(0, m, 0, m)
        bar.addView(b, lp)
        buttons[key] = b
    }

    private fun bg(on: Boolean?): GradientDrawable = GradientDrawable().apply {
        cornerRadius = 10 * d
        when (on) {
            true -> { setColor(Color.rgb(200, 16, 46)); setStroke((2 * d).toInt(), Color.rgb(255, 60, 80)) }
            false -> { setColor(Color.rgb(30, 30, 34)); setStroke((2 * d).toInt(), Color.rgb(55, 55, 60)) }
            null -> { setColor(Color.rgb(38, 38, 44)); setStroke((2 * d).toInt(), Color.rgb(70, 70, 78)) }
        }
    }

    private fun refreshButtons() {
        buttons["src"]?.background = bg(null)
        buttons["set"]?.background = bg(null)
        buttons["cp"]?.background = bg(null)
        buttons["view"]?.background = bg(null)
        buttons["view"]?.text = if (p.rear) "VIEW\nREAR" else "VIEW\nFRONT"
        buttons["log"]?.background = bg(if (logPanel.visibility == View.VISIBLE) true else null)
        buttons["obj"]?.background = bg(p.showObjects)
        buttons["lane"]?.background = bg(p.showLanes)
        buttons["plate"]?.background = bg(p.platesOn)
        val n = logger.count()
        buttons["log"]?.text = if (n > 0) "LOG\n$n" else "LOG"
    }

    private fun bigBtn(label: String, accent: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 17f
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        val ph = (18 * d).toInt(); val pv = (14 * d).toInt()
        setPadding(ph, pv, ph, pv)
        background = bg(if (accent) true else null)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { setMargins((10 * d).toInt(), 0, 0, 0) }
    }

    private fun smallBtn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        val ph = (12 * d).toInt(); val pv = (8 * d).toInt()
        setPadding(ph, pv, ph, pv)
        background = bg(null)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { setMargins((6 * d).toInt(), 0, 0, 0) }
    }

    // ------------------------------------------------------------------ plate log panel

    private fun buildLogPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(238, 12, 12, 14))
            val pd = (10 * d).toInt()
            setPadding(pd, pd, pd, pd)
            isClickable = true
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        logTitle = TextView(this).apply {
            text = "PLATES"; textSize = 19f; setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        }
        header.addView(logTitle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(smallBtn("EXPORT") { exportLog() })
        header.addView(smallBtn("CLEAR") { confirmClear() })
        header.addView(smallBtn("✕") { toggleLog() })
        panel.addView(header)
        val list = ListView(this).apply {
            divider = ColorDrawable(Color.rgb(40, 40, 44))
            dividerHeight = 1
        }
        logAdapter = LogAdapter(this)
        list.adapter = logAdapter
        list.setOnItemClickListener { _, _, pos, _ -> showEntry(logAdapter.getItem(pos) as PlateEntry) }
        panel.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = (8 * d).toInt() })
        return panel
    }

    private fun toggleLog() {
        logPanel.visibility = if (logPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        if (logPanel.visibility == View.VISIBLE) refreshLog()
        refreshButtons()
    }

    private fun refreshLog() {
        val list = logger.snapshot()
        if (logger.loaded && lastLogCount >= 0 && list.size > lastLogCount && list.isNotEmpty()) {
            overlay.toast = "LOGGED  ${list[0].plate}"
            overlay.toastUntil = SystemClock.uptimeMillis() + 3000
            overlay.invalidate()
        }
        lastLogCount = if (logger.loaded) list.size else -1
        logTitle.text = "PLATES (${list.size})"
        if (logPanel.visibility == View.VISIBLE) logAdapter.set(list)
        refreshButtons()
    }

    private fun showEntry(e: PlateEntry) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val pd = (14 * d).toInt(); setPadding(pd, pd, pd, pd) }
        if (e.snap.isNotEmpty()) {
            val bmp = try { BitmapFactory.decodeFile(e.snap) } catch (_: Exception) { null }
            if (bmp != null) col.addView(ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val info = StringBuilder()
        info.append(java.text.SimpleDateFormat("EEE MMM d yyyy  h:mm:ss a", Locale.US).format(java.util.Date(e.time))).append('\n')
        info.append("${e.vehicle}  ·  ${(e.conf * 100).toInt()}% confidence  ·  ${e.reads} reads\n")
        if (!e.lat.isNaN()) info.append(String.format(Locale.US, "%.5f, %.5f", e.lat, e.lon))
        if (!e.mph.isNaN()) info.append("  ·  ${e.mph.toInt()} mph")
        col.addView(TextView(this).apply { text = info; setTextColor(Color.WHITE); textSize = 15f; setPadding(0, (10 * d).toInt(), 0, 0) })
        val b = AlertDialog.Builder(this, DLG).setTitle(e.plate).setView(ScrollView(this).apply { addView(col) })
            .setNegativeButton("Close", null)
        if (!e.lat.isNaN()) b.setPositiveButton("Map") { _, _ ->
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${e.lat},${e.lon}?q=${e.lat},${e.lon}(${e.plate})")))
            } catch (_: Exception) { toast("No maps app") }
        }
        b.show()
    }

    private fun exportLog() {
        Thread {
            val msg = try { "Saved to " + logger.export() } catch (e: Exception) { "Export failed: ${e.message}" }
            main.post { toast(msg) }
        }.start()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this, DLG).setTitle("Clear plate log?")
            .setMessage("Deletes plates.csv and every snapshot. Export first if you want a copy.")
            .setPositiveButton("Delete all") { _, _ -> logger.clear() }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ source pickers

    private fun showSourceDialog() {
        val items = arrayOf(
            "Find dashcam automatically (recommended)",
            "Camera setup — pick FRONT and REAR",
            "Stream debug (send Claude a photo of this)",
            "Sharpest live view (re-test dashcam quality)",
            "Enter stream URL (rtsp:// or http://)",
            "USB / head-unit camera",
            "Video file (SD card / USB drive)",
            "Open Wi-Fi settings",
        )
        AlertDialog.Builder(this, DLG).setTitle("Video source  ·  now: ${describeSource()}")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> handleIntent(Intent(ACTION_FIND))
                    1 -> cameraSetup()
                    2 -> showDebug()
                    3 -> { p.lvTuned = false; tuneLiveView() }
                    4 -> enterUrl()
                    5 -> pickCamera()
                    6 -> pickFile()
                    7 -> openWifi()
                }
            }.show()
    }

    private fun describeSource(): String = when (p.sourceType) {
        "camera" -> "camera ${p.cameraId.ifEmpty { "auto" }}"
        "file" -> if (p.fileUri.isEmpty()) "none" else "video file"
        else -> p.streamUrl.ifEmpty { "none" }
    }

    private fun openWifi() {
        try { startActivity(Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)) } catch (_: Exception) { toast("Can't open Wi-Fi settings") }
    }

    private fun runScan() {
        val tv = TextView(this).apply {
            text = "Starting…"; setTextColor(Color.WHITE); textSize = 15f
            val pd = (20 * d).toInt(); setPadding(pd, pd, pd, pd)
        }
        val dlg = AlertDialog.Builder(this, DLG).setTitle("Scanning dashcam Wi-Fi").setView(tv)
            .setNegativeButton("Cancel", null).show()
        stopSource() // the cam usually allows one viewer — free it while probing
        Thread {
            val found = try { StreamScanner.scan(this, p.novatekWake) { m -> main.post { tv.text = m } } } catch (_: Exception) { emptyList() }
            main.post {
                if (!dlg.isShowing) { startSource(); return@post }
                dlg.dismiss()
                if (found.isEmpty()) {
                    AlertDialog.Builder(this, DLG).setTitle("No stream found").setMessage(NO_STREAM_HELP)
                        .setPositiveButton("Enter URL") { _, _ -> enterUrl() }
                        .setNeutralButton("Wi-Fi settings") { _, _ -> openWifi() }
                        .setNegativeButton("Close") { _, _ -> startSource() }.show()
                } else {
                    val labels = found.map { "${it.url}    ${it.note}" }.toTypedArray()
                    AlertDialog.Builder(this, DLG).setTitle("Pick a stream")
                        .setItems(labels) { _, i -> useUrl(found[i].url) }
                        .setNegativeButton("Cancel") { _, _ -> startSource() }.show()
                }
            }
        }.start()
    }

    private fun enterUrl() {
        val et = EditText(this).apply {
            setText(p.streamUrl.ifEmpty { "rtsp://192.168.1.254/" })
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(Color.WHITE)
            setSelection(text.length)
        }
        val box = FrameLayout(this).apply { val pd = (20 * d).toInt(); setPadding(pd, (8 * d).toInt(), pd, 0); addView(et) }
        AlertDialog.Builder(this, DLG).setTitle("Stream URL")
            .setMessage("rtsp://…  for RTSP video,  http://…  for an MJPEG preview stream")
            .setView(box)
            .setPositiveButton("Connect") { _, _ -> useUrl(et.text.toString()) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun useUrl(raw: String) {
        val url = raw.trim()
        if (url.isEmpty()) return
        if (p.rear) p.rearUrl = url else p.streamUrl = url
        p.sourceType = if (url.startsWith("http", true)) "mjpeg" else "rtsp"
        startSource()
    }

    private fun pickCamera() {
        val cm = getSystemService(CAMERA_SERVICE) as CameraManager
        val ids = try { cm.cameraIdList } catch (_: Exception) { emptyArray<String>() }
        if (ids.isEmpty()) { toast("This head unit exposes no cameras to apps"); return }
        val labels = ids.map { id ->
            val face = try {
                when (cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_BACK -> "back"
                    CameraCharacteristics.LENS_FACING_FRONT -> "front"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "USB / external"
                    else -> "unknown"
                }
            } catch (_: Exception) { "unknown" }
            "Camera $id  ($face)"
        }.toTypedArray()
        AlertDialog.Builder(this, DLG).setTitle("Pick camera").setItems(labels) { _, i ->
            p.cameraId = ids[i]
            p.sourceType = "camera"
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAM)
            } else startSource()
        }.show()
    }

    @Suppress("DEPRECATION")
    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*")
        try { startActivityForResult(i, REQ_FILE) } catch (_: Exception) { toast("No file picker available") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FILE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
            p.fileUri = uri.toString()
            p.sourceType = "file"
            // onResume() runs right after this and starts the new source
        }
    }

    // ------------------------------------------------------------------ settings

    private fun showSettings() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val pd = (18 * d).toInt(); setPadding(pd, (6 * d).toInt(), pd, pd) }
        val threads0 = p.threads
        val nnapi0 = p.nnapi

        header(col, "DETECTION")
        slider(col, "Object confidence", 0.2f, 0.7f, p.detConf, { "${(it * 100).toInt()}%" }) { p.detConf = it }
        choice(col, "Detector size (bigger = sharper, slower)", intArrayOf(384, 448, 512), p.detWidth) { p.detWidth = it }
        choice(col, "CPU threads", intArrayOf(2, 4, 6), p.threads) { p.threads = it }
        toggle(col, "NNAPI acceleration (try it; some units are slower)", p.nnapi) { p.nnapi = it }
        choice(col, "Capture width (px pulled from the stream)", intArrayOf(960, 1280, 1920), p.captureWidth) { p.captureWidth = it }

        header(col, "PLATES")
        slider(col, "Min read confidence", 0.5f, 0.95f, p.plateMinConf, { "${(it * 100).toInt()}%" }) { p.plateMinConf = it }
        choice(col, "Read plates every N frames", intArrayOf(1, 2, 3, 4), p.plateEveryN) { p.plateEveryN = it }
        note(col, "Log + snapshots: ${logger.dir.absolutePath}")

        header(col, "LANE CALIBRATION")
        toggle(col, "Show calibration guide on video", p.showCalib) { p.showCalib = it }
        note(col, "Park on a straight road. Drag until the yellow trapezoid's sides sit on the lane lines.")
        val sCx = slider(col, "Center", 0.3f, 0.7f, p.laneCx, { "%.2f".format(it) }) { p.laneCx = it }
        val sTop = slider(col, "Top (just below horizon)", 0.40f, 0.80f, p.laneTop, { "%.2f".format(it) }) { p.laneTop = it }
        val sBot = slider(col, "Bottom (just above hood)", 0.60f, 1.00f, p.laneBottom, { "%.2f".format(it) }) { p.laneBottom = it }
        val sTw = slider(col, "Top half-width", 0.01f, 0.25f, p.laneTopHW, { "%.3f".format(it) }) { p.laneTopHW = it }
        val sBw = slider(col, "Bottom half-width", 0.15f, 0.60f, p.laneBotHW, { "%.3f".format(it) }) { p.laneBotHW = it }
        col.addView(Button(this).apply {
            text = "Reset calibration"
            setOnClickListener {
                p.resetLaneCalib()
                sCx(p.laneCx); sTop(p.laneTop); sBot(p.laneBottom); sTw(p.laneTopHW); sBw(p.laneBotHW)
            }
        })

        header(col, "ALERTS")
        toggle(col, "Forward collision warning", p.fcw) { p.fcw = it }
        toggle(col, "Lane departure warning", p.ldw) { p.ldw = it }
        slider(col, "Lane warning above", 0f, 60f, p.ldwMinMph.toFloat(), { "${it.toInt()} mph" }) { p.ldwMinMph = it.toInt() }
        toggle(col, "Alert sounds", p.sound) { p.sound = it }

        var dlgRef: AlertDialog? = null
        header(col, "DASHCAM WI-FI")
        toggle(col, "Find + join the dashcam automatically", p.autoConnect) { p.autoConnect = it }
        note(col, "Dashcam network: " + p.camSsid.ifEmpty { "not found yet" } +
            (if (camWifi.network != null) "  (connected)" else ""))
        note(col, if (camWifi.dualWifi) "This unit can stay on your hotspot while it's connected to the cam."
            else "This unit has one Wi-Fi link: the hotspot pauses while FA5 Vision is open and comes back on its own about 20 s after you leave the app.")
        button(col, "Pick a different dashcam network") {
            dlgRef?.dismiss()
            p.camSsid = ""; p.streamUrl = ""; p.sourceType = "rtsp"
            camWifi.release(); pickerShown = false; lastAutoScan = -60_000L
            stopSource(); ensureLink()
        }
        button(col, "Dashcam Wi-Fi password") { askCamPassword(p.camSsid) }
        button(col, "Find the video stream again") {
            dlgRef?.dismiss()
            p.streamUrl = ""; lastAutoScan = -60_000L
            if (camWifi.network != null) autoScan() else ensureLink()
        }
        toggle(col, "Force RTSP over TCP (try this if video freezes)", p.forceTcp) { p.forceTcp = it }
        toggle(col, "Use backup RTSP player (ExoPlayer)", p.rtspEngine == "exo") { p.rtspEngine = if (it) "exo" else "lite" }

        header(col, "CAMERAS")
        note(col, "Front: " + p.streamUrl.ifEmpty { "not set" } + "\nRear: " + p.rearUrl.ifEmpty { "not set (single stream)" })
        button(col, "Camera setup — pick FRONT and REAR") { dlgRef?.dismiss(); cameraSetup() }
        button(col, "Camera switch commands (advanced)") { editSwitchCommands() }
        toggle(col, "Send Novatek live-view wake command", p.novatekWake) { p.novatekWake = it }

        header(col, "STARTUP")
        toggle(col, "Open FA5 Vision when the head unit starts", p.autoStart) {
            p.autoStart = it
            if (it && Build.VERSION.SDK_INT >= 29 && !android.provider.Settings.canDrawOverlays(this)) openOverlaySettings()
        }
        note(col, "Tip: most of these units sleep instead of rebooting. Leave FA5 Vision open when you shut the car off and it's there next drive.")

        val dlg = AlertDialog.Builder(this, DLG).setTitle("Settings")
            .setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton("Done", null).create()
        dlgRef = dlg
        dlg.setOnDismissListener {
            if (p.threads != threads0 || p.nnapi != nnapi0) loadEngine()
            hideSystemUi()
        }
        dlg.show()
        dlg.window?.let { w ->
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setGravity(Gravity.END)
            w.setLayout((resources.displayMetrics.widthPixels * 0.46f).toInt(), MATCH_PARENT)
        }
    }

    private fun header(col: LinearLayout, s: String) {
        col.addView(TextView(this).apply {
            text = s; textSize = 13f; setTextColor(Color.rgb(255, 70, 85))
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            setPadding(0, (16 * d).toInt(), 0, (4 * d).toInt())
        })
    }

    private fun button(col: LinearLayout, label: String, onClick: () -> Unit) {
        col.addView(Button(this).apply { text = label; isAllCaps = false; setOnClickListener { onClick() } })
    }

    private fun note(col: LinearLayout, s: String) {
        col.addView(TextView(this).apply { text = s; textSize = 12f; setTextColor(Color.rgb(160, 160, 168)) })
    }

    /** Returns a setter that moves the slider (used by "reset"). */
    private fun slider(col: LinearLayout, label: String, min: Float, max: Float, value: Float,
                       fmt: (Float) -> String, onChange: (Float) -> Unit): (Float) -> Unit {
        val tv = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f; text = "$label: ${fmt(value)}" }
        val sb = SeekBar(this).apply {
            this.max = 1000
            progress = (((value - min) / (max - min)) * 1000).toInt().coerceIn(0, 1000)
        }
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, prog: Int, fromUser: Boolean) {
                val v = min + (max - min) * prog / 1000f
                tv.text = "$label: ${fmt(v)}"
                if (fromUser) onChange(v)
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        col.addView(tv)
        col.addView(sb)
        return { v -> sb.progress = (((v - min) / (max - min)) * 1000).toInt().coerceIn(0, 1000); tv.text = "$label: ${fmt(v)}" }
    }

    private fun toggle(col: LinearLayout, label: String, value: Boolean, onChange: (Boolean) -> Unit) {
        col.addView(Switch(this).apply {
            text = label; isChecked = value; setTextColor(Color.WHITE); textSize = 14f
            setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
            setOnCheckedChangeListener { _, c -> onChange(c) }
        })
    }

    private fun choice(col: LinearLayout, label: String, options: IntArray, value: Int, onChange: (Int) -> Unit) {
        col.addView(TextView(this).apply { text = label; setTextColor(Color.WHITE); textSize = 14f; setPadding(0, (6 * d).toInt(), 0, 0) })
        val rg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        for (o in options) {
            val rb = RadioButton(this).apply { text = o.toString(); setTextColor(Color.WHITE); id = View.generateViewId() }
            rg.addView(rb)
            if (o == value) rb.isChecked = true
            rb.setOnCheckedChangeListener { _, c -> if (c) onChange(o) }
        }
        col.addView(rg)
    }

    // ------------------------------------------------------------------ front / rear

    private fun toggleView() {
        if (previewUrl != null) return
        p.activeCam = if (p.rear) "front" else "rear"
        refreshButtons()
        val net = p.sourceType == "rtsp" || p.sourceType == "mjpeg"
        if (net && p.camButton) {
            engine?.let { e -> wh.post { e.reset() } }
            toast(if (p.rear) "REAR mode — set the dashcam's button to the rear camera" else "FRONT mode — set the dashcam's button to the front camera")
            return
        }
        if (net && p.rear && p.rearUrl.isEmpty() && p.rearCmd.isEmpty()) {
            toast("REAR mode on. The F17 only gave one stream, so if the picture didn't change, " +
                "switch the view on the F17 itself — or send Claude the Stream debug screen to wire this button to it.")
        }
        if (net || p.sourceType == "camera" || p.sourceType == "file") startSource()
    }

    private fun cameraSetup() {
        p.camSetupDone = false
        p.rearUrl = ""
        p.streamUrl = ""
        p.activeCam = "front"
        p.sourceType = "rtsp"
        p.autoConnect = true
        lastAutoScan = -60_000L
        pickerShown = false
        refreshButtons()
        stopSource()
        if (camWifi.network != null) autoScan() else ensureLink()
    }

    private fun startCamWizard(list: List<StreamScanner.Found>) {
        wizList = list.take(6)
        wizIdx = 0
        p.frontCmd = ""
        p.rearCmd = ""
        wizFront = false
        wizRear = false
        wizPanel.visibility = View.VISIBLE
        wizStep()
    }

    private fun wizStep() {
        if (wizIdx >= wizList.size) { finishWizard(); return }
        val f = wizList[wizIdx]
        previewUrl = f.url
        previewCmd = f.cmd
        wizText.text = if (f.cmd.isNotEmpty())
            "F17 view ${wizIdx + 1} of ${wizList.size}: which camera is this?\n(give it a few seconds to switch)"
        else "Camera ${wizIdx + 1} of ${wizList.size}: which view is this?\n${f.url}"
        startSource()
    }

    private fun wizPick(role: String) {
        val f = wizList.getOrNull(wizIdx) ?: return
        if (role == "button") {
            // Leave the cameras to the dashcam's own view button; the app just follows along.
            p.camButton = true
            p.streamUrl = f.url; p.frontCmd = ""; p.rearCmd = ""; p.rearUrl = ""
            previewUrl = null; previewCmd = ""
            wizPanel.visibility = View.GONE
            p.sourceType = if (p.streamUrl.startsWith("http", true)) "mjpeg" else "rtsp"
            p.camSetupDone = true; p.activeCam = "front"
            candidates = emptyList(); refreshButtons()
            toast("Set. Press the dashcam's view button to pick what shows, then tap VIEW here when it's on the rear camera.")
            startSource()
            return
        }
        p.camButton = false
        when (role) {
            "front" -> { p.streamUrl = f.url; p.frontCmd = f.cmd; wizFront = true }
            "rear" -> {
                if (f.cmd.isNotEmpty()) { p.rearCmd = f.cmd; p.rearUrl = "" } else p.rearUrl = f.url
                wizRear = true
            }
        }
        wizIdx++
        if (wizFront && wizRear) finishWizard() else wizStep()
    }

    private fun finishWizard() {
        previewUrl = null
        previewCmd = ""
        if (!wizFront && wizList.firstOrNull()?.cmd?.isNotEmpty() == true) p.frontCmd = wizList[0].cmd
        wizPanel.visibility = View.GONE
        if (!wizFront) p.streamUrl = wizList.firstOrNull { it.url != p.rearUrl }?.url ?: wizList.firstOrNull()?.url ?: ""
        p.sourceType = if (p.streamUrl.startsWith("http", true)) "mjpeg" else "rtsp"
        p.camSetupDone = true
        p.activeCam = "front"
        candidates = emptyList()
        refreshButtons()
        toast(when {
            p.rearCmd.isNotEmpty() -> "Front and rear set. Tap VIEW to switch."
            p.rearUrl.isNotEmpty() -> "Front: ${p.streamUrl}\nRear: ${p.rearUrl}"
            else -> "Front set. No rear picked — run SRC → Camera setup again to add it."
        })
        startSource()
    }

    private fun showDebug() {
        val tv = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Color.rgb(190, 255, 200))
            text = StreamDebug.dump().ifEmpty { "Nothing logged yet. Run SRC → Find dashcam, then come back." }
            setTextIsSelectable(true)
            val pd = (10 * d).toInt(); setPadding(pd, pd, pd, pd)
        }
        val sv = ScrollView(this).apply { addView(tv); setBackgroundColor(Color.rgb(8, 10, 8)) }
        val head = "FA5 Vision ${try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "?" }}" +
            "  ·  view ${p.activeCam}  ·  front ${p.streamUrl.ifEmpty { "-" }}  ·  rear ${p.rearUrl.ifEmpty { "-" }}  ·  player ${p.rtspEngine}"
        val dlg = AlertDialog.Builder(this, DLG).setTitle("Stream debug").setMessage(head).setView(sv)
            .setPositiveButton("Close", null)
            .setNeutralButton("Refresh", null)
            .setNegativeButton("Rescan cam") { _, _ -> lastAutoScan = -60_000L; StreamDebug.clear(); if (camWifi.network != null) autoScan() else ensureLink() }
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                tv.text = StreamDebug.dump()
                sv.post { sv.fullScroll(View.FOCUS_DOWN) }
            }
            sv.post { sv.fullScroll(View.FOCUS_DOWN) }
        }
        dlg.show()
        dlg.window?.setLayout((resources.displayMetrics.widthPixels * 0.92f).toInt(), (resources.displayMetrics.heightPixels * 0.92f).toInt())
    }

    private fun editSwitchCommands() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val pd = (18 * d).toInt(); setPadding(pd, (6 * d).toInt(), pd, 0) }
        note(col, "Only for cams that send one stream and switch it on command. Full URLs, e.g. http://192.168.1.254/?custom=1&cmd=…&par=…")
        val ef = EditText(this).apply { hint = "FRONT command URL"; setText(p.frontCmd); setTextColor(Color.WHITE); textSize = 13f }
        val er = EditText(this).apply { hint = "REAR command URL"; setText(p.rearCmd); setTextColor(Color.WHITE); textSize = 13f }
        col.addView(ef); col.addView(er)
        AlertDialog.Builder(this, DLG).setTitle("Camera switch commands").setView(col)
            .setPositiveButton("Save") { _, _ -> p.frontCmd = ef.text.toString().trim(); p.rearCmd = er.text.toString().trim() }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ live view quality

    @Volatile private var sizeLatch: java.util.concurrent.CountDownLatch? = null
    @Volatile private var lastSize = 0 to 0
    @Volatile private var tuning = false
    private var lvApplied = -1

    /**
     * Novatek cams send a small live view (often 640×360) by default. Try each live view size the
     * cam offers, measure what actually arrives, keep the biggest. Runs once by itself.
     */
    private fun tuneLiveView() {
        val host = Uri.parse(p.currentUrl()).host
        if (tuning || host == null || p.sourceType != "rtsp") return
        tuning = true
        setStatus("Testing dashcam live view sizes for the sharpest picture…")
        Thread {
            val orig = Novatek.current(host, Novatek.LIVEVIEW_SIZE)
            val start = videoW to videoH
            val got = ArrayList<Triple<Int, Int, Int>>()
            var refused = 0
            for (par in 0..5) {
                if (!running) break
                val st = Novatek.change(host, Novatek.LIVEVIEW_SIZE, par)
                if (st != null && st < 0) { if (++refused >= 3 && got.isEmpty()) break; continue }
                val latch = java.util.concurrent.CountDownLatch(1)
                lastSize = 0 to 0; sizeLatch = latch
                main.post { lvApplied = par; startSource() }
                latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
                sizeLatch = null
                val (w, h) = lastSize
                StreamDebug.add("Live view size par=$par → ${w}×$h")
                if (w > 0) got.add(Triple(par, w, h))
            }
            val best = got.maxByOrNull { it.second * it.third }
            val keep = best?.first ?: orig
            if (keep != null) { Novatek.change(host, Novatek.LIVEVIEW_SIZE, keep); lvApplied = keep }
            p.lvPar = best?.first ?: -1
            p.lvTuned = true
            main.post {
                tuning = false
                startSource()
                toast(when {
                    best == null -> "This dashcam only sends ${start.first}×${start.second} live — no bigger size offered"
                    best.second * best.third > start.first * start.second -> "Live view upgraded: ${start.first}×${start.second} → ${best.second}×${best.third}"
                    else -> "Already the sharpest live view: ${best.second}×${best.third}"
                })
            }
        }.start()
    }

    // ------------------------------------------------------------------ jump to CarPlay

    /** One tap back to the head unit's CarPlay app. Long-press the button to change which app. */
    private fun openSwitchApp() {
        val pkg = p.switchPkg
        val launch = if (pkg.isEmpty()) null else packageManager.getLaunchIntentForPackage(pkg)
        if (launch == null) { pickSwitchApp(); return }
        try { startActivity(launch) } catch (_: Exception) { pickSwitchApp() }
    }

    private fun pickSwitchApp() {
        val pm = packageManager
        val acts = try {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        } catch (_: Exception) { emptyList() }
        val hints = listOf("carplay", "car play", "zlink", "carlink", "link", "tlink", "autokit", "android auto", "phone")
        val apps = acts.map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { it.second != packageName }
            .distinctBy { it.second }
            .sortedWith(compareByDescending<Pair<String, String>> { a ->
                val s = (a.first + " " + a.second).lowercase()
                hints.indexOfFirst { s.contains(it) }.let { if (it < 0) 0 else hints.size - it }
            }.thenBy { it.first.lowercase() })
        if (apps.isEmpty()) { toast("No apps found"); return }
        AlertDialog.Builder(this, DLG).setTitle("Which app is CarPlay on this unit?")
            .setItems(apps.map { it.first }.toTypedArray()) { _, i ->
                p.switchPkg = apps[i].second
                openSwitchApp()
            }.setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ auto-find dashcam

    /** Network sources (RTSP/MJPEG) get the automatic Wi-Fi + stream finding. */
    private fun autoMode() = p.autoConnect && p.sourceType != "camera" && p.sourceType != "file"

    private fun setStatus(s: String) {
        overlay.status = s
        overlay.invalidate()
    }

    private val retryLink = Runnable { if (running) ensureLink() }
    private val releaseLink = Runnable { camWifi.release(); overlay.net = null }
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            checkWatchdog()
            main.postDelayed(this, 3000)
        }
    }

    /** Make sure we're on the dashcam's Wi-Fi, then make sure a stream is playing. */
    private fun ensureLink() {
        main.removeCallbacks(retryLink)
        if (!running) return
        if (!autoMode()) { startSource(); return }
        if (camWifi.network != null && !camWifi.isAlive()) { camWifi.release(); overlay.net = null; stopSource() }
        if (camWifi.network != null) { onLinkUp(); return }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            setStatus("Allow Location so FA5 Vision can find the dashcam Wi-Fi"); return
        }
        val cur = camWifi.currentSsid()
        if (cur != null && (cur == p.camSsid || (p.camSsid.isEmpty() && CamWifi.isLikelyCam(cur)))) {
            p.camSsid = cur
            camWifi.bindToCurrentWifi(cur)
            onLinkUp()
            return
        }
        if (!camWifi.canRequest) {
            setStatus("Join the dashcam Wi-Fi in Settings (Android 9 or older can't auto-join)")
            startSource(); return
        }
        if (!camWifi.wifiOn) { setStatus("Turn the head unit's Wi-Fi on"); main.postDelayed(retryLink, 5000); return }
        if (!camWifi.locationOn) { setStatus("Turn Location on so FA5 Vision can see Wi-Fi networks"); main.postDelayed(retryLink, 5000); return }
        if (linkBusy) return
        linkBusy = true
        setStatus(if (p.camSsid.isEmpty()) "Looking for the dashcam Wi-Fi…" else "Looking for ${p.camSsid}…")
        camWifi.scan { aps ->
            linkBusy = false
            if (!running || camWifi.network != null) return@scan
            val target: String? = if (p.camSsid.isNotEmpty()) {
                aps.firstOrNull { it.ssid == p.camSsid }?.ssid
            } else {
                val cams = aps.filter { it.likelyCam }
                if (cams.size == 1) cams[0].ssid else null
            }
            when {
                target != null -> join(target)
                p.camSsid.isEmpty() && aps.isNotEmpty() && !pickerShown -> showNetworkPicker(aps)
                else -> {
                    setStatus((if (p.camSsid.isEmpty()) "No dashcam Wi-Fi in range" else "${p.camSsid} not in range") +
                        " — is the F17's Wi-Fi on?")
                    main.postDelayed(retryLink, 12_000)
                }
            }
        }
    }

    private fun join(ssid: String) {
        linkBusy = true
        setStatus("Joining $ssid…")
        camWifi.connect(ssid, p.camPass,
            onUp = { main.post { linkBusy = false; joinFails = 0; p.camSsid = ssid; onLinkUp() } },
            onFail = {
                main.post {
                    linkBusy = false
                    joinFails++
                    if (joinFails == 2 && running) askCamPassword(ssid)
                    else {
                        setStatus("Couldn't join $ssid — retrying")
                        main.postDelayed(retryLink, 10_000)
                    }
                }
            },
            onLost = {
                main.post {
                    stopSource()
                    overlay.net = null
                    setStatus("Dashcam Wi-Fi dropped — reconnecting")
                    main.postDelayed(retryLink, 3000)
                }
            })
    }

    private fun onLinkUp() {
        overlay.net = (camWifi.boundSsid ?: p.camSsid) + if (camWifi.dualWifi) " + hotspot" else ""
        if (source != null && overlay.live) return
        // First connect (or after "Camera setup"): scan once to find front/rear streams.
        if (p.streamUrl.isEmpty() || !p.camSetupDone) autoScan() else if (source == null) startSource()
    }

    /** Probe the cam for its stream and use the best one. */
    private fun autoScan() {
        if (scanning || !running) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastAutoScan < 20_000) return
        lastAutoScan = now
        scanning = true
        stopSource()
        setStatus("Finding the video stream…")
        Thread {
            val found = try {
                StreamScanner.scan(this, p.novatekWake) { m -> main.post { if (scanning) setStatus(m) } }
            } catch (_: Exception) { emptyList() }
            main.post {
                scanning = false
                if (!running) return@post
                candidates = found.sortedBy {
                    when {
                        it.kind == "rtsp" && it.note == "video stream" -> 0
                        it.kind == "mjpeg" -> 1
                        else -> 2
                    }
                }
                candIdx = 0
                val videos = found.filter { it.note == "video stream" }.ifEmpty { found.filter { it.kind == "mjpeg" } }
                when {
                    candidates.isEmpty() -> setStatus("On the dashcam Wi-Fi, but no video stream answered — SRC → Stream debug")
                    !p.camSetupDone && videos.size >= 2 -> startCamWizard(videos)
                    !p.camSetupDone && videos.size == 1 && StreamScanner.novatekHost != null &&
                        (StreamScanner.novatekCmds.isEmpty() || 3028 in StreamScanner.novatekCmds) -> {
                        // One stream that the cam switches between cameras: walk through its views.
                        val host = StreamScanner.novatekHost
                        val base = videos[0].url
                        startCamWizard((0..5).map {
                            StreamScanner.Found(base, "rtsp", "view ${it + 1}", "http://$host/?custom=1&cmd=3028&par=$it")
                        })
                    }
                    else -> {
                        if (videos.size <= 1) p.camSetupDone = true
                        useCandidate(candidates[0])
                    }
                }
            }
        }.start()
    }

    private fun useCandidate(f: StreamScanner.Found) {
        p.activeCam = "front"
        refreshButtons()
        p.streamUrl = f.url
        p.sourceType = if (f.kind == "mjpeg") "mjpeg" else "rtsp"
        startSource()
    }

    /** If a stream won't go live, try the next candidate, then rescan. */
    private fun checkWatchdog() {
        if (!autoMode() || scanning || linkBusy || previewUrl != null || camWifi.network == null) return
        if (!camWifi.isAlive()) { ensureLink(); return }
        val now = SystemClock.elapsedRealtime()
        if (overlay.live) { lastLive = now; return }
        if (source == null) { if (p.streamUrl.isEmpty()) autoScan() else startSource(); return }
        if (now - maxOf(srcStartedAt, lastLive) < 15_000) return
        if (p.camSetupDone && p.streamUrl.isNotEmpty()) return // known stream: the player keeps retrying on its own
        if (candIdx + 1 < candidates.size) {
            candIdx++
            useCandidate(candidates[candIdx])
        } else {
            autoScan()
        }
    }

    private fun showNetworkPicker(aps: List<CamWifi.Ap>) {
        pickerShown = true
        fun bars(l: Int) = when { l >= -55 -> "▂▄▆█"; l >= -67 -> "▂▄▆"; l >= -78 -> "▂▄"; else -> "▂" }
        val labels = aps.map { (if (it.likelyCam) "DASHCAM?  " else "") + it.ssid + "    " + bars(it.level) }.toTypedArray()
        AlertDialog.Builder(this, DLG).setTitle("Which Wi-Fi is the F17?")
            .setItems(labels) { _, i -> p.camSsid = aps[i].ssid; join(aps[i].ssid) }
            .setNegativeButton("Not listed — look again") { _, _ -> pickerShown = false; main.postDelayed(retryLink, 1500) }
            .setOnCancelListener { main.postDelayed(retryLink, 10_000) }
            .show()
    }

    private fun askCamPassword(ssid: String) {
        val et = EditText(this).apply {
            setText(p.camPass)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setTextColor(Color.WHITE)
        }
        val box = FrameLayout(this).apply { val pd = (20 * d).toInt(); setPadding(pd, (8 * d).toInt(), pd, 0); addView(et) }
        AlertDialog.Builder(this, DLG).setTitle("Dashcam Wi-Fi password")
            .setMessage("Shown on the F17's screen when its Wi-Fi is on. Default is 12345678." +
                if (ssid.isNotEmpty()) "\nNetwork: $ssid" else "")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                p.camPass = et.text.toString()
                joinFails = 0
                if (ssid.isNotEmpty()) { camWifi.release(); join(ssid) }
            }
            .setNegativeButton("Cancel") { _, _ -> main.postDelayed(retryLink, 10_000) }
            .show()
    }

    private fun maybeAskAutoStart() {
        if (Build.VERSION.SDK_INT < 29 || p.askedOverlay || !p.autoStart) return
        if (android.provider.Settings.canDrawOverlays(this)) return
        p.askedOverlay = true
        AlertDialog.Builder(this, DLG).setTitle("Open FA5 Vision when the car starts?")
            .setMessage("Android needs \"Display over other apps\" for this. Turn it on for FA5 Vision on the next screen, then hit back.")
            .setPositiveButton("Set it up") { _, _ -> openOverlaySettings() }
            .setNegativeButton("No thanks") { _, _ -> p.autoStart = false }
            .show()
    }

    private fun openOverlaySettings() {
        try {
            startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            toast("Settings → Apps → FA5 Vision → Display over other apps")
        }
    }

    // ------------------------------------------------------------------ GPS + permissions

    private val locListener = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            val cur = location
            // prefer fresh GPS fixes over network fixes (network has no speed)
            if (l.provider == LocationManager.NETWORK_PROVIDER && cur != null &&
                cur.provider == LocationManager.GPS_PROVIDER &&
                SystemClock.elapsedRealtimeNanos() - cur.elapsedRealtimeNanos < 10_000_000_000L) return
            location = l
            engine?.location = l
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private fun startGps() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        try {
            val providers = lm.allProviders
            if (providers.contains(LocationManager.GPS_PROVIDER)) {
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { location = it; engine?.location = it }
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locListener, Looper.getMainLooper())
            }
            if (providers.contains(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 0f, locListener, Looper.getMainLooper())
            }
        } catch (_: SecurityException) { } catch (_: Exception) { }
    }

    private fun stopGps() {
        try { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener) } catch (_: Exception) { }
    }

    private fun askPermissions() {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION)
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), REQ_LOC)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOC) {
            if (running) { startGps(); if (autoMode()) ensureLink() }
            maybeAskAutoStart()
        }
        if (requestCode == REQ_CAM && running && p.sourceType == "camera") startSource()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        const val TAG = "FA5Vision"
        const val REQ_LOC = 1
        const val REQ_CAM = 2
        const val REQ_FILE = 3
        const val ACTION_LOG = "com.fa5.vision.LOG"
        const val ACTION_FIND = "com.fa5.vision.FIND"
        val DLG = android.R.style.Theme_DeviceDefault_Dialog_Alert
        const val NO_STREAM_HELP =
            "Check these, then scan again:\n\n" +
            "1. The F17's Wi-Fi is ON (it can turn itself off after every power cycle).\n" +
            "2. This head unit is joined to the dashcam's Wi-Fi network (default password 12345678). " +
            "If Android warns \"no internet\", choose to stay connected.\n" +
            "3. The Redtiger app on your phone is closed — the cam usually allows one viewer.\n" +
            "4. Wireless CarPlay / Android Auto can hold the Wi-Fi radio. Use wired CarPlay while this runs.\n\n" +
            "If you know the URL from VLC, use Enter URL."
    }
}
