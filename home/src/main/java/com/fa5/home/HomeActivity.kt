package com.fa5.home

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.redline.hu.core.Car
import com.redline.hu.snd.Fx
import com.redline.hu.snd.ENGINES
import com.redline.hu.snd.SoundTab
import java.io.File

/** FA5 Home: replacement home screen for the head unit, with the REDLINE gauges built in. */
class HomeActivity : Activity() {
    private class App(val label: String, val pkg: String, val cls: String, val icon: Drawable)

    private val sp by lazy { getSharedPreferences("home", MODE_PRIVATE) }
    private var apps: List<App> = emptyList()
    private lateinit var root: FrameLayout
    private lateinit var bg: ImageView
    private lateinit var home: HomeView
    private lateinit var ctl: RedlineCtl
    private lateinit var gauges: RedlineView
    private lateinit var sound: SoundView
    private lateinit var drawer: LinearLayout
    private lateinit var grid: GridView
    private lateinit var sans: Typeface

    private val BG = 0xFF08080A.toInt()
    private val EDGE = 0xFF26262C.toInt()
    private val RED = 0xFFFF2D2D.toInt()
    private val TEXT = 0xFFF4F4F5.toInt()
    private val DLG = android.R.style.Theme_DeviceDefault_Dialog_Alert
    private val SLOTS = 6
    private val REQ_LOGO = 1
    private val REQ_BG = 2

    private val GUESS = arrayOf(
        listOf("zlink", "zjinnova", "carplay", "autolink", "tlink", "carlink"),
        listOf("com.fa5.vision"),
        listOf("radio"),
        listOf("btmusic", "bluetooth", "music"),
        listOf("maps", "navi", "waze"),
        listOf("settings"),
    )

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sans = try { Typeface.createFromAsset(assets, "fonts/Barlow-SemiBold.ttf") } catch (e: Exception) { Typeface.DEFAULT_BOLD }
        window.statusBarColor = BG
        window.navigationBarColor = BG

