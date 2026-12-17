package com.redline.hu.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Simple key/value persistence (SharedPreferences on the car, a map in tests). */
interface Store {
    fun getF(k: String, d: Float): Float
    fun putF(k: String, v: Float)
    fun getS(k: String, d: String): String
    fun putS(k: String, v: String)
}

class MemStore : Store {
    private val m = HashMap<String, Any>()
    override fun getF(k: String, d: Float) = (m[k] as? Float) ?: d
    override fun putF(k: String, v: Float) { m[k] = v }
    override fun getS(k: String, d: String) = (m[k] as? String) ?: d
    override fun putS(k: String, v: String) { m[k] = v }
}

class DynoResult(
    val rpm: FloatArray, val whp: FloatArray, val tq: FloatArray,
    val peakWhp: Float, val peakWhpRpm: Int, val peakTq: Float, val peakTqRpm: Int,
    val crankHp: Float, val gear: Int, val at: Long, val sae: Boolean,
) {
    fun encode(): String = buildString {
        append("$gear;$at;${if (sae) 1 else 0};")
        for (i in rpm.indices) append("${rpm[i].toInt()},${"%.1f".format(whp[i])},${"%.1f".format(tq[i])}|")
    }
    companion object {
        fun decode(s: String, car: Car): DynoResult? = try {
            val p = s.split(';'); val pts = p[3].split('|').filter { it.isNotBlank() }.map { it.split(',') }
            build(pts.map { it[0].toFloat() }.toFloatArray(), pts.map { it[1].toFloat() }.toFloatArray(),
                p[0].toInt(), p[1].toLong(), p[2] == "1", car)
        } catch (e: Exception) { null }

        fun build(rpm: FloatArray, whp: FloatArray, gear: Int, at: Long, sae: Boolean, car: Car): DynoResult {
            val tq = FloatArray(rpm.size) { whp[it] * 5252f / rpm[it] }
            val hi = whp.indices.maxByOrNull { whp[it] } ?: 0
            val ti = tq.indices.maxByOrNull { tq[it] } ?: 0
            return DynoResult(rpm, whp, tq, whp[hi], rpm[hi].toInt(), tq[ti], rpm[ti].toInt(),
                whp[hi] / (1f - car.drivetrainLoss.toFloat()), gear, at, sae)
        }
    }
}

class OverRev(val rpm: Int, val secs: Float, val context: String)

/**
 * Everything worked out from the raw signals: gear, boost, economy, trip, the 0-60 / quarter
 * mile timer, dyno pulls off the ECU data, VTEC, shift lights, over-revs and records.
 */
class Brain(private val live: Live, private val store: Store) {
    @Volatile var car: Car = Car.DOM_SI; private set

    // live derived values (read by the UI)
    @Volatile var gear = 0
    @Volatile var boostPsi = Float.NaN
    @Volatile var peakBoost = Float.NaN
    @Volatile var instMpg = Float.NaN
    @Volatile var fuelCut = false
    @Volatile var tripMiles = 0f
    @Volatile var tripGal = 0f
    @Volatile var vtecOn = false
    @Volatile var vtecEventAt = 0L
    @Volatile var cold = false

    // timer
    enum class Run { IDLE, READY, RUN, DONE }
    @Volatile var run = Run.IDLE
    @Volatile var runStart = 0L
    @Volatile var runElapsed = 0f
    @Volatile var last060 = Float.NaN
    @Volatile var last030 = Float.NaN
    @Volatile var lastQt = Float.NaN
    @Volatile var lastTrap = Float.NaN
    @Volatile var new060Best = false

    // dyno
    @Volatile var pullActive = false
    @Volatile var pullGear = 0
    @Volatile var lastDyno: DynoResult? = null
    @Volatile var bestDyno: DynoResult? = null
    @Volatile var newDynoBest = false
    @Volatile var dynoMsg = "Floor it in 3rd from 2,500 rpm"

    // records
    @Volatile var best060 = Float.NaN
    @Volatile var bestQt = Float.NaN
    @Volatile var bestTrap = Float.NaN
    @Volatile var topRpm = 0
    @Volatile var topSpeed = 0f   // km/h
    @Volatile var overRevs = 0
    @Volatile var lastOverRev: OverRev? = null

