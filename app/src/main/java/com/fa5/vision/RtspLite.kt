package com.fa5.vision

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Base64

/** Rolling log of what the camera said, shown on the Stream debug screen. */
object StreamDebug {
    private val lines = ArrayDeque<String>()
    private val t0 = System.currentTimeMillis()
    fun add(s: String) {
        val t = (System.currentTimeMillis() - t0) / 100 / 10.0
        synchronized(lines) {
            for (l in s.lines()) {
                lines.addLast("[%6.1f] %s".format(t, l.take(300)))
                while (lines.size > 220) lines.removeFirst()
            }
        }
    }
    fun dump(): String = synchronized(lines) { lines.joinToString("\n") }
    fun clear() = synchronized(lines) { lines.clear() }
}

/** Receives depacketized video NAL units (no start codes). */
interface RtspSink {
    /** codec = "H264" or "H265"; params = VPS/SPS/PPS from the SDP (may be empty). */
    fun onSetup(codec: String, params: List<ByteArray>)
    fun onNal(nal: ByteArray, rtpTs: Long)
    /** All NALs for this timestamp have arrived (marker bit or timestamp change). */
    fun onAccessUnitEnd(rtpTs: Long)
}

/**
 * Small, forgiving RTSP client for dashcams. Handles: missing/odd OPTIONS replies, missing
 * sprop-parameter-sets (SPS/PPS only in-band), relative/absolute/'*' control URLs, TCP-interleaved
 * or UDP transport, STAP-A/FU-A (H.264) and AP/FU (H.265), keepalives. Every step is logged.
 */
class RtspLite(private val url: String, private val sink: RtspSink, private val log: (String) -> Unit) {
    class Resp(val code: Int, val status: String, val headers: Map<String, String>, val body: String)

    private var sock: Socket? = null
    private lateinit var input: BufferedInputStream
    private lateinit var out: OutputStream
    private val outLock = Any()
    private var cseq = 1
    private var session: String? = null
    private var udp: DatagramSocket? = null
    @Volatile private var stopped = false
    private var playUrl = url

    var codec = ""
        private set
    private var payloadType = -1
    @Volatile var bytesIn = 0L
        private set
    @Volatile var packetsIn = 0L
        private set
    var usedTcp = true
        private set

    // depacketizer state
    private val fu = ByteArrayOutputStream(1 shl 17)
    private var fuActive = false
    private var lastSeq = -1
    private var lastTs = -1L
    private var auOpen = false
    private val seenTypes = LinkedHashSet<Int>()

    fun stop() {
        stopped = true
        try { if (session != null) sendOnly("TEARDOWN", playUrl, emptyMap()) } catch (_: Exception) { }
        try { udp?.close() } catch (_: Exception) { }
        try { sock?.close() } catch (_: Exception) { }
    }

