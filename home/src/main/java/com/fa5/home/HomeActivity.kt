package com.fa5.home

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** FA5 Home: a replacement home screen for the head unit. Six big tiles, clock, your logo, all apps. */
class HomeActivity : Activity() {
    private class App(val label: String, val pkg: String, val cls: String, val icon: Drawable)

    private val sp by lazy { getSharedPreferences("home", MODE_PRIVATE) }
    private var apps: List<App> = emptyList()
    private lateinit var root: FrameLayout
    private lateinit var bg: ImageView
    private lateinit var logoImg: ImageView
    private lateinit var logoText: LinearLayout
    private lateinit var tiles: Array<LinearLayout>
    private lateinit var drawer: LinearLayout
    private lateinit var grid: GridView
    private lateinit var cond: Typeface
    private lateinit var black: Typeface
    private lateinit var sans: Typeface

    private val BG = 0xFF08080A.toInt()
    private val PANEL = 0xFF101014.toInt()
    private val EDGE = 0xFF26262C.toInt()
    private val RED = 0xFFFF2D2D.toInt()
    private val TEXT = 0xFFF4F4F5.toInt()
    private val DIM = 0xFF9A9AA1.toInt()
    private val SLOTS = 6
    private val REQ_LOGO = 1
    private val REQ_BG = 2

    // What each tile grabs the first time, by words in the app's package or name.
    private val GUESS = arrayOf(
        listOf("zlink", "zjinnova", "carplay", "autolink", "tlink", "carlink", "easyconn", "phonelink"),
        listOf("com.fa5.vision"),
        listOf("radio"),
        listOf("btmusic", "bluetooth", "music"),
        listOf("maps", "navi", "waze"),
        listOf("settings"),
    )

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()
    private fun font(f: String, fallback: Typeface) = try { Typeface.createFromAsset(assets, "fonts/$f") } catch (e: Exception) { fallback }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cond = font("BarlowCondensed-SemiBold.ttf", Typeface.DEFAULT_BOLD)
        black = font("BarlowCondensed-BlackItalic.ttf", Typeface.DEFAULT_BOLD)
        sans = font("Barlow-SemiBold.ttf", Typeface.DEFAULT_BOLD)
        window.statusBarColor = BG
        window.navigationBarColor = BG

        root = FrameLayout(this).apply { setBackgroundColor(BG) }
        bg = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        root.addView(bg, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val shade = View(this).apply { setBackgroundColor(0x99000000.toInt()); tag = "shade" }
        root.addView(shade, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(20f), dp(16f), dp(20f), dp(16f)) }

