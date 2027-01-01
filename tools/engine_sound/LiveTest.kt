// Drives the real OBD client and SoundBrain against a pretend ELM327 + Civic Si, in real time.
// Prints how far the predicted revs are from the true ones and writes the trace the synth would get.
import com.redline.hu.core.*
import com.redline.hu.obd.*
import com.redline.hu.snd.*
import java.io.File
import java.net.*
import kotlin.math.*

class K20 {
    @Volatile var rpm = 780.0; @Volatile var thr = 13.0; @Volatile var map = 30.0; @Volatile var kmh = 0.0
    private var v = 0.0; private val c = Car.DOM_SI
    fun run(t: Double, dt: Double) {
        fun free(target: Double, rate: Double) { rpm += (target - rpm).coerceIn(-rate * dt, rate * dt) }
        fun set(p: Double) { val want = 13 + p * 69; thr += (want - thr) * min(1.0, dt / 0.035); val m = if (p > .9) 98.0 else 27 + 71 * (p.pow(.7) / (.3 + .7 * rpm / 8000)).coerceAtMost(1.0); map += (m - map) * min(1.0, dt / 0.05) }
        fun inGear(g: Int, a: Double) { v = max(0.0, v + a * dt); rpm += (v / c.msPerRpm(g) - rpm) * min(1.0, dt / 0.02) }
        when {
            t < 2 -> { set(.0); free(780.0 + 12 * sin(t * 13), 3000.0) }
            t < 2.35 -> { set(.7); if (t > 2.07) free(5200.0, 13000.0) }
            t < 4.2 -> { set(0.0); free(800.0, if (rpm > 2500) 4200.0 else 2200.0) }
            t < 5.0 -> { set(.25); free(2600.0, 3000.0); v = max(v, 2600 * c.msPerRpm(1) * (t - 4.2) / .8) }
            t < 8.0 && rpm < 7900 && phase == 0 -> { set(1.0); inGear(1, 5.2) }
            phase == 0 -> { phase = 1; t0 = t }
            phase == 1 -> { set(0.0); free(v / c.msPerRpm(2), 9000.0); if (t - t0 > .28) { phase = 2 } }
            phase == 2 -> { set(1.0); inGear(2, 3.6); if (rpm > 7900) { phase = 3; t0 = t } }
            phase == 3 -> { set(0.0); inGear(2, -1.4); if (t - t0 > 2.2) { phase = 4; t0 = t } }                    // engine braking
            phase == 4 -> { if (t - t0 < .12) set(0.0) else { set(.65); free(v / c.msPerRpm(1) * 1.0, 14000.0) }; if (t - t0 > .42) { phase = 5; t0 = t } }   // rev match 2 -> 1
            phase == 5 -> { set(0.0); inGear(1, -2.2); if (rpm < 1500) { phase = 6; t0 = t } }
            else -> { set(0.0); v = max(0.0, v - 3 * dt); free(790.0, 2200.0) }
        }
        kmh = v * 3.6
    }
    var phase = 0; var t0 = 0.0
}

fun main(a: Array<String>) {
    val car = K20(); val port = ServerSocket(0)
    val lat1 = (a.getOrNull(0) ?: "24").toLong(); val jit = java.util.Random(4); val fast = a.getOrNull(2) != "slow"
    Thread {
        val s = port.accept(); s.tcpNoDelay = true; val i = s.getInputStream(); val o = s.getOutputStream(); val sb = StringBuilder()
        fun pid(p: Int): String? = when (p) {
            0x00 -> "0098180001".substring(0, 0) + "BE3EA813"; 0x20 -> "80000000"; 0x0C -> "%04X".format((car.rpm * 4).toInt()); 0x0D -> "%02X".format(car.kmh.toInt())
            0x11 -> "%02X".format((car.thr * 255 / 100).roundToInt()); 0x0B -> "%02X".format(car.map.roundToInt()); 0x04 -> "60"; 0x05 -> "78"; 0x0F -> "40"; 0x0E -> "90"; 0x06 -> "80"; 0x07 -> "80"; 0x03 -> "0200"; 0x10 -> "0300"; 0x01 -> "00076504"; else -> null }
        while (true) {
            val b = i.read(); if (b < 0) return@Thread
            if (b != 13) { sb.append(b.toChar()); continue }
            val c = sb.toString(); sb.clear()
            val out = when {
                c == "ATZ" -> "ELM327 v1.5"; c == "ATDPN" -> "A6"; c == "ATRV" -> "14.1V"; c.startsWith("AT") -> "OK"
                c.startsWith("01") -> {
                    var h = c.substring(2); val cnt = h.length % 2 == 1; if (cnt) h = h.dropLast(1)
                    val ps = h.chunked(2).map { it.toInt(16) }; Thread.sleep((lat1 - 6) / 2)
                    val body = ps.mapNotNull { p -> pid(p)?.let { "%02X".format(p) + it } }.joinToString(""); val bytes = 1 + body.length / 2
                    Thread.sleep((lat1 - 6) / 2 + abs(jit.nextGaussian() * 5).toLong() + if (bytes > 7) 22 else 0); if (!cnt) Thread.sleep(12)
                    if (body.isEmpty()) "NO DATA" else if (bytes <= 7) "41$body" else "%03X\r0:41%s\r1:%s".format(bytes, body.take(10), body.drop(10)) }
                else -> "NO DATA" }
            o.write("$out\r\r>".toByteArray()); o.flush()
        }
    }.apply { isDaemon = true; start() }
    val live = Live(); val brain = SoundBrain(live, MemStore()); brain.realRpm = true
    val obd = ObdEngine(live, { Socket("127.0.0.1", port.localPort) }); obd.fastRpm = fast; obd.start()
    Thread.sleep(1800)
    val T0 = System.nanoTime(); var last = 0.0; val rows = ArrayList<DoubleArray>()
    while (true) {
        val t = (System.nanoTime() - T0) / 1e9; car.run(t, t - last); last = t
        brain.tick(System.currentTimeMillis())
        rows.add(doubleArrayOf(t, car.rpm, brain.rpm.toDouble(), brain.throttle.toDouble(), brain.load.toDouble(), (car.thr - 13) / 69))
        if (t > 23) break; Thread.sleep(4)
    }
    val hz = obd.hz; obd.stop()
    val err = rows.filter { it[0] > 1 }.map { abs(it[1] - it[2]) }.sorted()
    println("poll %.0f Hz  rpm error: median %.0f  95%% %.0f  max %.0f".format(hz, err[err.size / 2], err[(err.size * .95).toInt()], err.last()))
    var best = 0; var bs = 1e18                       // overall lag, by sliding one against the other
    for (k in 0..60) { var s = 0.0; for (i in 300 until rows.size - 1) s += (rows[i][2] - rows[i - k][1]).pow(2); if (s < bs) { bs = s; best = k } }
    println("lag %.0f ms".format(best * 23000.0 / rows.size))
    a.getOrNull(1)?.let { f -> File(f).writeText(rows.joinToString("\n") { it.joinToString(",") { v -> "%.4f".format(v) } }) }
}