    /**
     * Connects, negotiates and then blocks reading video until [stop] or the stream dies.
     * @throws IOException with a human-readable reason.
     */
    fun play(preferTcp: Boolean, allowUdp: Boolean) {
        val u = URI(url)
        val host = u.host ?: throw IOException("Bad URL: $url")
        val port = if (u.port > 0) u.port else 554
        log("Connecting to $host:$port …")
        val s = Socket()
        sock = s
        s.connect(InetSocketAddress(host, port), 4000)
        s.soTimeout = 8000
        s.tcpNoDelay = true
        input = BufferedInputStream(s.getInputStream(), 1 shl 16)
        out = s.getOutputStream()

        val opt = try { request("OPTIONS", url, emptyMap()) } catch (e: SocketTimeoutException) { null }
        if (opt != null) opt.headers["public"]?.let { log("  Public: $it") }

        val d = request("DESCRIBE", url, mapOf("Accept" to "application/sdp"))
        if (d.code == 401) throw IOException("Camera wants a login (401 on DESCRIBE)")
        if (d.code != 200) throw IOException("DESCRIBE refused: ${d.status}")
        log("SDP:\n" + d.body.trim())
        val base = (d.headers["content-base"] ?: d.headers["content-location"] ?: url).trim()
        val sdp = parseSdp(d.body)
        if (sdp.pt < 0) throw IOException("Camera's stream has no video track")
        codec = sdp.codec
        payloadType = sdp.pt
        log("Video: payload ${sdp.pt}, codec ${sdp.codec.ifEmpty { "?" }}, ${sdp.params.size} parameter sets in SDP")
        if (codec != "H264" && codec != "H265") {
            throw IOException("Unsupported video codec '${sdp.codec}' (payload ${sdp.pt}) — try the MJPEG URL instead")
        }
        sink.onSetup(codec, sdp.params)

        val trackUrl = resolve(base, sdp.control)
        playUrl = resolve(base, sdp.sessionControl)
        var tcp = preferTcp || !allowUdp
        var setup: Resp? = null
        var rtpPort = 0
        if (tcp) {
            setup = request("SETUP", trackUrl, mapOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1"))
            if (setup.code != 200) {
                if (!allowUdp) throw IOException("SETUP (TCP) refused: ${setup.status}")
                log("TCP refused (${setup.code}) — trying UDP")
                tcp = false
            }
        }
        if (!tcp) {
            val ds = openUdpPair()
            udp = ds
            rtpPort = ds.localPort
            setup = request("SETUP", trackUrl, mapOf("Transport" to "RTP/AVP;unicast;client_port=$rtpPort-${rtpPort + 1}"))
            if (setup.code != 200) throw IOException("SETUP (UDP) refused: ${setup.status}")
        }
        usedTcp = tcp
        session = setup!!.headers["session"]?.substringBefore(';')?.trim()
        log("  Transport: ${setup.headers["transport"] ?: "?"}   Session: ${session ?: "none"}")

        val pl = request("PLAY", playUrl, mapOf("Range" to "npt=0.000-"))
        if (pl.code != 200) {
            if (playUrl != trackUrl) {
                log("PLAY on $playUrl refused — retrying on track URL")
                val pl2 = request("PLAY", trackUrl, mapOf("Range" to "npt=0.000-"))
                if (pl2.code != 200) throw IOException("PLAY refused: ${pl2.status}")
                playUrl = trackUrl
            } else throw IOException("PLAY refused: ${pl.status}")
        }
        log("Playing over ${if (tcp) "TCP" else "UDP :$rtpPort"} — waiting for video …")
        if (tcp) readInterleaved() else readUdp()
    }

    // ------------------------------------------------------------------ RTSP text

    private fun header(method: String, uri: String, extra: Map<String, String>): String {
        val sb = StringBuilder()
        sb.append(method).append(' ').append(uri).append(" RTSP/1.0\r\n")
        sb.append("CSeq: ").append(cseq++).append("\r\n")
        sb.append("User-Agent: FA5Vision\r\n")
        session?.let { sb.append("Session: ").append(it).append("\r\n") }
        for ((k, v) in extra) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        return sb.toString()
    }

    private fun sendOnly(method: String, uri: String, extra: Map<String, String>) {
        synchronized(outLock) {
            out.write(header(method, uri, extra).toByteArray(Charsets.ISO_8859_1))
            out.flush()
        }
    }

    private fun request(method: String, uri: String, extra: Map<String, String>): Resp {
        log("→ $method $uri")
        sendOnly(method, uri, extra)
        val r = readResponse()
        log("← ${r.status}")
        return r
    }

    private fun readLine(): String {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) throw EOFException("Camera closed the connection")
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 8192) throw IOException("Garbage from camera")
        }
        return sb.toString()
    }

    private fun readResponse(): Resp {
        // Skip any interleaved binary frames that arrive ahead of the reply.
        while (true) {
            input.mark(4)
            val b = input.read()
            if (b < 0) throw EOFException("Camera closed the connection")
            if (b == '$'.code) {
                input.read()
                val len = (input.read() shl 8) or input.read()
                skipFully(len)
                continue
            }
            input.reset()
            break
        }
        var status = readLine()
        while (status.isBlank()) status = readLine()
        if (!status.startsWith("RTSP/")) throw IOException("Not an RTSP reply: ${status.take(60)}")
        val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
        val headers = HashMap<String, String>()
        while (true) {
            val l = readLine()
            if (l.isEmpty()) break
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val n = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (n > 0) String(readFully(n), Charsets.ISO_8859_1) else ""
        return Resp(code, status, headers, body)
    }

    private fun readFully(n: Int): ByteArray {
        val b = ByteArray(n)
        var o = 0
        while (o < n) {
            val r = input.read(b, o, n - o)
            if (r < 0) throw EOFException("Camera closed the connection")
            o += r
        }
        return b
    }

    private fun skipFully(n: Int) {
        var left = n.toLong()
        while (left > 0) {
            val s = input.skip(left)
            if (s <= 0) { if (input.read() < 0) throw EOFException("Camera closed the connection"); left-- } else left -= s
        }
    }

    // ------------------------------------------------------------------ SDP

    private class Sdp(val pt: Int, val codec: String, val control: String?, val sessionControl: String?, val params: List<ByteArray>)

    private fun parseSdp(body: String): Sdp {
        var inVideo = false
        var sawMedia = false
        var pt = -1
        var codec = ""
        var control: String? = null
        var sessionControl: String? = null
        val params = ArrayList<ByteArray>()
        for (raw in body.lines()) {
            val l = raw.trim()
            if (l.startsWith("m=")) {
                sawMedia = true
                inVideo = l.startsWith("m=video") && pt < 0
                if (inVideo) pt = l.split(' ').getOrNull(3)?.toIntOrNull() ?: -1
                continue
            }
            if (!sawMedia) {
                if (l.startsWith("a=control:")) sessionControl = l.substringAfter("a=control:").trim()
                continue
            }
            if (!inVideo) continue
            when {
                l.startsWith("a=rtpmap:") -> {
                    val name = l.substringAfter(' ').substringBefore('/').trim().uppercase()
                    codec = when (name) { "H264", "AVC" -> "H264"; "H265", "HEVC" -> "H265"; else -> name }
                }
                l.startsWith("a=control:") -> control = l.substringAfter("a=control:").trim()
                l.startsWith("a=fmtp:") -> {
                    for (kv in l.substringAfter(' ').split(';')) {
                        val k = kv.substringBefore('=').trim().lowercase()
                        val v = kv.substringAfter('=', "").trim()
                        if (k == "sprop-parameter-sets" || k == "sprop-vps" || k == "sprop-sps" || k == "sprop-pps") {
                            for (part in v.split(',')) {
                                try { if (part.isNotBlank()) params.add(Base64.getDecoder().decode(part.trim())) } catch (_: Exception) { }
                            }
                        }
                    }
                }
            }
        }
        if (codec.isEmpty() && pt in 96..127) codec = "H264" // no rtpmap: dashcams are almost always H.264
        if (codec.isEmpty() && pt == 26) codec = "JPEG"
        return Sdp(pt, codec, control, sessionControl, params)
    }

    private fun resolve(base: String, ctl: String?): String = when {
        ctl == null || ctl.isEmpty() || ctl == "*" -> base
        ctl.startsWith("rtsp://", true) -> ctl
        else -> base.trimEnd('/') + "/" + ctl.trimStart('/')
    }

    // ------------------------------------------------------------------ transport

    private fun openUdpPair(): DatagramSocket {
        for (i in 0 until 20) {
            val p = 50000 + 2 * ((System.nanoTime() / 1000 % 5000).toInt() + i)
            try {
                val ds = DatagramSocket(p)
                try { DatagramSocket(p + 1).close() } catch (_: Exception) { }
                ds.soTimeout = 8000
                ds.receiveBufferSize = 1 shl 20
                return ds
            } catch (_: Exception) { }
        }
        throw IOException("No free UDP port")
    }

    private var lastKeepAlive = System.currentTimeMillis()

    private fun keepAlive(readReply: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastKeepAlive < 20_000) return
        lastKeepAlive = now
        try {
            if (readReply) request("OPTIONS", playUrl, emptyMap()) else sendOnly("OPTIONS", playUrl, emptyMap())
        } catch (e: Exception) { log("keepalive failed: ${e.message}") }
    }

    private fun readInterleaved() {
        val buf = ByteArray(65536)
        while (!stopped) {
            val b = try { input.read() } catch (e: SocketTimeoutException) {
                throw IOException("No video from the camera for 8 s (after PLAY)")
            }
            if (b < 0) throw EOFException("Camera closed the connection")
            when (b) {
                '$'.code -> {
                    val ch = input.read()
                    val len = (input.read() shl 8) or input.read()
                    if (len <= 0) continue
                    var o = 0
                    while (o < len) {
                        val r = input.read(buf, o, len - o)
                        if (r < 0) throw EOFException("Camera closed the connection")
                        o += r
                    }
                    bytesIn += len
                    if (ch == 0) onRtp(buf, len)
                }
                'R'.code -> {
                    // an RTSP reply (keepalive) mixed into the stream: consume it
                    val line = "R" + readLine()
                    var n = 0
                    while (true) {
                        val l = readLine()
                        if (l.isEmpty()) break
                        if (l.lowercase().startsWith("content-length:")) n = l.substringAfter(':').trim().toIntOrNull() ?: 0
                    }
                    if (n > 0) skipFully(n)
                    if (!line.contains(" 200")) log("← $line")
                }
                else -> { /* resync: skip stray byte */ }
            }
            keepAlive(false)
        }
    }

    private fun readUdp() {
        val ds = udp ?: throw IOException("UDP socket missing")
        val buf = ByteArray(65536)
        val pkt = DatagramPacket(buf, buf.size)
        while (!stopped) {
            try {
                ds.receive(pkt)
            } catch (e: SocketTimeoutException) {
                throw IOException("No video from the camera for 8 s over UDP")
            }
            bytesIn += pkt.length
            onRtp(buf, pkt.length)
            keepAlive(true)
        }
    }

    // ------------------------------------------------------------------ RTP → NAL

    private fun onRtp(b: ByteArray, len: Int) {
        if (len < 12) return
        val b0 = b[0].toInt() and 0xFF
        if ((b0 shr 6) != 2) return
        val padding = (b0 shr 5) and 1
        val ext = (b0 shr 4) and 1
        val cc = b0 and 0x0F
        val b1 = b[1].toInt() and 0xFF
        val marker = (b1 shr 7) and 1
        val pt = b1 and 0x7F
        if (payloadType >= 0 && pt != payloadType) return
        val seq = ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
        val ts = ((b[4].toLong() and 0xFF) shl 24) or ((b[5].toLong() and 0xFF) shl 16) or
            ((b[6].toLong() and 0xFF) shl 8) or (b[7].toLong() and 0xFF)
        var off = 12 + 4 * cc
        if (ext == 1) {
            if (off + 4 > len) return
            val extLen = ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
            off += 4 + 4 * extLen
        }
        var end = len
        if (padding == 1) end -= (b[len - 1].toInt() and 0xFF)
        if (off >= end) return
        packetsIn++
        if (packetsIn == 1L) log("First RTP packet: pt $pt, ${len} bytes")

        if (lastSeq >= 0 && ((lastSeq + 1) and 0xFFFF) != seq) fuActive = false // lost packets: drop partial NAL
        lastSeq = seq
        if (lastTs >= 0 && ts != lastTs && auOpen) { sink.onAccessUnitEnd(lastTs); auOpen = false }
        lastTs = ts

        if (codec == "H265") depacketizeH265(b, off, end, ts) else depacketizeH264(b, off, end, ts)
        if (marker == 1 && auOpen) { sink.onAccessUnitEnd(ts); auOpen = false }
    }

    private fun emit(nal: ByteArray, ts: Long) {
        if (nal.isEmpty()) return
        val t = if (codec == "H265") (nal[0].toInt() shr 1) and 0x3F else nal[0].toInt() and 0x1F
        if (seenTypes.size < 12 && seenTypes.add(t)) log("NAL types so far: ${seenTypes.joinToString(" ")}")
        auOpen = true
        sink.onNal(nal, ts)
    }

    private fun depacketizeH264(b: ByteArray, off: Int, end: Int, ts: Long) {
        val t = b[off].toInt() and 0x1F
        when {
            t in 1..23 -> emit(b.copyOfRange(off, end), ts)
            t == 24 -> { // STAP-A
                var i = off + 1
                while (i + 2 <= end) {
                    val n = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
                    i += 2
                    if (n <= 0 || i + n > end) break
                    emit(b.copyOfRange(i, i + n), ts)
                    i += n
                }
            }
            t == 28 -> { // FU-A
                if (end - off < 2) return
                val fh = b[off + 1].toInt() and 0xFF
                if (fh and 0x80 != 0) {
                    fu.reset()
                    fu.write((b[off].toInt() and 0xE0) or (fh and 0x1F))
                    fuActive = true
                }
                if (!fuActive) return
                fu.write(b, off + 2, end - off - 2)
                if (fh and 0x40 != 0) { emit(fu.toByteArray(), ts); fuActive = false }
            }
        }
    }

    private fun depacketizeH265(b: ByteArray, off: Int, end: Int, ts: Long) {
        if (end - off < 2) return
        val t = (b[off].toInt() shr 1) and 0x3F
        when {
            t == 48 -> { // aggregation packet
                var i = off + 2
                while (i + 2 <= end) {
                    val n = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
                    i += 2
                    if (n <= 0 || i + n > end) break
                    emit(b.copyOfRange(i, i + n), ts)
                    i += n
                }
            }
            t == 49 -> { // fragmentation unit
                if (end - off < 3) return
                val fh = b[off + 2].toInt() and 0xFF
                if (fh and 0x80 != 0) {
                    fu.reset()
                    fu.write((b[off].toInt() and 0x81) or ((fh and 0x3F) shl 1))
                    fu.write(b[off + 1].toInt() and 0xFF)
                    fuActive = true
                }
                if (!fuActive) return
                fu.write(b, off + 3, end - off - 3)
                if (fh and 0x40 != 0) { emit(fu.toByteArray(), ts); fuActive = false }
            }
            t < 48 -> emit(b.copyOfRange(off, end), ts)
        }
    }
}