        root = FrameLayout(this).apply { setBackgroundColor(BG) }
        bg = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        root.addView(bg, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        home = HomeView(this)
        home.onTap = { id ->
            when {
                id.startsWith("tile:") -> tapTile(id.substring(5).toInt())
                id == "apps" -> showDrawer(true)
                id == "redline" -> showGauges(true)
                id == "sound" -> showSound(true)
                id == "setup" || id == "logo" -> menu()
            }
        }
        home.onHold = { id -> if (id.startsWith("tile:")) pickFor(id.substring(5).toInt()) else menu() }
        root.addView(home, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        ctl = Hub.ctl(this)
        gauges = RedlineView(this, ctl).apply { visibility = View.GONE }
        gauges.onTap = ::gaugeTap
        gauges.onHold = { id -> if (id == "records") confirm("Reset all records for ${ctl.brain.car.name}?") { ctl.brain.resetRecords() } }
        root.addView(gauges, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        sound = SoundView(this, ctl).apply { visibility = View.GONE }
        sound.onTap = ::soundTap
        root.addView(sound, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        home.soundMeter = { if (ctl.audio.running) ctl.audio.level else -1f }

        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(0xF608080A.toInt()); visibility = View.GONE
            setPadding(dp(20f), dp(10f), dp(20f), dp(10f)); isClickable = true
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(label("ALL APPS", 18f, RED).apply { letterSpacing = 0.2f }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(label("CLOSE", 16f, TEXT).apply {
            letterSpacing = 0.2f; gravity = Gravity.CENTER; background = panel(dp(22f).toFloat())
            setPadding(dp(26f), 0, dp(26f), 0); setOnClickListener { showDrawer(false) }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(44f)))
        drawer.addView(head, LinearLayout.LayoutParams(MATCH_PARENT, dp(54f)))
        grid = GridView(this).apply {
            numColumns = 6; verticalSpacing = dp(10f); horizontalSpacing = dp(10f); selector = panel(dp(16f).toFloat())
            setOnItemClickListener { _, _, pos, _ -> launch(apps[pos]); showDrawer(false) }
        }
        drawer.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(drawer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        setContentView(root)
        loadImages()
        if (intent?.getStringExtra("page") == "sound") showSound(true)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        loadApps()
        refreshTiles()
        home.paused = gauges.visibility == View.VISIBLE || sound.visibility == View.VISIBLE
        home.invalidate()
        if (gauges.visibility == View.VISIBLE) { ctl.hold("gauges"); gauges.invalidate() }
        if (sound.visibility == View.VISIBLE) { ctl.hold("page"); sound.invalidate() }
    }

    private var resumed = false
    override fun onPause() { super.onPause(); resumed = false; home.paused = true }

    // Android's Wi-Fi prompt covers this screen while joining the OBD adapter; stopping then would cancel the join.
    override fun onStop() {
        super.onStop()
        if (!ctl.joining) letGo()
        else root.postDelayed({ if (!resumed) letGo() }, 45_000)
    }
    private fun letGo() { ctl.release("gauges"); ctl.release("page") }      // sound keeps its own hold

    override fun onNewIntent(intent: Intent?) {       // Home button, or the sound notification
        super.onNewIntent(intent); showDrawer(false)
        if (intent?.getStringExtra("page") == "sound") { showGauges(false); showSound(true) }
    }

    @Deprecated("home screens swallow Back")
    override fun onBackPressed() {
        if (drawer.visibility == View.VISIBLE) showDrawer(false) else if (sound.visibility == View.VISIBLE) showSound(false) else if (gauges.visibility == View.VISIBLE) showGauges(false)
    }

    // ------------------------------------------------------------------ REDLINE page

    private fun showGauges(on: Boolean) {
        if (on) {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION), 7)
            ctl.hold("gauges")
            gauges.visibility = View.VISIBLE; gauges.invalidate()
            home.paused = true
        } else {
            gauges.visibility = View.GONE
            ctl.release("gauges")
            home.paused = false; home.invalidate()
        }
    }

    // ------------------------------------------------------------------ engine sound page

    private fun showSound(on: Boolean) {
        if (on) {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION), 7)
            ctl.hold("page")
            sound.visibility = View.VISIBLE; sound.invalidate()
            home.paused = true
        } else {
            sound.visibility = View.GONE
            ctl.snd.pedal = 0f
            ctl.release("page")
            home.paused = false; home.invalidate()
        }
    }

    private fun soundTap(id: String) {
        when {
            id == "back" -> showSound(false)
            id == "power" -> Hub.soundOn(this, !ctl.audio.running)
            id == "gas:start" -> Hub.soundOn(this, true)
            // tap a car to pick it, tap it again to tune it
            id.startsWith("eng:") -> { val i = id.substring(4).toInt(); if (i == ctl.snd.engine) sound.st.tuning = true else ctl.pickEngine(i) }
            id == "mode:0" || id == "mode:1" -> sound.st.tuning = id == "mode:1"
            id.startsWith("tab:") -> sound.st.tab = SoundTab.valueOf(id.substring(4))
            id.startsWith("tg:") -> Fx.values().firstOrNull { it.key == id.substring(3) }?.let { val a = ctl.audio; a.fx[it.ordinal] = if (a.fx[it.ordinal] > 0.5f) 0f else 1f; a.save() }
            id == "bov:0" || id == "bov:1" -> { ctl.audio.fx[Fx.FLUTTER.ordinal] = if (id == "bov:1") 1f else 0f; ctl.audio.save() }
            id == "reset:tab" -> ctl.audio.resetFx(sound.st.shownTab().all)
            id == "reset:car" -> confirm("Put every ${ENGINES[ctl.snd.engine].code} sound back to stock?") { ctl.audio.resetFx() }
            id == "out" -> pickOutput()
            id == "menu" -> soundMenu()
            id == "link" -> toast(if (ctl.ui.linkText == "LIVE") "Connected to your car" else "Key on, physical dial unplugged, then tap Connect if Android asks about ${ctl.ssid()}")
        }
    }

    private fun pickOutput() {
        val a = ctl.audio; val t = a.to; fun m(i: Int) = if (t == i) "✓ " else ""
        val items = arrayOf("${m(0)}JBL over USB", "${m(1)}Car speakers", "${m(2)}JBL + car speakers", "Car speaker loudness next to the JBL: ${(a.carLevel * 100).toInt()}%  (tap to change)",
            "${m(3)}Something else: AUX, Bluetooth…", "Car speakers silent? Fix it here", "No sound? Run the sound test", "Sound details (processor ${(a.cpu * 100).toInt()}%)")
        AlertDialog.Builder(this, DLG).setTitle("Play engine sound through").setItems(items) { _, w ->
            when (w) {
                0, 1, 2 -> { a.sendTo(w); if (a.needsOk()) a.usb.find()?.let { d -> a.usb.ask(d) } else if (w > 0 && a.usb.find() != null && !a.usbLeftAlone()) carHelp() }
                3 -> { val s = floatArrayOf(.15f, .25f, .35f, .5f, .75f, 1f); a.setCar(s.firstOrNull { it > a.carLevel + .01f } ?: s[0]); pickOutput() }
                4 -> pickOther()
                5 -> carHelp()
                6 -> soundTest()
                else -> AlertDialog.Builder(this, DLG).setTitle("Sound details").setMessage(a.details()).setPositiveButton("OK", null).show()
            }
        }.show()
    }
    private fun carHelp() {
        val on = ctl.audio.usbLeftAlone(); val dev = Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        val b = AlertDialog.Builder(this, DLG).setTitle(if (on) "The switch is on" else "Free up the car speakers")
        if (on) b.setMessage("Android is leaving the JBL alone." + (if (ctl.audio.androidHasJbl()) "\n\nOne step left: unplug the JBL's USB, wait 3 seconds, plug it back in." else "\n\nIf the car's still quiet, turn up the head unit volume, then run the sound test.")).setPositiveButton("OK", null)
        else if (dev) b.setMessage("Android sends all the car's sound to the JBL while it's plugged in. Turn that off once:\n\n1. Tap Open\n2. Scroll to \"Disable USB audio routing\" and turn it ON\n3. Unplug the JBL's USB and plug it back in").setPositiveButton("Open") { _, _ -> if (!open(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))) toast("Open Settings, then Developer options") }.setNegativeButton("Later", null)
        else b.setMessage("Android sends all the car's sound to the JBL while it's plugged in. First unlock the hidden settings:\n\n1. Tap Open\n2. Find \"Build number\" and tap it 7 times (if it asks for a password, that's the head unit's factory lock)\n3. Come back, tap OUT, then \"Car speakers silent?\" again").setPositiveButton("Open") { _, _ -> if (!open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))) toast("Open Settings, then About") }.setNegativeButton("Later", null)
        b.show()
    }
    private fun pickOther() {
        val a = ctl.audio; val outs = a.outputs()
        val items = outs.map { (if (a.to == 3 && a.isChosen(it)) "✓ " else "") + a.label(it) }.toTypedArray() + arrayOf("Bluetooth settings…")
        AlertDialog.Builder(this, DLG).setTitle("Other outputs").setItems(items) { _, w -> if (w == items.size - 1) open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) else a.choose(outs[w]) }.show()
    }

    /** Beeps through every route there is, then keeps the ones you heard. */
    private fun soundTest() {
        val a = ctl.audio; val jbl = a.usb.find()
        if (jbl != null && !a.usb.allowed(jbl)) { a.usb.ask(jbl) { ok -> runOnUiThread { if (ok) soundTest() else toast("The test needs you to allow the JBL") } }; return }
        val was = a.running; val log = StringBuilder()
        val head = "JBL: 1 or 2 beeps.  Car speakers: 3 to 8 beeps.\nRemember which ones you hear."
        val d = AlertDialog.Builder(this, DLG).setTitle("Sound test: count the beeps").setMessage(head).setCancelable(false).show()
        Thread {
            try { a.test { line -> runOnUiThread { log.append(line).append("\n"); d.setMessage("$head\n\n$log") } } } catch (e: Throwable) { log.append("test stopped: ${e.message}\n") }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                d.dismiss()
                fun report() = AlertDialog.Builder(this, DLG).setTitle("Take a photo of this").setMessage("$log\nAndroid volume: ${a.volumeText()}\n${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}").setPositiveButton("OK") { _, _ -> if (was) Hub.soundOn(this, true) }.show()
                AlertDialog.Builder(this, DLG).setTitle("What came out of the JBL?").setCancelable(false).setItems(arrayOf("1 beep", "2 beeps", "Both", "Nothing", "Play it again")) { _, j ->
                    if (j == 4) { soundTest(); return@setItems }
                    if (j < 3) a.useDirect(j != 1)
                    AlertDialog.Builder(this, DLG).setTitle("Lowest number from the car speakers?").setCancelable(false).setItems(arrayOf("3 beeps", "4 beeps", "5 beeps", "6 beeps", "7 beeps", "8 beeps", "Nothing")) { _, c ->
                        if (c < 6) a.useCarRoute(c)
                        if (j == 3 || c == 6) report() else { toast("Saved. Hold GAS"); if (was) Hub.soundOn(this, true) }
                    }.show()
                }.show()
            }
        }.start()
    }

    private fun soundMenu() {
        val s = ctl.sp; val demo = s.getBoolean("demo", false)
        val items = arrayOf(
            if (ctl.snd.realRpm) "Revs: same rpm as my car  (tap to scale)" else "Revs: scaled, my redline = their redline  (tap for same rpm)",
            "Loudness: ${arrayOf("natural  (tap for MAX)", "MAX  (tap for LOUDEST)", "LOUDEST  (tap for natural)")[ctl.audio.loud]}",
            "Demo drive (no car needed): ${if (demo) "ON" else "off"}",
            "No sound? Run the sound test",
            "My car: ${ctl.brain.car.full}",
            "OBD Wi-Fi name: ${ctl.ssid()}",
            "About the sound",
        )
        AlertDialog.Builder(this, DLG).setTitle("Engine sound").setItems(items) { _, w ->
            when (w) {
                0 -> ctl.setRealRpm(!ctl.snd.realRpm)
                1 -> { ctl.audio.louder(); toast(arrayOf("Natural", "MAX", "LOUDEST. Turn the JBL up slowly")[ctl.audio.loud]) }
                2 -> { s.edit().putBoolean("demo", !demo).apply(); ctl.restart() }
                3 -> soundTest()
                4, 5 -> gaugeMenu()
                6 -> AlertDialog.Builder(this, DLG).setTitle("About the sound").setMessage(
                    "Every cylinder is simulated from your live revs, throttle and manifold pressure. Processor use: ${(ctl.audio.cpu * 100).toInt()}% of one core.\n\n" +
                    "Nothing you hear is a recording.\n\nGas physics adapted from engine-sim by Ange Yaghi (MIT licence):\n\n" + licence()).setPositiveButton("OK", null).show()
            }
        }.show()
    }
    private fun licence() = try { assets.open("engine_sound/LICENSE-engine-sim.txt").use { it.readBytes().toString(Charsets.UTF_8) } } catch (_: Exception) { "" }

    private fun gaugeTap(id: String) {
        val ui = ctl.ui
        when {
            id == "logo" -> showGauges(false)
            id.startsWith("tab:") -> { ui.page = id.substring(4).toInt(); ui.focus = -1 }
            id == "face:back" -> ui.focus = -1
            id.startsWith("face:") -> { ui.page = 1; ui.focus = id.substring(5).toInt() }
            id.startsWith("knob:") -> ui.focus = (ui.focus + id.substring(5).toInt() + Ui6) % Ui6
            id == "carplay" -> slotApp(0)?.let { launch(it) } ?: toast("Set tile 01 to your CarPlay app first")
            id == "codes:read" -> ctl.readCodes()
            id == "codes:clear" -> confirm("Clear the engine codes? This also resets the smog monitors.") { ctl.clearCodes() }
            id == "settings" || id == "status" -> gaugeMenu()
        }
    }
    private val Ui6 = 6

    private fun gaugeMenu() {
        val s = ctl.sp
        val car = ctl.brain.car
        val items = arrayOf(
            "Car: ${car.full}  (tap to switch)",
            "Units: ${if (s.getBoolean("metric", false)) "metric" else "US"}  (tap to switch)",
            "Demo mode: ${if (s.getBoolean("demo", false)) "ON" else "off"}",
            "Orange dial bezel: ${if (s.getBoolean("bezel", true)) "on" else "off"}",
            "OBD Wi-Fi name: ${ctl.ssid()}",
            "Reset trip",
            "Back to home",
        )
        AlertDialog.Builder(this, DLG).setTitle("REDLINE").setItems(items) { _, w ->
            when (w) {
                0 -> { val i = Car.ALL.indexOf(car); s.edit().putString("car", Car.ALL[(i + 1) % Car.ALL.size].id).apply(); ctl.restart() }
                1 -> { s.edit().putBoolean("metric", !s.getBoolean("metric", false)).apply(); ctl.restart() }
                2 -> { s.edit().putBoolean("demo", !s.getBoolean("demo", false)).apply(); ctl.restart() }
                3 -> { s.edit().putBoolean("bezel", !s.getBoolean("bezel", true)).apply(); ctl.restart() }
                4 -> {
                    val e = EditText(this).apply { setText(ctl.ssid()); setSingleLine() }
                    AlertDialog.Builder(this, DLG).setTitle("OBD adapter Wi-Fi name").setView(e)
                        .setPositiveButton("Save") { _, _ -> s.edit().putString("obdSsid", e.text.toString().trim()).apply(); ctl.restart() }
                        .setNegativeButton("Cancel", null).show()
                }
                5 -> ctl.brain.resetTrip()
                6 -> showGauges(false)
            }
        }.show()
    }

    private fun confirm(msg: String, yes: () -> Unit) {
        AlertDialog.Builder(this, DLG).setMessage(msg).setPositiveButton("Yes") { _, _ -> yes() }.setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ apps

    private fun loadApps() {
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list: List<ResolveInfo> = try { packageManager.queryIntentActivities(q, 0) } catch (e: Exception) { emptyList() }
        apps = list.filter { it.activityInfo.packageName != packageName }
            .map { App(it.loadLabel(packageManager).toString(), it.activityInfo.packageName, it.activityInfo.name, it.loadIcon(packageManager)) }
            .sortedBy { it.label.lowercase() }
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = apps.size
            override fun getItem(p: Int) = apps[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, old: View?, parent: ViewGroup?): View {
                val v = (old as? LinearLayout) ?: LinearLayout(this@HomeActivity).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(6f), dp(12f), dp(6f), dp(12f))
                    addView(ImageView(this@HomeActivity), LinearLayout.LayoutParams(dp(60f), dp(60f)))
                    addView(label("", 13f, TEXT).apply { gravity = Gravity.CENTER; maxLines = 1; setPadding(0, dp(8f), 0, 0) })
                }
                (v.getChildAt(0) as ImageView).setImageDrawable(apps[p].icon)
                (v.getChildAt(1) as TextView).text = apps[p].label
                return v
            }
        }
    }

    private fun slotApp(i: Int): App? {
        val saved = sp.getString("slot$i", null)
        if (saved == "") return null
        if (saved != null) return apps.firstOrNull { "${it.pkg}/${it.cls}" == saved } ?: apps.firstOrNull { it.pkg == saved.substringBefore('/') }
        val words = GUESS[i]
        for (w in words) apps.firstOrNull { it.pkg.lowercase().contains(w) }?.let { return it }
        for (w in words) apps.firstOrNull { it.label.lowercase().contains(w) }?.let { return it }
        return null
    }

    private fun role(a: App): String {
        val k = (a.pkg + " " + a.label).lowercase()
        fun any(vararg w: String) = w.any { k.contains(it) }
        return when {
            a.pkg == "com.fa5.vision" -> "vision"
            any("zlink", "zjinnova", "carplay", "autolink", "tlink", "carlink") -> "carplay"
            any("radio") -> "radio"
            any("music", "spotify", "player") -> "music"
            any("maps", "navi", "waze", "here") -> "nav"
            any("settings", "carsetting") -> "settings"
            any("phone", "dialer") -> "phone"
            else -> "app"
        }
    }

    private fun refreshTiles() {
        val list = ArrayList<Tile>(); val ic = HashMap<Int, Drawable>()
        for (i in 0 until SLOTS) {
            val a = slotApp(i)
            if (a == null) { list.add(Tile("", "empty")); continue }
            val r = role(a)
            list.add(Tile(a.label, r)); if (r == "app") ic[i] = a.icon
        }
        home.tiles = list; home.tileIcons = ic; home.invalidate()
    }

    private fun tapTile(i: Int) { val a = slotApp(i); if (a == null) pickFor(i) else launch(a) }

    private fun pickFor(i: Int) {
        val names = arrayOf("(empty)") + apps.map { it.label }
        AlertDialog.Builder(this, DLG).setTitle("Tile ${i + 1}")
            .setItems(names) { _, w ->
                sp.edit().putString("slot$i", if (w == 0) "" else "${apps[w - 1].pkg}/${apps[w - 1].cls}").apply()
                refreshTiles()
            }.show()
    }

    private fun launch(a: App) {
        try {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(a.pkg, a.cls))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        } catch (e: Exception) { toast("Couldn't open ${a.label}") }
    }

    private fun showDrawer(on: Boolean) { drawer.visibility = if (on) View.VISIBLE else View.GONE }

    // ------------------------------------------------------------------ setup menu

    private fun guardOn(): Boolean =
        (Settings.Secure.getString(contentResolver, "enabled_accessibility_services") ?: "").contains(packageName)

    private fun menu() {
        val on = guardOn()
        val taught = sp.getString("taught", "") ?: ""
        val items = arrayOf(
            if (on) "Home button takeover: ON" else "Home button takeover: OFF — tap to turn on",
            if (taught.isEmpty()) "Teach the Home button (do this if Home still opens the old screen)" else "Re-teach the Home button (learned: $taught)",
            "Set my logo (image)", "Set background (image)", "Remove logo", "Remove background",
            "Open the old home screen", "System settings")
        AlertDialog.Builder(this, DLG).setTitle("FA5 Home").setItems(items) { _, w ->
            when (w) {
                0 -> {
                    toast("Switch \"FA5 Home button\" ON. Greyed out? Apps → FA5 Home → ⋮ → Allow restricted settings")
                    open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) || open(Intent(Settings.ACTION_SETTINGS))
                }
                1 -> if (!on) toast("Turn the takeover ON first (first item)") else {
                    sp.edit().putLong("learnUntil", System.currentTimeMillis() + 20_000).putLong("pauseUntil", 0L).apply()
                    toast("Now press the Home button once")
                }
                2 -> pickImage(REQ_LOGO)
                3 -> pickImage(REQ_BG)
                4 -> { File(filesDir, "logo").delete(); loadImages() }
                5 -> { File(filesDir, "bg").delete(); loadImages() }
                6 -> oldHome()
                7 -> open(Intent(Settings.ACTION_SETTINGS))
            }
        }.show()
    }

    private fun open(i: Intent): Boolean = try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: Exception) { false }

    private fun oldHome() {
        sp.edit().putLong("pauseUntil", System.currentTimeMillis() + 120_000).apply()   // let it stay up for 2 min
        val taught = sp.getString("taught", "") ?: ""
        if (taught.isNotEmpty()) packageManager.getLaunchIntentForPackage(taught)?.let { if (open(it)) return }
        val homes = try { packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0) } catch (e: Exception) { emptyList() }
        val other = homes.firstOrNull { it.activityInfo.packageName != packageName && it.activityInfo.packageName != "com.android.settings" }
        if (other == null) { toast("Press the Home button — the old screen stays up for 2 minutes"); return }
        open(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .setComponent(ComponentName(other.activityInfo.packageName, other.activityInfo.name)))
    }

    private var pendingReq = 0

    private fun pickImage(req: Int) {
        val perm = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_IMAGES
                   else android.Manifest.permission.READ_EXTERNAL_STORAGE
        if (checkSelfPermission(perm) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingReq = req; requestPermissions(arrayOf(perm), 8); return
        }
        openPicker(req)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code != 8) return
        if (res.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) openPicker(pendingReq)
        else toast("Allow photo access so FA5 Home can see your images")
    }

    private fun openPicker(req: Int) {
        val name = if (req == REQ_LOGO) "logo" else "bg"
        val shown = ImagePicker(this) { uri -> saveImage(uri, name) }.show(if (req == REQ_LOGO) "Pick your logo" else "Pick a background")
        if (shown) return
        try {   // nothing indexed: fall back to any system picker
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), req)
        } catch (e: Exception) { toast("No images found. Put a JPG or PNG in Download or Pictures, or on a USB stick, then try again") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        saveImage(uri, if (requestCode == REQ_LOGO) "logo" else "bg")
    }

    private fun saveImage(uri: android.net.Uri, name: String) {
        try {
            contentResolver.openInputStream(uri)?.use { ins -> File(filesDir, name).outputStream().use { ins.copyTo(it) } }
            loadImages()
            toast(if (name == "logo") "Logo set" else "Background set")
        } catch (e: Exception) { toast("Couldn't read that image") }
    }

    private fun decode(name: String, maxPx: Int): BitmapDrawable? {
        val f = File(filesDir, name)
        if (!f.exists()) return null
        return try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            var s = 1
            while (o.outWidth / s > maxPx || o.outHeight / s > maxPx) s *= 2
            val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
            BitmapDrawable(resources, b)
        } catch (e: Throwable) { null }
    }

    private fun loadImages() {
        home.logo = decode("logo", 1024)?.bitmap
        val back = decode("bg", 2048)
        bg.setImageDrawable(back)
        home.face.hasBackdrop = back != null
        home.invalidate()
    }

    // ------------------------------------------------------------------ look

    private fun shape(fill: Int, edge: Int, r: Float) = GradientDrawable().apply { setColor(fill); cornerRadius = r; setStroke(dp(1.5f), edge) }
    private fun panel(r: Float): Drawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), shape(0xFF2A0E10.toInt(), RED, r))
        addState(intArrayOf(), shape(0xE6101014.toInt(), EDGE, r))
    }
    private fun label(s: String, size: Float, color: Int) = TextView(this).apply {
        text = s; typeface = sans; textSize = size; setTextColor(color); includeFontPadding = false
    }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
