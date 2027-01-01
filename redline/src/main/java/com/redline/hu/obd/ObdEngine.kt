package com.redline.hu.obd

import com.redline.hu.core.Dtc
import com.redline.hu.core.Live
import com.redline.hu.core.Monitor
import com.redline.hu.core.Sig
import java.io.IOException
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue

enum class LinkState { OFF, WIFI, CONNECTING, INIT, NO_ECU, LIVE }

/**
 * Polls the car through a Wi-Fi ELM327. Fast PIDs (rpm, speed, throttle, MAP, load) every
 * cycle, the rest round-robin. Uses multi-PID requests on CAN when the ECU allows it.
 */
class ObdEngine(
    private val live: Live,
    private val connect: () -> Socket,
    private val onSample: (now: Long) -> Unit = {},
    private val onState: (LinkState, String) -> Unit = { _, _ -> },
) {
    @Volatile var state = LinkState.OFF; private set
    @Volatile var detail = ""; private set
    @Volatile var hz = 0f; private set
    @Volatile var adapter = ""; private set
    @Volatile var protocol = ""; private set
    @Volatile var multi = false; private set
    var log: ((String) -> Unit)? = null
    /** Engine sounds need revs as often as the adapter can manage: small replies, rpm in every one. */
    @Volatile var fastRpm = false

    private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var link: ElmLink? = null
    private val jobs = ConcurrentLinkedQueue<String>()   // "CODES", "CLEAR"

    fun start() {
        if (running) return
        running = true
        thread = Thread({ runLoop() }, "obd").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        link?.close()
        thread?.interrupt()
        thread = null
        set(LinkState.OFF, "")
    }

    fun readCodes() { jobs.add("CODES") }
    fun clearCodes() { jobs.add("CLEAR") }

    private fun set(s: LinkState, d: String) {
        state = s; detail = d; onState(s, d)
    }

    private fun runLoop() {
        var backoff = 800L
        while (running) {
            try {
                set(LinkState.CONNECTING, "")
                val sock = connect()
                val l = ElmLink(sock); l.log = log
                link = l
                set(LinkState.INIT, "talking to adapter")
                session(l)
                backoff = 800L
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                if (!running) break
                set(LinkState.CONNECTING, e.message ?: e.javaClass.simpleName)
                log?.invoke("link error: $e")
            } finally {
                link?.close(); link = null; hz = 0f
            }
            try { Thread.sleep(backoff) } catch (_: InterruptedException) { break }
            backoff = minOf(backoff * 2, 5000L)
        }
    }

    // ---------------------------------------------------------------- session

    private var can = true
    private var countSuffix = false
    private val supported = HashSet<Int>()
    private val misses = HashMap<Int, Int>()

    private fun ok(r: String) = r.contains("OK") || r.contains("ELM")

    @Throws(IOException::class, InterruptedException::class)
    private fun session(l: ElmLink) {
        val z = l.cmd("ATZ", 4000)
        adapter = Regex("ELM327\\s*v?[0-9.]+").find(z)?.value ?: "ELM327"
        Thread.sleep(150)
        l.cmd("ATE0"); l.cmd("ATL0"); l.cmd("ATS0"); l.cmd("ATH0")
        if (!ok(l.cmd("ATAT2"))) l.cmd("ATAT1")
        l.cmd("ATSP0")

        // Wake the ECU / find the protocol. Ignition off -> UNABLE TO CONNECT, keep asking.
        var first: Map<Int, IntArray>
        while (true) {
            val r = l.cmd("0100", 9000)
            first = ElmParse.mode01(r)
            if (first.containsKey(0x00)) break
            set(LinkState.NO_ECU, "turn the key to ON")
            Thread.sleep(2500)
            if (!running) return
        }
        val dpn = l.cmd("ATDPN").uppercase().replace("A", "").trim()
        protocol = when (dpn) {
            "6" -> "CAN 11/500"; "7" -> "CAN 29/500"; "8" -> "CAN 11/250"; "9" -> "CAN 29/250"
            "3" -> "ISO 9141"; "4" -> "KWP 5BAUD"; "5" -> "KWP FAST"; "1" -> "J1850 PWM"; "2" -> "J1850 VPW"
            else -> "AUTO $dpn"
        }
        can = dpn in setOf("6", "7", "8", "9", "B", "C")

        supported.clear(); misses.clear()
        supported += ElmParse.supported(0x00, first[0x00]!!)
        var base = 0x20
        while (supported.contains(base) && base <= 0xA0) {
            val m = ElmParse.mode01(l.cmd(String.format("01%02X", base), 2500))
            val d = m[base] ?: break
            supported += ElmParse.supported(base, d)
            base += 0x20
        }
        live.supported = supported.toSet()

        // Faster replies: "010C1" makes the ELM return after the first answer.
        countSuffix = ElmParse.mode01(l.cmd("010C1")).containsKey(0x0C)
        // Multi-PID requests (CAN only).
        multi = can && ElmParse.mode01(l.cmd("010C0D")).let { it.containsKey(0x0C) && it.containsKey(0x0D) }
        log?.invoke("adapter=$adapter proto=$protocol can=$can suffix=$countSuffix multi=$multi supported=${supported.sorted().joinToString { String.format("%02X", it) }}")

        set(LinkState.LIVE, protocol)
        jobs.add("CODES")
        poll(l)
    }

    private val FAST = intArrayOf(0x0C, 0x0D, 0x11, 0x0B, 0x04)
    private val MEDIUM = intArrayOf(0x03, 0x0E, 0x06, 0x10, 0x49)
    private val SLOW = intArrayOf(0x05, 0x0F, 0x07, 0x33, 0x42, 0x2F, 0x46, 0x5C, 0x14, 0x15,
        0x44, 0x43, 0x1F, 0x31, 0x30, 0x3C, 0x87)

    private fun usable(p: Int) = supported.isEmpty() || supported.contains(p)

    @Throws(IOException::class, InterruptedException::class)
    private fun poll(l: ElmLink) {
        var mi = 0; var si = 0; var cycle = 0
        var lastRv = 0L; var lastMon = 0L
        var fastCount = 0; var rateT0 = System.currentTimeMillis()
        var noEcu = 0
        while (running) {
            val now0 = System.currentTimeMillis()
            // On-demand jobs first.
            while (true) {
                val j = jobs.poll() ?: break
                when (j) {
                    "CODES" -> readDtcs(l)
                    "CLEAR" -> { l.cmd("04", 5000); Thread.sleep(300); readDtcs(l); lastMon = 0L }
                }
            }
            if (now0 - lastRv > (if (fastRpm) 20_000 else 3000)) {
                ElmParse.volts(l.cmd("ATRV"))?.let { live.put(Sig.BATT_V, it, now0) }
                lastRv = now0
            }
            if (now0 - lastMon > (if (fastRpm) 60_000 else 10_000)) { monitors(l); lastMon = now0 }

            val fast = FAST.filter { usable(it) }
            val med = MEDIUM.filter { usable(it) }
            val slow = SLOW.filter { usable(it) }
            val reqs = ArrayList<List<Int>>()
            if (multi && fastRpm) {
                // rpm + one short PID fits a single CAN frame, which comes back about twice as fast
                for (p in intArrayOf(0x11, 0x0B, 0x11, 0x0D)) reqs.add(if (usable(p)) listOf(0x0C, p) else listOf(0x0C))
                val extra = (med + slow).filter { it != 0x0C && (ElmParse.PID_LEN[it] ?: 9) <= 2 }
                if (cycle % 3 == 2 && extra.isNotEmpty()) reqs.add(listOf(0x0C, extra[mi++ % extra.size]))
            } else if (multi) {
                val r = ArrayList(fast)
                if (med.isNotEmpty()) r.add(med[mi++ % med.size])
                reqs.add(r.take(6))
                if (cycle % 4 == 3 && slow.isNotEmpty()) {
                    val s = ArrayList<Int>()
                    repeat(minOf(6, slow.size)) { s.add(slow[si++ % slow.size]) }
                    reqs.add(s.distinct())
                }
            } else {
                // RPM between everything else so the tach stays smooth.
                for (p in fast) { if (p != 0x0C) { reqs.add(listOf(0x0C)); reqs.add(listOf(p)) } }
                if (med.isNotEmpty()) { reqs.add(listOf(0x0C)); reqs.add(listOf(med[mi++ % med.size])) }
                if (slow.isNotEmpty() && cycle % 2 == 1) { reqs.add(listOf(0x0C)); reqs.add(listOf(slow[si++ % slow.size])) }
            }
            cycle++

            for (pids in reqs) {
                if (!running) return
                val cmd = StringBuilder("01")
                for (p in pids) cmd.append(String.format("%02X", p))
                if (countSuffix && (pids.size == 1 || (fastRpm && pids.size == 2))) cmd.append('1')   // one frame is the whole answer
                val r = l.cmd(cmd.toString(), if (pids.size > 1) 1200 else 800)
                val now = System.currentTimeMillis() - l.lastLatencyMs / 2
                if (ElmParse.isNoEcu(r)) {
                    if (++noEcu >= 4) {
                        set(LinkState.NO_ECU, "engine off?")
                        live.put(Sig.RPM, 0f, now); live.put(Sig.SPEED, 0f, now)
                        Thread.sleep(2000)
                        if (ElmParse.mode01(l.cmd("0100", 9000)).containsKey(0x00)) { noEcu = 0; set(LinkState.LIVE, protocol) }
                    }
                    continue
                }
                val m = ElmParse.mode01(r)
                if (m.isNotEmpty()) { noEcu = 0; if (state != LinkState.LIVE) set(LinkState.LIVE, protocol) }
                for (p in pids) {
                    val d = m[p]
                    if (d == null) {
                        val n = (misses[p] ?: 0) + 1; misses[p] = n
                        if (n >= 4 && p != 0x0C && p != 0x0D) { supported.remove(p); live.supported = supported.toSet() }
                    } else {
                        misses[p] = 0
                        decode(p, d, now)
                        if (p == 0x0C) fastCount++
                    }
                }
                onSample(now)
            }
            val t = System.currentTimeMillis()
            if (t - rateT0 >= 1000) { hz = fastCount * 1000f / (t - rateT0); fastCount = 0; rateT0 = t }
        }
    }

    private fun decode(pid: Int, d: IntArray, now: Long) {
        val a = d[0].toFloat(); val b = if (d.size > 1) d[1].toFloat() else 0f
        when (pid) {
            0x03 -> live.put(Sig.FUEL_STATUS, a, now)
            0x04 -> live.put(Sig.LOAD, a * 100f / 255f, now)
            0x05 -> live.put(Sig.COOLANT, a - 40f, now)
            0x06 -> live.put(Sig.STFT, (a - 128f) * 100f / 128f, now)
            0x07 -> live.put(Sig.LTFT, (a - 128f) * 100f / 128f, now)
            0x0B -> if (!supported.contains(0x87)) live.put(Sig.MAP, a, now)
            0x0C -> live.put(Sig.RPM, (a * 256f + b) / 4f, now)
            0x0D -> live.put(Sig.SPEED, a, now)
            0x0E -> live.put(Sig.TIMING, a / 2f - 64f, now)
            0x0F -> live.put(Sig.IAT, a - 40f, now)
            0x10 -> live.put(Sig.MAF, (a * 256f + b) / 100f, now)
            0x11 -> live.put(Sig.THROTTLE, a * 100f / 255f, now)
            0x14 -> live.put(Sig.O2S1, a / 200f, now)
            0x15 -> live.put(Sig.O2S2, a / 200f, now)
            0x1F -> live.put(Sig.RUNTIME, a * 256f + b, now)
            0x2F -> live.put(Sig.FUEL, a * 100f / 255f, now)
            0x30 -> live.put(Sig.WARMUPS, a, now)
            0x31 -> live.put(Sig.DIST_CLR, a * 256f + b, now)
            0x33 -> live.put(Sig.BARO, a, now)
            0x3C -> live.put(Sig.CAT, (a * 256f + b) / 10f - 40f, now)
            0x42 -> live.put(Sig.ECU_V, (a * 256f + b) / 1000f, now)
            0x43 -> live.put(Sig.ABS_LOAD, (a * 256f + b) * 100f / 255f, now)
            0x44 -> live.put(Sig.LAMBDA, (a * 256f + b) * 2f / 65536f, now)
            0x46 -> live.put(Sig.AMBIENT, a - 40f, now)
            0x49 -> live.put(Sig.PEDAL, a * 100f / 255f, now)
            0x5C -> live.put(Sig.OIL, a - 40f, now)
            0x87 -> if (d.size >= 3 && (d[0] and 1) != 0) live.put(Sig.MAP, (d[1] * 256f + d[2]) / 32f, now)
        }
    }

    private fun readDtcs(l: ElmLink) {
        val list = ArrayList<Dtc>()
        val seen = HashSet<String>()
        for ((mode, label) in listOf(0x03 to "Stored", 0x07 to "Pending", 0x0A to "Permanent")) {
            val r = l.cmd(String.format("%02X", mode), 4000)
            for (c in ElmParse.dtcs(r, mode, can)) if (seen.add(c)) list.add(Dtc(c, label))
        }
        live.dtcs = list
        live.dtcsReadAt = System.currentTimeMillis()
    }

    private fun monitors(l: ElmLink) {
        val d = ElmParse.mode01(l.cmd("0101", 1500))[0x01] ?: return
        live.mil = (d[0] and 0x80) != 0
        live.dtcCount = d[0] and 0x7F
        live.monitors = decodeMonitors(d)
    }

    companion object {
        /** Mode 01 PID 01 -> readiness monitors (spark-ignition engines). */
        fun decodeMonitors(d: IntArray): List<Monitor> {
            val b = d[1]; val c = d[2]; val e = d[3]
            val out = ArrayList<Monitor>()
            val cont = listOf("Misfire" to 0, "Fuel system" to 1, "Components" to 2)
            for ((n, bit) in cont) out.add(Monitor(n, b and (1 shl bit) != 0, b and (1 shl (bit + 4)) == 0))
            val spark = listOf("Catalyst" to 0, "Heated catalyst" to 1, "EVAP system" to 2, "Secondary air" to 3,
                "O2 sensor" to 5, "O2 heater" to 6, "EGR / VVT" to 7)
            for ((n, bit) in spark) out.add(Monitor(n, c and (1 shl bit) != 0, e and (1 shl bit) == 0))
            return out
        }
    }
}