    fun setCar(c: Car) {
        synchronized(this) {
            car = c
            best060 = store.getF("${c.id}.best060", Float.NaN)
            bestQt = store.getF("${c.id}.bestQt", Float.NaN)
            bestTrap = store.getF("${c.id}.bestTrap", Float.NaN)
            topRpm = store.getF("${c.id}.topRpm", 0f).toInt()
            topSpeed = store.getF("${c.id}.topSpeed", 0f)
            overRevs = store.getF("${c.id}.overRevs", 0f).toInt()
            lastOverRev = store.getS("${c.id}.lastOver", "").split(';').let {
                if (it.size == 3) OverRev(it[0].toInt(), it[1].toFloat(), it[2]) else null
            }
            bestDyno = DynoResult.decode(store.getS("${c.id}.bestDyno", ""), c)
            lastDyno = null; peakBoost = Float.NaN; newDynoBest = false; new060Best = false
            run = Run.IDLE
        }
    }

    fun resetRecords() {
        synchronized(this) {
            for (k in listOf("best060", "bestQt", "bestTrap", "topRpm", "topSpeed", "overRevs")) store.putF("${car.id}.$k", if (k.startsWith("best")) Float.NaN else 0f)
            store.putS("${car.id}.lastOver", ""); store.putS("${car.id}.bestDyno", "")
            setCar(car)
        }
    }

    fun resetTrip() { tripMiles = 0f; tripGal = 0f; peakBoost = Float.NaN }

    // ---------------------------------------------------------------- per-sample work

    private var lastT = 0L
    private var stoppedSince = 0L
    private var runMaxKmh = 0f
    private var runDist = 0.0
    private var prevSpeed = 0f
    private var prevT = 0L
    private var firstMove = 0L
    private var overStart = 0L
    private var overPeak = 0
    private val pull = ArrayList<Pair<Long, Float>>()
    private var pullPeak = 0f

    fun onSample(now: Long) = synchronized(this) { step(now) }

    private fun step(now: Long) {
        val c = car
        val rpm = live.fresh(Sig.RPM, now, 3000)
        val kmh = live.fresh(Sig.SPEED, now, 3000)
        val dt = if (lastT == 0L) 0.0 else (now - lastT).coerceIn(0, 500) / 1000.0
        lastT = now
        val thr = live.fresh(Sig.THROTTLE, now, 3000)
        val pedal = live.fresh(Sig.PEDAL, now, 3000)
        val wot = (!pedal.isNaN() && pedal >= 80f) || (!thr.isNaN() && thr >= 60f)

        // gear from rpm/speed
        gear = if (!rpm.isNaN() && !kmh.isNaN() && kmh > 8f && rpm > 900f) {
            var best = 0; var err = 0.09
            for (g in 1..c.gears.size) {
                val expect = kmh / (c.msPerRpm(g) * 3.6)
                val e = abs(rpm - expect) / expect
                if (e < err) { err = e; best = g }
            }
            best
        } else 0

        // boost / vacuum
        val map = live.fresh(Sig.MAP, now, 3000)
        val baro = live[Sig.BARO].let { if (it.isNaN()) 101.3f else it }
        if (!map.isNaN()) {
            boostPsi = (map - baro) * 0.145038f
            if (peakBoost.isNaN() || boostPsi > peakBoost) peakBoost = boostPsi
        }

        // fuel flow -> economy + trip
        val iat = live[Sig.IAT].let { if (it.isNaN()) 25f else it }
        val maf = live.fresh(Sig.MAF, now, 3000).let { m ->
            if (!m.isNaN()) m.toDouble()
            else if (!rpm.isNaN() && !map.isNaN())
                (rpm / 120.0) * (c.displacementL / 1000.0) * c.ve * (map * 1000.0) * 0.02897 / (8.314 * (iat + 273.15)) * 1000.0
            else Double.NaN
        }
        val fs = live.fresh(Sig.FUEL_STATUS, now, 3000)
        fuelCut = !fs.isNaN() && fs.toInt() and 4 != 0 && (thr.isNaN() || thr < 20f) && (rpm.isNaN() || rpm > 1100f)
        val lam = live.fresh(Sig.LAMBDA, now, 5000).let { if (it.isNaN() || it < 0.5f) 1.0 else it.toDouble() }
        val trim = 1.0 + ((live[Sig.STFT].takeIf { !it.isNaN() } ?: 0f) + (live[Sig.LTFT].takeIf { !it.isNaN() } ?: 0f)) / 100.0
        val fuelGs = if (fuelCut || maf.isNaN()) (if (fuelCut) 0.0 else Double.NaN) else maf / (14.7 * lam) * trim
        val mph = if (kmh.isNaN()) Float.NaN else kmh * 0.621371f
        if (!fuelGs.isNaN() && !mph.isNaN()) {
            val galPerH = fuelGs * 3600.0 / 2820.0
            instMpg = when {
                mph < 2f -> Float.NaN
                galPerH < 0.01 -> 99.9f
                else -> min(99.9, mph / galPerH).toFloat()
            }
            tripGal += (galPerH * dt / 3600.0).toFloat()
        }
        if (!mph.isNaN()) tripMiles += (mph * dt / 3600.0).toFloat()

        // warm-up guard
        val cool = live[Sig.COOLANT]
        cold = !cool.isNaN() && cool < 70f

        // VTEC
        if (c.vtec > 0 && !rpm.isNaN()) {
            if (!vtecOn && rpm >= c.vtec && !cold) {
                vtecOn = true
                if (now - vtecEventAt > 20_000) vtecEventAt = now   // full-screen moment at most every 20 s
            }
            else if (vtecOn && rpm < c.vtec - 250) vtecOn = false
        } else vtecOn = false

        // records: top rpm / speed / over-revs
        if (!rpm.isNaN()) {
            if (rpm > topRpm) { topRpm = rpm.toInt(); store.putF("${c.id}.topRpm", topRpm.toFloat()) }
            if (rpm > c.redline) {
                if (overStart == 0L) { overStart = now; overPeak = 0 }
                overPeak = max(overPeak, rpm.toInt())
            } else if (overStart != 0L && rpm < c.redline - 100) {
                val secs = (now - overStart) / 1000f
                val ctx = when {
                    overPeak > c.limiter + 300 -> "MONEY SHIFT"
                    kmh.isNaN() || kmh < 3f -> "PARKED"
                    else -> "DRIVE"
                }
                overRevs++
                lastOverRev = OverRev(overPeak, secs, ctx)
                store.putF("${c.id}.overRevs", overRevs.toFloat())
                store.putS("${c.id}.lastOver", "$overPeak;${"%.1f".format(java.util.Locale.US, secs)};$ctx")
                overStart = 0L
            }
        }
        if (!kmh.isNaN() && kmh > topSpeed) { topSpeed = kmh; store.putF("${c.id}.topSpeed", kmh) }

        if (!kmh.isNaN()) timer(now, kmh)
        if (!rpm.isNaN()) dyno(now, rpm, wot)
    }

