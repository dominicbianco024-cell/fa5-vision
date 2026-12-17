package com.redline.hu.obd

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException

/** Talks to an ELM327 over TCP: one command in, text up to the '>' prompt out. */
class ElmLink(private val sock: Socket) {
    private val ins: InputStream = sock.getInputStream()
    private val out: OutputStream = sock.getOutputStream()
    private val buf = ByteArray(512)
    var lastLatencyMs = 0L; private set
    var log: ((String) -> Unit)? = null

    init { sock.soTimeout = 60; sock.tcpNoDelay = true }

    @Throws(IOException::class)
    fun cmd(c: String, timeoutMs: Long = 1500): String {
        drain()
        val t0 = System.nanoTime()
        out.write((c + "\r").toByteArray(Charsets.US_ASCII)); out.flush()
        val sb = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val n = try { ins.read(buf) } catch (e: SocketTimeoutException) { 0 }
            if (n < 0) throw IOException("adapter closed the connection")
            var prompt = false
            for (i in 0 until n) {
                val ch = (buf[i].toInt() and 0xFF).toChar()
                if (ch == '>') prompt = true else if (ch != '\u0000') sb.append(ch)
            }
            if (prompt) break
            if (System.currentTimeMillis() > deadline) {
                log?.invoke("timeout on $c after ${timeoutMs}ms: ${sb.toString().trim()}")
                break
            }
        }
        lastLatencyMs = (System.nanoTime() - t0) / 1_000_000
        var s = sb.toString().replace("\r\n", "\r").replace('\n', '\r').trim()
        // If echo is still on, the first line is our own command.
        val first = s.substringBefore('\r').trim()
        if (first.equals(c, ignoreCase = true)) s = s.substringAfter('\r', "").trim()
        log?.invoke("$c -> ${s.replace('\r', '|')}  (${lastLatencyMs}ms)")
        return s
    }

    private fun drain() {
        try {
            while (ins.available() > 0) { if (ins.read(buf, 0, minOf(buf.size, ins.available())) <= 0) break }
        } catch (_: IOException) { }
    }

    fun close() { try { sock.close() } catch (_: Exception) { } }
}

/** Pure parsing helpers, unit tested on the JVM. */
object ElmParse {
    /** Data bytes per mode-01 PID. Anything not here can't be packed into a multi-PID reply. */
    val PID_LEN: Map<Int, Int> = mapOf(
        0x00 to 4, 0x01 to 4, 0x03 to 2, 0x04 to 1, 0x05 to 1, 0x06 to 1, 0x07 to 1, 0x08 to 1, 0x09 to 1,
        0x0A to 1, 0x0B to 1, 0x0C to 2, 0x0D to 1, 0x0E to 1, 0x0F to 1, 0x10 to 2, 0x11 to 1,
        0x13 to 1, 0x14 to 2, 0x15 to 2, 0x1C to 1, 0x1F to 2, 0x20 to 4, 0x21 to 2, 0x2F to 1,
        0x30 to 1, 0x31 to 2, 0x33 to 1, 0x3C to 2, 0x40 to 4, 0x42 to 2, 0x43 to 2, 0x44 to 2,
        0x45 to 1, 0x46 to 1, 0x47 to 1, 0x49 to 1, 0x4A to 1, 0x4C to 1, 0x4E to 2, 0x5C to 1,
        0x60 to 4, 0x80 to 4, 0x87 to 5,
    )

    private val ERRORS = listOf("NO DATA", "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "BUS INIT", "STOPPED",
        "ERROR", "?", "FB ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET", "ACT ALERT")

    fun isNoData(s: String) = s.contains("NO DATA")
    fun isNoEcu(s: String) = s.contains("UNABLE TO CONNECT") || s.contains("CAN ERROR") ||
        s.contains("BUS ERROR") || s.contains("BUS INIT: ...ERROR")

    private fun isHex(s: String) = s.isNotEmpty() && s.all { it in '0'..'9' || it in 'A'..'F' }

