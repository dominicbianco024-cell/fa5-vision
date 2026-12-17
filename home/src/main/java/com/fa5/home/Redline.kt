package com.fa5.home

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.view.MotionEvent
import android.view.View
import com.redline.hu.core.Brain
import com.redline.hu.core.Car
import com.redline.hu.core.Demo
import com.redline.hu.core.Live
import com.redline.hu.core.Store
import com.redline.hu.gfx.AndroidGfx
import com.redline.hu.obd.LinkState
import com.redline.hu.obd.ObdEngine
import com.redline.hu.ui.Anim
import com.redline.hu.ui.Hud
import com.redline.hu.ui.Snap
import com.redline.hu.ui.Ui
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private class PrefStore(val sp: SharedPreferences) : Store {
    override fun getF(k: String, d: Float) = sp.getFloat(k, d)
    override fun putF(k: String, v: Float) { sp.edit().putFloat(k, v).apply() }
    override fun getS(k: String, d: String) = sp.getString(k, d) ?: d
    override fun putS(k: String, v: String) { sp.edit().putString(k, v).apply() }
}

/** Owns the gauge data: finds the Wi-Fi OBD adapter by itself, polls the car, feeds the dials. */
class RedlineCtl(private val ctx: Context) {
    val sp: SharedPreferences = ctx.getSharedPreferences("redline", Context.MODE_PRIVATE)
    val live = Live()
    val brain = Brain(live, PrefStore(sp))
    val ui = Ui()
    val snap = Snap(live, brain, ui)
    private val anim = Anim()
    private val demo = Demo(live, brain)
    private var engine: ObdEngine? = null
    private var lastFrame = 0L
    private val clockFmt = SimpleDateFormat("h:mm", Locale.US)
    @Volatile private var phase = ""
    var running = false; private set

    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    @Volatile private var net: Network? = null
    private var netCb: ConnectivityManager.NetworkCallback? = null
    @Volatile private var netLatch = CountDownLatch(1)
    @Volatile private var nextReqAt = 0L
    /** True while Android's "connect to device" prompt may be on screen. */
    val joining: Boolean get() = netCb != null && net == null

    fun start() {
        if (running) return
        running = true
        ui.t0 = System.currentTimeMillis()
        brain.setCar(Car.byId(sp.getString("car", null)))
        ui.metric = sp.getBoolean("metric", false)
        ui.bezel = sp.getBoolean("bezel", true)
        ui.demo = sp.getBoolean("demo", false)
        if (ui.demo) demo.start()
        else engine = ObdEngine(live, ::connect, onSample = { brain.onSample(it) }).also { it.start() }
    }

    fun stop() {
        if (!running) return
        running = false
        demo.stop()
        engine?.stop(); engine = null
        releaseNet()
        live.clear()
    }

    fun restart() { stop(); start() }

    fun readCodes() { engine?.readCodes(); if (engine == null) ui.toast("Demo mode — no car connected", System.currentTimeMillis()) }
    fun clearCodes() { engine?.clearCodes() }

    /** Called once per drawn frame. */
    fun frame(now: Long) {
        anim.dt = if (lastFrame == 0L) 0.016f else ((now - lastFrame) / 1000f).coerceIn(0.001f, 0.1f)
        lastFrame = now
        ui.clock = clockFmt.format(Date(now))
        val e = engine
        if (ui.demo) { ui.linkText = "DEMO"; ui.linkColor = 0xFFF2B53A.toInt(); ui.linkHz = 0f }
        else if (e != null) {
            ui.linkHz = if (e.state == LinkState.LIVE) e.hz else 0f
            when (e.state) {
                LinkState.LIVE -> { ui.linkText = "LIVE"; ui.linkColor = 0xFF34D17A.toInt() }
                LinkState.NO_ECU -> { ui.linkText = "TURN KEY ON"; ui.linkColor = 0xFFF2B53A.toInt() }
                LinkState.INIT -> { ui.linkText = "LINKING"; ui.linkColor = 0xFF47A6FF.toInt() }
                else -> { ui.linkText = if (phase.isNotEmpty()) phase else "SEARCHING"; ui.linkColor = 0xFF8A8A92.toInt() }
            }
        }
        snap.build(now, anim)
    }

    // ------------------------------------------------------------------ finding the adapter