    private fun timer(now: Long, kmh: Float) {
        val c = car
        when (run) {
            Run.IDLE, Run.DONE -> {
                if (kmh < 0.5f) {
                    if (stoppedSince == 0L) stoppedSince = now
                    if (now - stoppedSince > 800) { run = Run.READY; new060Best = false }
                } else stoppedSince = 0L
            }
            Run.READY -> if (kmh >= 0.5f) {
                // Back-date the launch to where speed was ~0 (speed is whole km/h).
                val back = if (prevSpeed < 0.5f && prevT > 0) min((now - prevT) / 2, 150L) else 0L
                runStart = now - back; firstMove = now
                run = Run.RUN; runMaxKmh = kmh; runDist = 0.0
                last060 = Float.NaN; last030 = Float.NaN; lastQt = Float.NaN; lastTrap = Float.NaN
            }
            Run.RUN -> {
                val dts = (now - prevT) / 1000.0
                runDist += (kmh + prevSpeed) / 2.0 / 3.6 * dts
                runElapsed = (now - runStart) / 1000f
                runMaxKmh = max(runMaxKmh, kmh)
                fun cross(target: Float): Float {
                    val f = if (kmh > prevSpeed) ((target - prevSpeed) / (kmh - prevSpeed)).coerceIn(0f, 1f) else 1f
                    return ((prevT - runStart) + f * (now - prevT)) / 1000f
                }
                if (last030.isNaN() && kmh >= 48.28f) last030 = cross(48.28f)
                if (last060.isNaN() && kmh >= 96.56f) {
                    last060 = cross(96.56f)
                    if (best060.isNaN() || last060 < best060) { best060 = last060; new060Best = true; store.putF("${c.id}.best060", best060) }
                }
                if (lastQt.isNaN() && runDist >= 402.336) {
                    lastQt = runElapsed; lastTrap = kmh
                    if (bestQt.isNaN() || lastQt < bestQt) { bestQt = lastQt; bestTrap = lastTrap; store.putF("${c.id}.bestQt", bestQt); store.putF("${c.id}.bestTrap", bestTrap) }
                }
                val lifted = kmh < runMaxKmh - 6f
                if (!lastQt.isNaN() || lifted || runElapsed > 30f || kmh < 0.5f) run = Run.DONE
            }
        }
        prevSpeed = kmh; prevT = now
    }

