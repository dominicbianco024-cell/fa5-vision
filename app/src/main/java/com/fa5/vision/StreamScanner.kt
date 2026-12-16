package com.fa5.vision

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * Finds a dashcam's live stream on the Wi-Fi network it hosts.
 * Probes the gateway + common dashcam IPs for RTSP (DESCRIBE → 200 + video SDP) and HTTP MJPEG.
 */
object StreamScanner {
    class Found(val url: String, val kind: String, val note: String)

    private val HOSTS = listOf(
        "192.168.1.254", "192.168.0.1", "192.168.169.1", "192.168.42.1", "192.168.1.1",
        "192.168.25.1", "192.168.10.1", "192.168.100.1", "192.168.8.1", "192.168.43.1",
    )
    private val RTSP_PATHS = listOf(
        "", "/", "/xxxx.mov", "/xxx.mov", "/live", "/livestream/12", "/livestream/11", "/live/ch00_0",
        "/ch0", "/ch1", "/stream1", "/av0_0", "/11", "/12", "/H264", "/live.sdp", "/video", "/main", "/front",
    )
    private val MJPEG_URLS = listOf(
        ":8192/", ":8080/?action=stream", "/?action=stream", ":8081/", "/mjpeg", "/live", ":8080/", "/video",
    )

    fun gateways(ctx: Context): List<String> {
        val out = LinkedHashSet<String>()
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            @Suppress("DEPRECATION")
            val nets = cm.allNetworks
            for (n in nets) {
                val lp = cm.getLinkProperties(n) ?: continue
                for (r in lp.routes) {
                    val g = r.gateway
                    if (g is Inet4Address && !g.isAnyLocalAddress) g.hostAddress?.let { out.add(it) }
                }
            }
        } catch (_: Exception) { }
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val g = wm.dhcpInfo?.gateway ?: 0
            if (g != 0) out.add("${g and 0xFF}.${(g shr 8) and 0xFF}.${(g shr 16) and 0xFF}.${(g shr 24) and 0xFF}")
        } catch (_: Exception) { }
        return out.toList()
    }

    fun scan(ctx: Context, wake: Boolean, progress: (String) -> Unit): List<Found> {
        val found = ArrayList<Found>()
        val hosts = LinkedHashSet<String>().apply { addAll(gateways(ctx)); addAll(HOSTS) }
        for (host in hosts) {
            progress("Checking $host…")
            val p554 = open(host, 554)
            val p8554 = open(host, 8554)
            val p80 = open(host, 80)
            val p8192 = open(host, 8192)
            val p8080 = open(host, 8080)
            if (!p554 && !p8554 && !p80 && !p8192 && !p8080) continue

            if (wake && p80) {
                // Novatek: start live view (harmless on other firmware; ignored if unsupported).
                httpGet("http://$host/?custom=1&cmd=2015&par=1", 1500)
            }
            for (port in listOf(554, 8554)) {
                if ((port == 554 && !p554) || (port == 8554 && !p8554)) continue
                var hits = 0
                for (path in RTSP_PATHS) {
                    progress("RTSP $host:$port$path")
                    val code = rtspDescribe(host, port, path)
                    val url = "rtsp://$host" + (if (port == 554) "" else ":$port") + (if (path.isEmpty()) "/" else path)
                    if (code == 200) { found.add(Found(url, "rtsp", "video stream")); hits++ }
                    else if (code == 401) { found.add(Found(url, "rtsp", "needs login")); hits++ }
                    if (hits >= 2) break
                }
            }
            for (suffix in MJPEG_URLS) {
                val url = "http://$host$suffix"
                if (suffix.startsWith(":8192") && !p8192) continue
                if (suffix.startsWith(":8080") && !p8080) continue
                if (!suffix.startsWith(":") && !p80) continue
                if (suffix.startsWith(":8081") && !open(host, 8081)) continue
                progress("HTTP $url")
                if (isMjpeg(url)) found.add(Found(url, "mjpeg", "MJPEG preview"))
            }
            if (found.isNotEmpty()) break
        }
        return found
    }

    private fun open(host: String, port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), 500); true }
    } catch (_: Exception) { false }

    /** Returns the RTSP status code for DESCRIBE, or -1. 200 only counts if the SDP has video. */
    private fun rtspDescribe(host: String, port: Int, path: String): Int = try {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), 800)
            s.soTimeout = 1500
            val uri = "rtsp://$host:$port" + (if (path.isEmpty()) "/" else path)
            val req = "DESCRIBE $uri RTSP/1.0\r\nCSeq: 2\r\nAccept: application/sdp\r\nUser-Agent: FA5Vision\r\n\r\n"
            s.getOutputStream().write(req.toByteArray())
            s.getOutputStream().flush()
            val buf = ByteArray(4096)
            val sb = StringBuilder()
            val inp = s.getInputStream()
            val deadline = System.currentTimeMillis() + 1500
            while (System.currentTimeMillis() < deadline && sb.length < 4096) {
                val n = try { inp.read(buf) } catch (_: Exception) { -1 }
                if (n <= 0) break
                sb.append(String(buf, 0, n, Charsets.ISO_8859_1))
                if (sb.contains("m=video") || (sb.startsWith("RTSP/1.0") && !sb.startsWith("RTSP/1.0 200") && sb.contains("\r\n\r\n"))) break
            }
            val txt = sb.toString()
            val code = txt.substringAfter("RTSP/1.0 ", "").take(3).toIntOrNull() ?: -1
            if (code == 200 && !txt.contains("m=video")) -1 else code
        }
    } catch (_: Exception) { -1 }

    private fun isMjpeg(url: String): Boolean = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 800; c.readTimeout = 1500
        try {
            val code = c.responseCode
            val ct = c.contentType ?: ""
            code == 200 && (ct.contains("multipart", true) || ct.contains("image/jpeg", true) || ct.contains("x-mixed-replace", true))
        } finally { c.disconnect() }
    } catch (_: Exception) { false }

    fun httpGet(url: String, timeout: Int): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeout; c.readTimeout = timeout
        try { c.inputStream.use { String(it.readBytes()) } } finally { c.disconnect() }
    } catch (_: Exception) { null }
}