    private fun host() = sp.getString("obdHost", "192.168.0.10") ?: "192.168.0.10"
    private fun port() = sp.getInt("obdPort", 35000)
    fun ssid() = sp.getString("obdSsid", "WIFI_OBDII") ?: "WIFI_OBDII"

    /** Runs on the OBD thread. Tries the current Wi-Fi first, then joins the adapter's own Wi-Fi. */
    private fun connect(): Socket {
        val addr = InetSocketAddress(host(), port())
        if (net == null) phase = "SEARCHING"
        try { val s = Socket(); s.connect(addr, 1200); phase = ""; return s } catch (_: Exception) { }
        if (Build.VERSION.SDK_INT < 29) throw IOException("join ${ssid()} in Wi-Fi settings")
        var n = net
        if (n == null) phase = "JOINING OBD WI-FI"
        if (n == null) {
            val wait = nextReqAt - System.currentTimeMillis()
            if (wait > 0) { Thread.sleep(wait.coerceAtMost(20_000)) }
            requestNet()
            netLatch.await(30, TimeUnit.SECONDS)
            n = net
            if (n == null) { nextReqAt = System.currentTimeMillis() + 20_000; phase = "OBD WI-FI NOT FOUND"; throw IOException("${ssid()} not found") }
        }
        // Try the usual adapter address, then whatever the adapter's Wi-Fi says its own address is.
        val hosts = LinkedHashSet<String>(); hosts.add(host())
        try {
            cm.getLinkProperties(n)?.let { lp ->
                for (r in lp.routes) r.gateway?.hostAddress?.let { if (it != "0.0.0.0" && !it.contains(':')) hosts.add(it) }
                if (Build.VERSION.SDK_INT >= 30) lp.dhcpServerAddress?.hostAddress?.let { hosts.add(it) }
            }
        } catch (_: Exception) { }
        for (h in hosts) {
            val s = n.socketFactory.createSocket()
            try { s.connect(InetSocketAddress(h, port()), 4000); phase = ""; return s }
            catch (e: Exception) { try { s.close() } catch (_: Exception) { } }
        }
        phase = "ON WI-FI · ADAPTER BUSY?"
        Thread.sleep(1500)
        throw IOException("adapter not answering at ${hosts.joinToString()}")
    }

    @Synchronized private fun requestNet() {
        if (netCb != null || Build.VERSION.SDK_INT < 29) return
        netLatch = CountDownLatch(1)
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid()).build()
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { net = network; netLatch.countDown() }
            override fun onLost(network: Network) { net = null; dropRequest() }
            override fun onUnavailable() { net = null; dropRequest(); netLatch.countDown() }
        }
        netCb = cb
        try { cm.requestNetwork(req, cb) } catch (e: Exception) { netCb = null; netLatch.countDown() }
    }

    @Synchronized private fun dropRequest() {
        netCb?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) { } }
        netCb = null
    }

    private fun releaseNet() { dropRequest(); net = null }
}

class RedlineView(ctx: Context, private val ctl: RedlineCtl) : View(ctx) {
    var onTap: (String) -> Unit = {}
    var onHold: (String) -> Unit = {}
    private val g = AndroidGfx(ctx.assets)
    private var k = 1f
    private var downId = ""
    private var held = false
    private val hold = Runnable { if (downId.isNotEmpty()) { held = true; onHold(downId) } }

    override fun onDraw(c: Canvas) {
        if (!ctl.running) return
        k = width / 1280f
        val now = System.currentTimeMillis()
        ctl.frame(now)
        g.c = c; g.baseScale = k
        c.save(); c.scale(k, k)
        Hud.draw(g, 1280f, height / k, ctl.snap, ctl.ui)
        c.restore()
        if (visibility == VISIBLE) postInvalidateOnAnimation()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x / k; val y = e.y / k
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downId = ctl.ui.hits.lastOrNull { it.contains(x, y) }?.id ?: ""
                held = false
                ctl.ui.pressId = downId; ctl.ui.pressAt = System.currentTimeMillis()
                removeCallbacks(hold); if (downId.isNotEmpty()) postDelayed(hold, 650)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                val id = downId; downId = ""
                if (id.isNotEmpty() && !held && ctl.ui.hits.any { it.id == id && it.contains(x, y) }) onTap(id)
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(hold); downId = "" }
        }
        return true
    }
}
