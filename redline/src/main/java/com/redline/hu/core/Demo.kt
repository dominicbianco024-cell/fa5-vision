package com.redline.hu.core

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A pretend drive for when no adapter is connected: warm-up idle, a full launch through the
 * gears (VTEC, shift lights, 0-60, a dyno pull), cruising, decel fuel cut, stop, repeat.
 */
class Demo(private val live: Live, private val brain: Brain) {
    private var thread: Thread? = null
    @Volatile private var running = false

    private var simT = 0.0
    private var rpm = 850.0
    private var v = 0.0          // m/s
    private var gear = 1
    private var coolant = 38.0
    private var throttle = 0.0
    var phase = 0; private set
    private var phaseT = 0.0
    private var clutch = 0.0     // seconds left in a shift

    fun start() {
        if (running) return
        running = true
        prime()
        thread = Thread({
            var last = System.nanoTime()
            while (running) {
                val n = System.nanoTime(); val dt = (n - last) / 1e9; last = n
                step(min(dt, 0.1), System.currentTimeMillis())
                try { Thread.sleep(45) } catch (_: InterruptedException) { break }
            }
        }, "demo").apply { isDaemon = true; start() }
    }

    /** Fills in the slow stuff (supported PIDs, codes, monitors) a real car would report. */
    fun prime() {
        live.clear()
        live.supported = setOf(0x03, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x11, 0x14, 0x15, 0x1F, 0x2F, 0x31, 0x33, 0x42, 0x44, 0x46, 0x49)
        live.dtcs = listOf(Dtc("P1456", "Stored"))
        live.dtcsReadAt = System.currentTimeMillis()
        live.mil = false; live.dtcCount = 1
        live.monitors = com.redline.hu.obd.ObdEngine.decodeMonitors(intArrayOf(0x01, 0x07, 0xE5, 0x04))
    }

    fun stop() { running = false; thread?.interrupt(); thread = null }

    /** Torque at the crank, N·m. */
    private fun torque(c: Car, r: Double): Double {
        val tbl = if (c.turbo)
            arrayOf(1000.0 to 200.0, 2000.0 to 330.0, 2600.0 to 420.0, 5500.0 to 420.0, 6500.0 to 380.0, 7200.0 to 330.0, 8000.0 to 250.0)
        else
            arrayOf(800.0 to 110.0, 2000.0 to 140.0, 3000.0 to 150.0, 4000.0 to 156.0, 5000.0 to 152.0, 5750.0 to 148.0,
                5900.0 to 178.0, 6200.0 to 188.0, 7000.0 to 184.0, 7800.0 to 180.0, 8300.0 to 165.0, 9000.0 to 120.0)
        if (r <= tbl[0].first) return tbl[0].second
        for (i in 1 until tbl.size) if (r <= tbl[i].first) {
            val (x0, y0) = tbl[i - 1]; val (x1, y1) = tbl[i]
            return y0 + (y1 - y0) * (r - x0) / (x1 - x0)
        }
        return tbl.last().second
    }