    private fun dyno(now: Long, rpm: Float, wot: Boolean) {
        val g = gear
        if (!pullActive) {
            if (wot && g > 0 && rpm > 1800f) {
                pullActive = true; pullGear = g; pull.clear(); pullPeak = rpm
                dynoMsg = "Pull in ${ordinal(g)}…"
            }
        }
        if (pullActive) {
            val gearOk = g == pullGear || (g == 0 && rpm > car.redline - 400)   // limiter bounce
            if (wot && gearOk && rpm > pullPeak - 350f) {
                pull.add(now to rpm); pullPeak = max(pullPeak, rpm)
            } else {
                pullActive = false
                finishPull()
            }
        }
    }

    private fun finishPull() {
        val c = car
        if (pull.size < 8) { dynoMsg = "Pull too short — hold it longer"; return }
        val span = pull.maxOf { it.second } - pull.minOf { it.second }
        val secs = (pull.last().first - pull.first().first) / 1000f
        if (span < 1800f || secs < 1.2f) { dynoMsg = "Pull too short — 2,500 to redline"; return }
        val baro = live[Sig.BARO].let { if (it.isNaN()) 101.3f else it }
        val iat = live[Sig.IAT].let { if (it.isNaN()) 25f else it }
        val r = computeDyno(c, pullGear, pull.toList(), baro, iat) ?: run { dynoMsg = "Noisy pull — try again"; return }
        lastDyno = r
        newDynoBest = bestDyno.let { it == null || r.peakWhp > it.peakWhp }
        if (newDynoBest) { bestDyno = r; store.putS("${c.id}.bestDyno", r.encode()) }
        dynoMsg = "${ordinal(pullGear)} gear pull · ${"%.1f".format(secs)} s"
    }

    companion object {
        fun ordinal(g: Int) = when (g) { 1 -> "1st"; 2 -> "2nd"; 3 -> "3rd"; else -> "${g}th" }

        /** Wheel power from how fast the engine climbs in a gear (car mass x acceleration + drag). */
        fun computeDyno(c: Car, gear: Int, pts: List<Pair<Long, Float>>, baro: Float, iatC: Float): DynoResult? {
            if (pts.size < 8) return null
            val t0 = pts[0].first
            val t = DoubleArray(pts.size) { (pts[it].first - t0) / 1000.0 }
            val r = DoubleArray(pts.size) { pts[it].second.toDouble() }
            val k = c.msPerRpm(gear)
            val ratio = c.gears[gear - 1] * c.finalDrive
            val mEff = c.massKg * (1.04 + 0.0025 * ratio * ratio)
            val rho = baro * 1000.0 * 0.02897 / (8.314 * (iatC + 273.15))
            val rpmS = ArrayList<Double>(); val hpS = ArrayList<Double>()
            val win = 0.45
            for (i in t.indices) {
                // local linear fit for rpm and d(rpm)/dt
                var n = 0; var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
                for (j in t.indices) if (abs(t[j] - t[i]) <= win) {
                    val x = t[j] - t[i]; n++; sx += x; sy += r[j]; sxx += x * x; sxy += x * r[j]
                }
                if (n < 4) continue
                val den = n * sxx - sx * sx
                if (den <= 1e-9) continue
                val slope = (n * sxy - sx * sy) / den
                val at = (sy - slope * sx) / n
                val v = k * at; val a = k * slope
                val p = mEff * a * v + 0.5 * rho * c.cdA * v * v * v + 0.012 * c.massKg * 9.81 * v
                rpmS.add(at); hpS.add(p / 745.7)
            }
            if (rpmS.size < 6) return null
            // SAE J1349-style correction to standard air
            val cf = (1.18 * (99.0 / (baro - 1.0)) * sqrt((iatC + 273.15) / 298.0) - 0.18).coerceIn(0.9, 1.2)
            // bin every 250 rpm
            val lo = (rpmS.minOrNull()!! / 250).toInt() * 250 + 250
            val hi = (rpmS.maxOrNull()!! / 250).toInt() * 250
            val bins = ArrayList<Float>(); val vals = ArrayList<Float>()
            var b = lo
            while (b <= hi) {
                var s = 0.0; var n = 0
                for (i in rpmS.indices) if (abs(rpmS[i] - b) <= 175) { s += hpS[i]; n++ }
                if (n > 0) { bins.add(b.toFloat()); vals.add((s / n * cf).toFloat()) }
                b += 250
            }
            if (bins.size < 4) return null
            // light smoothing across bins
            val sm = FloatArray(vals.size) { i ->
                val a = vals[max(0, i - 1)]; val m = vals[i]; val z = vals[min(vals.size - 1, i + 1)]
                (a + 2 * m + z) / 4f
            }
            return DynoResult.build(bins.toFloatArray(), sm, gear, System.currentTimeMillis(), true, c)
        }
    }
}
