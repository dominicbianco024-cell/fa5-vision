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
    /** [cmd]: HTTP command to send first (e.g. Novatek PIP style) so this stream shows a given camera. */
    class Found(val url: String, val kind: String, val note: String, val cmd: String = "")

    /** Set when the cam answers like a Novatek (single stream; live view switched with cmd 3028). */
    @Volatile var novatekHost: String? = null
    @Volatile var novatekCmds: Set<Int> = emptySet()

    private val HOSTS = listOf(
        "192.168.1.254", "192.168.0.1", "192.168.169.1", "192.168.42.1", "192.168.1.1",
        "192.168.25.1", "192.168.10.1", "192.168.100.1", "192.168.8.1", "192.168.43.1",
    )
    /** Includes per-channel guesses so multi-camera units (front/rear/cabin) show up as separate streams. */
    private val RTSP_PATHS = listOf(
        "", "/", "/xxxx.mov", "/xxx.mov", "/live", "/live/main", "/live/sub", "/livestream/11", "/livestream/12",
        "/livestream/13", "/live/ch00_0", "/live/ch01_0", "/live/ch02_0", "/live/ch0", "/live/ch1", "/live/ch2",
        "/ch0", "/ch1", "/ch2", "/ch3", "/cam0", "/cam1", "/cam2", "/front", "/rear", "/back", "/inside",
        "/stream0", "/stream1", "/stream2", "/live0", "/live1", "/live2", "/0", "/1", "/2", "/av0_0", "/av1_0",
        "/av2_0", "/11", "/12", "/13", "/21", "/H264", "/h264", "/live.sdp", "/video", "/video0", "/video1",
        "/video2", "/main", "/sub", "/tcp/av0_0", "/user=admin&password=&channel=1&stream=0.sdp",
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
        StreamDebug.add("=== Stream scan. Gateways: ${gateways(ctx).joinToString()}")
        novatekHost = null
        novatekCmds = emptySet()
        for (host in hosts) {
            progress("Checking $host…")
            val ports = listOf(554, 8554, 80, 8192, 8080, 8081, 3333, 6035, 7777, 9001)
            val openPorts = ports.filter { open(host, it) }
            if (openPorts.isEmpty()) continue
            StreamDebug.add("$host open ports: ${openPorts.joinToString()}")

            if (80 in openPorts) probeHttpApis(host)
            if (wake && 80 in openPorts) {
                // Novatek: start live view (harmless on other firmware; ignored if unsupported).
                httpGet("http://$host/?custom=1&cmd=2015&par=1", 1500)
            }
            val seenSdp = HashSet<String>()
            for (port in listOf(554, 8554)) {
                if (port !in openPorts) continue
                var hits = 0
                var silent = 0
                for (path in RTSP_PATHS) {
                    progress("RTSP $host:$port$path")
                    val t0 = System.currentTimeMillis()
                    val r = rtspDescribe(host, port, path)
                    if (r.first == -1 && System.currentTimeMillis() - t0 > 900) silent++ else silent = 0
                    if (silent >= 5) { StreamDebug.add("$host:$port stopped answering — moving on"); break }
                    val url = "rtsp://$host" + (if (port == 554) "" else ":$port") + (if (path.isEmpty()) "/" else path)
                    if (r.first == 200) {
                        val key = sdpKey(r.second)
                        if (seenSdp.add(key)) {
                            found.add(Found(url, "rtsp", "video stream"))
                            StreamDebug.add("FOUND $url\n" + r.second.trim())
                            if (r.second.contains("Nvt", ignoreCase = true)) novatekHost = host
                            hits++
                        }
                    } else if (r.first == 401) {
                        found.add(Found(url, "rtsp", "needs login")); hits++
                        StreamDebug.add("401 login required: $url")
                    }
                    if (hits >= 6) break
                }
            }
            for (suffix in MJPEG_URLS) {
                val url = "http://$host$suffix"
                val p = when {
                    suffix.startsWith(":8192") -> 8192
                    suffix.startsWith(":8080") -> 8080
                    suffix.startsWith(":8081") -> 8081
                    else -> 80
                }
                if (p !in openPorts) continue
                progress("HTTP $url")
                if (isMjpeg(url)) { found.add(Found(url, "mjpeg", "MJPEG preview")); StreamDebug.add("FOUND MJPEG $url") }
            }
            if (found.isNotEmpty()) break
        }
        StreamDebug.add("Scan done: ${found.size} stream(s)")
        return found
    }

    /** SDP minus the parts that change per request, so duplicate paths to the same stream collapse. */
    private fun sdpKey(sdp: String): String = sdp.lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("o=") && !it.startsWith("a=control") && !it.startsWith("s=") && !it.startsWith("t=") }
        .joinToString("|")

    /** Logs what the camera's web API says about itself (Novatek, HiSilicon…) for the debug screen. */
    private fun probeHttpApis(host: String) {
        val probes = listOf(
            "Novatek firmware" to "http://$host/?custom=1&cmd=3012",
            "Novatek commands" to "http://$host/?custom=1&cmd=3002",
            "Novatek status" to "http://$host/?custom=1&cmd=3014",
            "Novatek live URL" to "http://$host/?custom=1&cmd=2019",
            "HiSilicon attr" to "http://$host/cgi-bin/hisnet/getdeviceattr.cgi",
            "Web root" to "http://$host/",
        )
        for ((name, u) in probes) {
            val r = httpGet(u, 1500) ?: continue
            if (name == "Novatek commands") {
                val cmds = Regex("<Cmd>\\s*(\\d+)\\s*</Cmd>").findAll(r).mapNotNull { it.groupValues[1].toIntOrNull() }.toSet()
                if (cmds.isNotEmpty()) {
                    novatekCmds = cmds
                    novatekHost = host
                    StreamDebug.add("Novatek: ${cmds.size} commands" + if (3028 in cmds) " (has 3028 PIP style = camera switch)" else " (no 3028)")
                }
            }
            val txt = r.replace(Regex("\\s+"), " ").take(700)
            if (txt.isNotBlank()) StreamDebug.add("$name: $txt")
        }
    }

    private fun open(host: String, port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), 500); true }
    } catch (_: Exception) { false }

    /** Returns (RTSP status code or -1, SDP body). 200 only counts if the SDP has video. */
    private fun rtspDescribe(host: String, port: Int, path: String): Pair<Int, String> = try {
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
            while (System.currentTimeMillis() < deadline && sb.length < 8192) {
                val n = try { inp.read(buf) } catch (_: Exception) { -1 }
                if (n <= 0) break
                sb.append(String(buf, 0, n, Charsets.ISO_8859_1))
                val hdrEnd = sb.indexOf("\r\n\r\n")
                if (hdrEnd < 0) continue
                val head = sb.substring(0, hdrEnd)
                if (!head.startsWith("RTSP/1.0 200")) break
                val cl = Regex("(?i)content-length:\\s*(\\d+)").find(head)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                if (sb.length - hdrEnd - 4 >= cl) break
            }
            val txt = sb.toString()
            val code = txt.substringAfter("RTSP/1.0 ", "").take(3).toIntOrNull() ?: -1
            val body = txt.substringAfter("\r\n\r\n", "")
            if (code == 200 && !txt.contains("m=video")) Pair(-1, "") else Pair(code, body)
        }
    } catch (_: Exception) { Pair(-1, "") }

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
