package com.fa5.vision

import android.content.Context
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Gets the app onto the dashcam's Wi-Fi without the user touching Settings.
 *
 * Android 10+: requests the cam's network just for this app (WifiNetworkSpecifier) and binds the
 * process to it. When the app lets go, Android rejoins the saved hotspot by itself. On units whose
 * Wi-Fi chip can hold two connections, the hotspot stays up the whole time.
 */
class CamWifi(ctx: Context) {
    class Ap(val ssid: String, val level: Int, val likelyCam: Boolean)

    private val app = ctx.applicationContext
    private val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val main = Handler(Looper.getMainLooper())
    private var cb: ConnectivityManager.NetworkCallback? = null

    @Volatile var network: Network? = null
        private set
    /** SSID of the network we're bound to (requested or found already connected). */
    @Volatile var boundSsid: String? = null
        private set

    val canRequest: Boolean get() = Build.VERSION.SDK_INT >= 29

    /** False if the network we bound to has gone away (cam switched off, out of range). */
    fun isAlive(): Boolean {
        val n = network ?: return false
        return try { cm.getNetworkCapabilities(n) != null } catch (_: Exception) { false }
    }

    /** True if the Wi-Fi chip can stay on the hotspot while also joined to the cam. */
    val dualWifi: Boolean
        get() = Build.VERSION.SDK_INT >= 31 && try { wm.isStaConcurrencyForLocalOnlyConnectionsSupported } catch (_: Throwable) { false }

    val wifiOn: Boolean get() = try { wm.isWifiEnabled } catch (_: Exception) { true }

    val locationOn: Boolean
        get() = if (Build.VERSION.SDK_INT >= 28) {
            try { (app.getSystemService(Context.LOCATION_SERVICE) as LocationManager).isLocationEnabled } catch (_: Exception) { true }
        } else true

    fun currentSsid(): String? = try {
        @Suppress("DEPRECATION")
        val s = wm.connectionInfo?.ssid
        val t = s?.trim('"')
        if (t.isNullOrEmpty() || t == "<unknown ssid>") null else t
    } catch (_: Exception) { null }

    /** Bind to the Wi-Fi network the system is already on (user joined the cam by hand). */
    fun bindToCurrentWifi(ssid: String): Boolean {
        try {
            @Suppress("DEPRECATION")
            val nets = cm.allNetworks
            for (n in nets) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    cm.bindProcessToNetwork(n)
                    network = n
                    boundSsid = ssid
                    return true
                }
            }
        } catch (_: Exception) { }
        return false
    }

    /** Kicks a Wi-Fi scan and returns the networks ~3.5 s later on the main thread. */
    fun scan(done: (List<Ap>) -> Unit) {
        try {
            @Suppress("DEPRECATION")
            wm.startScan()
        } catch (_: Exception) { }
        main.postDelayed({ done(results()) }, 3500)
    }

    fun results(): List<Ap> = try {
        val bySsid = HashMap<String, Int>()
        for (r in wm.scanResults) {
            @Suppress("DEPRECATION")
            val s = r.SSID
            if (s.isNullOrBlank()) continue
            val prev = bySsid[s]
            if (prev == null || r.level > prev) bySsid[s] = r.level
        }
        bySsid.map { (s, lvl) -> Ap(s, lvl, isLikelyCam(s)) }
            .sortedWith(compareByDescending<Ap> { it.likelyCam }.thenByDescending { it.level })
    } catch (_: SecurityException) { emptyList() } catch (_: Exception) { emptyList() }

    /**
     * Join [ssid] for this app only. Callbacks arrive on a binder thread.
     * The first time, Android shows a one-tap "Connect" prompt; after that it reconnects silently.
     */
    fun connect(ssid: String, pass: String, onUp: () -> Unit, onFail: () -> Unit, onLost: () -> Unit) {
        release()
        if (Build.VERSION.SDK_INT < 29) { onFail(); return }
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid)
        if (pass.isNotEmpty()) spec.setWpa2Passphrase(pass)
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec.build())
            .build()
        val c = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                network = n
                boundSsid = ssid
                cm.bindProcessToNetwork(n)
                onUp()
            }
            override fun onUnavailable() {
                network = null
                boundSsid = null
                onFail()
            }
            override fun onLost(n: Network) {
                if (network == n) {
                    network = null
                    boundSsid = null
                    cm.bindProcessToNetwork(null)
                    onLost()
                }
            }
        }
        cb = c
        try {
            cm.requestNetwork(req, c, 30_000)
        } catch (_: Exception) {
            cb = null
            onFail()
        }
    }

    /** Let go of the cam network; Android falls back to the hotspot on its own. */
    fun release() {
        cb?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) { } }
        cb = null
        if (network != null) {
            try { cm.bindProcessToNetwork(null) } catch (_: Exception) { }
            network = null
        }
        boundSsid = null
    }

    companion object {
        private val HINTS = listOf(
            "redtiger", "red tiger", "f17", "dashcam", "dash_cam", "dash-cam", "cardv", "car_dv", "car-dv",
            "dvr", "nvt", "novatek", "viidure", "roadcam", "dvcam", "carcam", "car_cam",
        )
        fun isLikelyCam(ssid: String): Boolean {
            val s = ssid.lowercase()
            return HINTS.any { s.contains(it) }
        }
    }
}