    fun step(dt: Double, now: Long) {
        val c = brain.car
        simT += dt; phaseT += dt
        coolant = min(88.0, coolant + dt * 2.2)
        val rpmFor = { g: Int -> v / c.msPerRpm(g) }

        // driver script
        when (phase) {
            0 -> { throttle = 0.0; if (phaseT > 6) next() }                 // idle, warming up
            1 -> { throttle = 0.12 + 0.05 * sin(simT); if (v > 13.4) next() } // easy pull away to 30 mph
            2 -> { throttle = 0.0; if (v < 0.05) { v = 0.0; next() } }       // brake to a stop
            3 -> { throttle = 0.0; if (phaseT > 2.0) next() }                // staged
            4 -> { throttle = 1.0; if (gear == 4 && rpmFor(4) > c.redline - 300) next() } // launch
            5 -> { throttle = 0.0; if (phaseT > 5) next() }                  // decel, fuel cut
            6 -> { throttle = 0.22; if (phaseT > 6) next() }                 // cruise
            7 -> { throttle = 0.0; if (v < 0.05) { v = 0.0; next() } }       // stop
            8 -> { throttle = if (phaseT in 1.0..1.6) 1.0 else 0.0; if (phaseT > 4) { phase = 3; phaseT = 0.0 } } // rev in park
        }

        val r = c.tireCirc / (2 * PI)
        val ratio = c.gears[gear - 1] * c.finalDrive
        val moving = v > 0.3
        if (phase == 8 || (!moving && phase in listOf(0, 3))) {
            // neutral: engine free-revs
            val target = if (throttle > 0.5) c.limiter + 80.0 else if (coolant < 60) 1300.0 else 850.0
            rpm += (target - rpm) * min(1.0, dt * (if (throttle > 0.5) 3.5 else 2.0))
            gear = 1
        } else {
            if (clutch > 0) {
                clutch -= dt
                rpm += (rpmFor(gear) - rpm) * min(1.0, dt * 9)
            } else {
                val brake = if (phase == 2 || phase == 7) 3.2 else 0.0
                val m = c.massKg * (1.03 + 0.0013 * ratio * ratio)
                val engineF = if (throttle > 0.01) torque(c, rpm) * throttle * ratio * 0.88 / r
                              else -18.0 * ratio / r * (rpm / 3000.0)
                val drag = 0.5 * 1.2 * c.cdA * v * v + 0.012 * c.massKg * 9.81
                val launchSlip = if (phase == 4 && gear == 1 && v < 4) 1 else 0
                var a = (engineF - drag) / m - brake
                if (launchSlip == 1) a = min(a, 7.5)
                v = max(0.0, v + a * dt)
                rpm = if (launchSlip == 1) max(3800.0, rpmFor(gear)) else max(750.0, rpmFor(gear))
                if (v < 2.0 && throttle < 0.05) rpm = 800.0
                // shifting
                val shiftAt = if (phase == 4) c.redline - 150.0 else 2800.0
                if (rpm > shiftAt && gear < c.gears.size && (phase == 4 || phase == 1 || phase == 6)) {
                    gear++; clutch = if (phase == 4) 0.28 else 0.5
                }
                if (phase in listOf(2, 5, 7) && rpm < 1500 && gear > 1) { gear--; clutch = 0.4 }
            }
        }
        if (phase == 4 && gear == 1 && v < 0.5) rpm = max(rpm, 3800.0)
        if (rpm > c.limiter) rpm = c.limiter - 120.0 + 60 * sin(simT * 40)

        val kmh = v * 3.6
        val baro = 99.0
        val map = if (c.turbo)
            (if (throttle > 0.5) baro + min(160.0, max(0.0, (rpm - 1800) / 1500.0) * 160.0) else 28 + throttle * 90)
        else (if (throttle > 0.95) 98.0 else 27 + throttle * 75)
        val idleJit = sin(simT * 13) * 12
        live.put(Sig.RPM, (rpm + idleJit).toFloat(), now)
        live.put(Sig.SPEED, kmh.toInt().toFloat(), now)
        live.put(Sig.THROTTLE, (12 + throttle * 76).toFloat(), now)
        live.put(Sig.PEDAL, (throttle * 100).toFloat(), now)
        live.put(Sig.MAP, map.toFloat(), now)
        live.put(Sig.LOAD, (20 + throttle * 75).toFloat(), now)
        live.put(Sig.BARO, baro.toFloat(), now)
        live.put(Sig.COOLANT, coolant.toFloat(), now)
        live.put(Sig.IAT, (24 + sin(simT / 20) * 3).toFloat(), now)
        live.put(Sig.AMBIENT, 18f, now)
        live.put(Sig.TIMING, (if (throttle > 0.9) 24 else 34 - throttle * 10 + sin(simT) * 2).toFloat(), now)
        live.put(Sig.STFT, (sin(simT * 3) * 3).toFloat(), now)
        live.put(Sig.LTFT, 0.8f, now)
        live.put(Sig.FUEL, 71f, now)
        live.put(Sig.ECU_V, 14.1f, now)
        live.put(Sig.BATT_V, (14.2 + sin(simT / 7) * 0.1).toFloat(), now)
        live.put(Sig.LAMBDA, (if (throttle > 0.9) 0.86 else 1.0).toFloat(), now)
        live.put(Sig.O2S1, (0.45 + 0.4 * sin(simT * 6)).toFloat(), now)
        live.put(Sig.O2S2, 0.68f, now)
        live.put(Sig.RUNTIME, simT.toFloat(), now)
        live.put(Sig.DIST_CLR, 214f, now)
        val decel = phase == 5 || (phase == 7 && rpm > 1300)
        live.put(Sig.FUEL_STATUS, (if (coolant < 45) 1 else if (decel) 4 else 2).toFloat(), now)
        brain.onSample(now)
    }

    private fun next() { phase = (phase + 1) % 9; phaseT = 0.0 }
}