        // ---- left column: logo, clock, date, all apps
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val logoBox = FrameLayout(this)
        logoImg = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true }
        logoText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(label("FA5", black, 64f, TEXT))
            addView(label("CIVIC Si", sans, 15f, RED).apply { letterSpacing = 0.4f })
        }
        logoBox.addView(logoImg, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        logoBox.addView(logoText, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        logoBox.setOnLongClickListener { menu(); true }
        left.addView(logoBox, LinearLayout.LayoutParams(MATCH_PARENT, 0, 3f))
        val clock = TextClock(this).apply {
            format12Hour = "h:mm"; format24Hour = "H:mm"
            typeface = cond; textSize = 84f; setTextColor(TEXT); gravity = Gravity.CENTER; includeFontPadding = false
        }
        left.addView(clock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val date = TextClock(this).apply {
            format12Hour = "EEE  ·  MMM d"; format24Hour = "EEE  ·  MMM d"
            typeface = sans; textSize = 17f; setTextColor(DIM); gravity = Gravity.CENTER; letterSpacing = 0.18f
            isAllCaps = true
        }
        left.addView(date, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        left.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        val all = label("ALL APPS", sans, 17f, TEXT).apply {
            letterSpacing = 0.2f; gravity = Gravity.CENTER; background = panel(dp(28f).toFloat())
            setOnClickListener { showDrawer(true) }
            setOnLongClickListener { menu(); true }
        }
        left.addView(all, LinearLayout.LayoutParams(MATCH_PARENT, dp(56f)))
        row.addView(left, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { rightMargin = dp(18f) })

        // ---- right: 3 x 2 tiles
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val made = ArrayList<LinearLayout>()
        for (r in 0 until 2) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 3) {
                val i = r * 3 + c
                val t = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; background = panel(dp(22f).toFloat())
                    isClickable = true
                    setOnClickListener { tapTile(i) }
                    setOnLongClickListener { pickFor(i); true }
                }
                made.add(t)
                line.addView(t, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { setMargins(dp(7f), dp(7f), dp(7f), dp(7f)) })
            }
            right.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        tiles = made.toTypedArray()
        row.addView(right, LinearLayout.LayoutParams(0, MATCH_PARENT, 2.6f))
        root.addView(row, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // ---- all apps drawer
        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(0xF608080A.toInt()); visibility = View.GONE
            setPadding(dp(20f), dp(10f), dp(20f), dp(10f)); isClickable = true
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(label("ALL APPS", sans, 18f, RED).apply { letterSpacing = 0.2f }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(label("CLOSE", sans, 16f, TEXT).apply {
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
    }

    override fun onResume() {
        super.onResume()
        loadApps()
        for (i in 0 until SLOTS) drawTile(i)
    }

    override fun onNewIntent(intent: Intent?) { super.onNewIntent(intent); showDrawer(false) }   // Home button

    @Deprecated("home screens swallow Back")
    override fun onBackPressed() { showDrawer(false) }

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
                    addView(label("", sans, 13f, TEXT).apply { gravity = Gravity.CENTER; maxLines = 1; setPadding(0, dp(8f), 0, 0) })
                }
                (v.getChildAt(0) as ImageView).setImageDrawable(apps[p].icon)
                (v.getChildAt(1) as TextView).text = apps[p].label
                return v
            }
        }
    }

    private fun slotApp(i: Int): App? {
        val saved = sp.getString("slot$i", null)
        if (saved == "") return null                      // cleared on purpose
        if (saved != null) return apps.firstOrNull { "${it.pkg}/${it.cls}" == saved } ?: apps.firstOrNull { it.pkg == saved.substringBefore('/') }
        val words = GUESS[i]
        for (w in words) apps.firstOrNull { it.pkg.lowercase().contains(w) }?.let { return it }
        for (w in words) apps.firstOrNull { it.label.lowercase().contains(w) }?.let { return it }
        return null
    }

    private fun drawTile(i: Int) {
        val t = tiles[i]
        t.removeAllViews()
        val a = slotApp(i)
        if (a == null) {
            t.addView(label("+", cond, 54f, DIM).apply { gravity = Gravity.CENTER })
            t.addView(label("HOLD TO SET", sans, 12f, DIM).apply { letterSpacing = 0.2f; gravity = Gravity.CENTER })
            return
        }
        t.addView(ImageView(this).apply { setImageDrawable(a.icon) }, LinearLayout.LayoutParams(dp(92f), dp(92f)))
        t.addView(label(a.label.uppercase(), sans, 16f, TEXT).apply {
            letterSpacing = 0.14f; gravity = Gravity.CENTER; maxLines = 1; setPadding(dp(8f), dp(14f), dp(8f), 0)
        })
    }

    private fun tapTile(i: Int) { val a = slotApp(i); if (a == null) pickFor(i) else launch(a) }

    private fun pickFor(i: Int) {
        val names = arrayOf("(empty)") + apps.map { it.label }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Tile ${i + 1}")
            .setItems(names) { _, w ->
                sp.edit().putString("slot$i", if (w == 0) "" else "${apps[w - 1].pkg}/${apps[w - 1].cls}").apply()
                drawTile(i)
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

    // ------------------------------------------------------------------ menu, logo, background

    private fun menu() {
        val items = arrayOf("Make the Home button open FA5 Home", "Set my logo (image)", "Set background (image)", "Remove logo", "Remove background",
            "Open the old home screen", "Choose default home screen", "System settings")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("FA5 Home")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> {
                        toast("Find \"FA5 Home button\" in the list and switch it ON")
                        open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) || open(Intent(Settings.ACTION_SETTINGS))
                    }
                    1 -> pickImage(REQ_LOGO)
                    2 -> pickImage(REQ_BG)
                    3 -> { File(filesDir, "logo").delete(); loadImages() }
                    4 -> { File(filesDir, "bg").delete(); loadImages() }
                    5 -> oldHome()
                    6 -> open(Intent(Settings.ACTION_HOME_SETTINGS)) || open(Intent(Settings.ACTION_SETTINGS))
                    7 -> open(Intent(Settings.ACTION_SETTINGS))
                }
            }.show()
    }

    private fun open(i: Intent): Boolean = try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: Exception) { false }

    private fun oldHome() {
        val homes = try { packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0) } catch (e: Exception) { emptyList() }
        val other = homes.firstOrNull { it.activityInfo.packageName != packageName && !it.activityInfo.packageName.contains("fallback", true) }
        if (other == null) { toast("No other home screen found"); return }
        sp.edit().putLong("pauseUntil", System.currentTimeMillis() + 120_000).apply()   // let it stay up for 2 min
        open(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .setComponent(ComponentName(other.activityInfo.packageName, other.activityInfo.name)))
    }

    private fun pickImage(req: Int) {
        try {
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), req)
        } catch (e: Exception) { toast("No file picker on this unit — install a file manager, then try again") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        val name = if (requestCode == REQ_LOGO) "logo" else "bg"
        try {
            contentResolver.openInputStream(uri)?.use { ins -> File(filesDir, name).outputStream().use { ins.copyTo(it) } }
            loadImages()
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
        val logo = decode("logo", 1024)
        logoImg.setImageDrawable(logo)
        logoText.visibility = if (logo == null) View.VISIBLE else View.GONE
        val back = decode("bg", 2048)
        bg.setImageDrawable(back)
        root.findViewWithTag<View>("shade").visibility = if (back == null) View.GONE else View.VISIBLE
    }

    // ------------------------------------------------------------------ look

    private fun shape(fill: Int, edge: Int, r: Float) = GradientDrawable().apply { setColor(fill); cornerRadius = r; setStroke(dp(1.5f), edge) }
    private fun panel(r: Float): Drawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), shape(0xFF2A0E10.toInt(), RED, r))
        addState(intArrayOf(), shape(0xE6101014.toInt(), EDGE, r))
    }
    private fun label(s: String, tf: Typeface, size: Float, color: Int) = TextView(this).apply {
        text = s; typeface = tf; textSize = size; setTextColor(color); includeFontPadding = false
    }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