    private fun hexBytes(s: String): IntArray {
        val n = s.length / 2
        return IntArray(n) { Integer.parseInt(s.substring(it * 2, it * 2 + 2), 16) }
    }

    /**
     * Splits an ELM reply into whole messages (headers off). Handles plain single frames and
     * CAN multi-frame replies ("00D" byte count, then "0:..", "1:.." lines).
     */
    fun messages(resp: String): List<IntArray> {
        val lines = resp.uppercase().split('\r', '\n')
            .map { it.replace(" ", "").trim() }
            .filter { it.isNotEmpty() && !it.startsWith("SEARCHING") && ERRORS.none { e -> it == e } }
        val out = ArrayList<IntArray>()
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            if (l.length == 3 && isHex(l)) {
                val count = Integer.parseInt(l, 16)
                val sb = StringBuilder(); i++
                while (i < lines.size && lines[i].length >= 2 && lines[i][1] == ':' ) {
                    sb.append(lines[i].substring(2)); i++
                }
                val hex = sb.toString().filter { it in '0'..'9' || it in 'A'..'F' }
                val bytes = hexBytes(hex.substring(0, hex.length - hex.length % 2))
                out.add(if (bytes.size > count) bytes.copyOf(count) else bytes)
                continue
            }
            if (l.length >= 2 && l[1] == ':' && isHex(l.substring(2))) {
                // Frame lines without a count line: glue them together.
                val sb = StringBuilder()
                while (i < lines.size && lines[i].length >= 2 && lines[i][1] == ':') { sb.append(lines[i].substring(2)); i++ }
                val hex = sb.toString()
                out.add(hexBytes(hex.substring(0, hex.length - hex.length % 2)))
                continue
            }
            if (l.length % 2 == 0 && isHex(l)) out.add(hexBytes(l))
            i++
        }
        return out
    }

    /** Mode 01 reply -> PID -> data bytes. Works for single and multi-PID requests. */
    fun mode01(resp: String): Map<Int, IntArray> {
        val res = HashMap<Int, IntArray>()
        for (m in messages(resp)) {
            if (m.isEmpty() || m[0] != 0x41) continue
            var idx = 1
            while (idx < m.size) {
                val pid = m[idx]
                val len = PID_LEN[pid] ?: break
                if (idx + 1 + len > m.size) break
                res[pid] = m.copyOfRange(idx + 1, idx + 1 + len)
                idx += 1 + len
            }
        }
        return res
    }

    /** Supported-PID bitmap (from 0100/0120/...) -> set of PIDs. */
    fun supported(base: Int, data: IntArray): Set<Int> {
        val s = HashSet<Int>()
        for (b in 0 until 4) for (bit in 0 until 8)
            if (data[b] and (0x80 shr bit) != 0) s.add(base + b * 8 + bit + 1)
        return s
    }

    /** Mode 03/07/0A reply -> list of codes like "P0420". */
    fun dtcs(resp: String, mode: Int, can: Boolean): List<String> {
        val respByte = mode + 0x40
        val codes = LinkedHashSet<String>()
        for (m in messages(resp)) {
            if (m.isEmpty() || m[0] != respByte) continue
            var idx = if (can) 2 else 1          // CAN replies carry a count byte first
            if (can && m.size >= 2 && (m.size - 2) % 2 != 0) idx = 1
            while (idx + 1 < m.size) {
                val a = m[idx]; val b = m[idx + 1]
                if (a != 0 || b != 0) codes.add(decodeDtc(a, b))
                idx += 2
            }
        }
        return codes.toList()
    }

    fun decodeDtc(a: Int, b: Int): String {
        val sys = "PCBU"[(a shr 6) and 3]
        return sys + ((a shr 4) and 3).toString() + Integer.toHexString(a and 0xF).uppercase() +
            Integer.toHexString((b shr 4) and 0xF).uppercase() + Integer.toHexString(b and 0xF).uppercase()
    }

    fun volts(resp: String): Float? =
        Regex("(\\d{1,2}\\.\\d)\\s*V?").find(resp)?.groupValues?.get(1)?.toFloatOrNull()
}
