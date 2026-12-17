package com.redline.hu.ui

import com.redline.hu.core.Brain
import com.redline.hu.core.Car
import com.redline.hu.core.Live
import com.redline.hu.core.Sig
import kotlin.math.exp

class Hit(val id: String, val x: Float, val y: Float, val w: Float, val h: Float) {
    fun contains(px: Float, py: Float) = px >= x && px <= x + w && py >= y && py <= y + h
}

/** UI state that outlives a frame. */
class Ui {
    var page = 0
    var focus = -1                 // GAUGES page: index of the face shown big (one-knob mode)
    var metric = false
    var bezel = true
    var vtecMode = 2               // 0 off, 1 tag only, 2 full takeover
    var demo = false
    var linkText = "STARTING"
    var linkColor = 0xFF6B6B72.toInt()
    var linkHz = 0f
    var clock = ""
    var t0 = 0L
    var pressId = ""
    var pressAt = 0L
    var toast = ""
    var toastUntil = 0L
    var codesBusy = false
    val hits = ArrayList<Hit>()

    // 30 s of history per signal for the DATA page sparklines (5 samples / s)
    val histLen = 150
    val hist = HashMap<String, FloatArray>()
    var histPos = 0
    var histLastAt = 0L

    fun toast(s: String, now: Long, ms: Long = 2500) { toast = s; toastUntil = now + ms }

    companion object {
        val PAGES = listOf("DASH", "GAUGES", "TRACK", "DATA", "CODES")
        const val FACES = 6
    }
}

/** Exponential smoothing so needles glide between OBD samples. */
class Anim {
    private val v = HashMap<String, Float>()
    var dt = 0.016f
    fun s(key: String, target: Float, tauSec: Float): Float {
        if (target.isNaN()) return v[key] ?: 0f
        val cur = v[key] ?: target
        val k = 1f - exp(-dt / tauSec)
        val n = cur + (target - cur) * k
        v[key] = n
        return n
    }
}

/** Everything one frame shows, already smoothed and converted to the chosen units. */
class Snap(val live: Live, val brain: Brain, val ui: Ui) {
    var now = 0L
    var car: Car = Car.DOM_SI
    var metric = false
    var rpm = 0f; var rpmValid = false
    var speed = 0f; var speedValid = false; var speedUnit = "MPH"
    var throttle = 0f
    var boost = 0f; var boostValid = false; var peakBoost = Float.NaN
    var coolant = Float.NaN; var iat = Float.NaN; var cold = false; var hot = false
    var warmLimit = 4500f
    var load = Float.NaN; var trim = Float.NaN; var battery = Float.NaN
    var timing = Float.NaN
    var mpg = Float.NaN; var tripAvg = Float.NaN; var trip = 0f; var econUnit = "MPG"; var fuelCut = false
    var gear = 0
    var vtecOn = false
    var shift = 0f; var shiftFlash = false
    var sweep = -1f    // start-up needle sweep, 0..1 while running

    fun tempOut(c: Float) = if (c.isNaN()) Float.NaN else if (metric) c else c * 9f / 5f + 32f

    fun build(now: Long, anim: Anim) {
        this.now = now
        car = brain.car
        metric = ui.metric
        val rawRpm = live.fresh(Sig.RPM, now, 3000)
        rpmValid = !rawRpm.isNaN()
        val t = (now - ui.t0) / 1000f
        sweep = if (t in 1.3f..2.9f) (t - 1.3f) / 1.6f else -1f
        rpm = if (sweep >= 0f) {
            val p = if (sweep < 0.5f) sweep * 2 else (1 - sweep) * 2
            car.tachMax * (p * p * (3 - 2 * p))
        } else anim.s("rpm", if (rpmValid) rawRpm else 0f, 0.07f)
        val kmh = live.fresh(Sig.SPEED, now, 3000)
        speedValid = !kmh.isNaN()
        speedUnit = if (metric) "KM/H" else "MPH"
        speed = anim.s("speed", if (speedValid) (if (metric) kmh else kmh * 0.621371f) else 0f, 0.18f)
        throttle = anim.s("thr", live.fresh(Sig.THROTTLE, now, 3000).let { if (it.isNaN()) 0f else it }, 0.08f)
        val b = brain.boostPsi
        boostValid = !b.isNaN() && !live.fresh(Sig.MAP, now, 3000).isNaN()
        boost = anim.s("boost", if (boostValid) b else 0f, 0.1f)
        peakBoost = brain.peakBoost
        coolant = tempOut(live[Sig.COOLANT]); iat = tempOut(live[Sig.IAT])
        cold = brain.cold
        hot = !live[Sig.COOLANT].isNaN() && live[Sig.COOLANT] > 106f
        warmLimit = if (car.redline >= 8000) 4500f else 4000f
        load = live[Sig.LOAD]
        val st = live[Sig.STFT]; val lt = live[Sig.LTFT]
        trim = if (st.isNaN() && lt.isNaN()) Float.NaN else (if (st.isNaN()) 0f else st) + (if (lt.isNaN()) 0f else lt)
        battery = live[Sig.BATT_V].let { if (it.isNaN()) live[Sig.ECU_V] else it }
        timing = live[Sig.TIMING]
        fuelCut = brain.fuelCut
        econUnit = if (metric) "L/100KM" else "MPG"
        val m = brain.instMpg
        mpg = if (m.isNaN()) Float.NaN else anim.s("mpg", if (metric) 235.215f / m.coerceAtLeast(1f) else m, 0.6f)
        val avg = if (brain.tripGal > 0.005f && brain.tripMiles > 0.05f) brain.tripMiles / brain.tripGal else Float.NaN
        tripAvg = if (avg.isNaN()) avg else if (metric) 235.215f / avg else avg
        trip = if (metric) brain.tripMiles * 1.609344f else brain.tripMiles
        gear = brain.gear
        vtecOn = brain.vtecOn && ui.vtecMode > 0

        // shift lights: start 1,500 rpm before the shift point, flash at it
        val shiftAt = if (cold) warmLimit else car.redline - 200f
        val start = shiftAt - (if (cold) 1200f else 1700f)
        shift = if (sweep >= 0f) rpm / car.tachMax else ((rpm - start) / (shiftAt - start)).coerceIn(0f, 1f)
        shiftFlash = sweep < 0f && rpmValid && rawRpm >= shiftAt

        // sparkline history
        if (now - ui.histLastAt >= 200) {
            ui.histLastAt = now
            ui.histPos = (ui.histPos + 1) % ui.histLen
            for (s in Sig.values()) {
                val arr = ui.hist.getOrPut(s.name) { FloatArray(ui.histLen) { Float.NaN } }
                arr[ui.histPos] = live.fresh(s, now, 5000)
            }
            val bArr = ui.hist.getOrPut("BOOST") { FloatArray(ui.histLen) { Float.NaN } }
            bArr[ui.histPos] = if (boostValid) b else Float.NaN
        }
    }
}
