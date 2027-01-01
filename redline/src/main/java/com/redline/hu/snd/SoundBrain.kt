package com.redline.hu.snd

import com.redline.hu.core.Car
import com.redline.hu.core.Live
import com.redline.hu.core.Sig
import com.redline.hu.core.Store
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** One selectable engine. Order matches engine_specs.cpp. [layout] drives the little cylinder icon. */
class EngineInfo(val code: String, val car: String, val config: String, val idle: Int, val redline: Int, val layout: Layout,
    /** Where each firing, in order, sits on the cylinder map (column by column, top row first). */
    val fires: IntArray,
    /** No simulated engine: your own does the talking, this only adds the effects you switch on. */
    val fxOnly: Boolean = false) {
    enum class Layout { I4, I6, FLAT4, FLAT6, V8, V10, V12, ROTOR2 }
}

val ENGINES = listOf(
    EngineInfo("RB26", "SKYLINE GT-R", "I6 TWIN TURBO", 900, 8000, EngineInfo.Layout.I6, intArrayOf(0, 4, 2, 5, 1, 3)),
    EngineInfo("2JZ", "SUPRA MK4", "I6 BIG SINGLE", 800, 7400, EngineInfo.Layout.I6, intArrayOf(0, 4, 2, 5, 1, 3)),
    EngineInfo("EJ257", "WRX STI", "BOXER 4", 800, 6700, EngineInfo.Layout.FLAT4, intArrayOf(0, 2, 1, 3)),
    EngineInfo("13B", "RX-7", "BRIDGEPORT ROTARY", 1000, 8500, EngineInfo.Layout.ROTOR2, intArrayOf(0, 1, 0, 1)),
    EngineInfo("F20C", "S2000", "VTEC I4", 850, 9000, EngineInfo.Layout.I4, intArrayOf(0, 2, 3, 1)),
    EngineInfo("HELLCAT", "CHALLENGER", "SUPERCHARGED V8", 750, 6200, EngineInfo.Layout.V8, intArrayOf(0, 7, 3, 2, 5, 4, 6, 1)),
    EngineInfo("LS3", "CAMMED CORVETTE", "V8, BIG CAM", 850, 6800, EngineInfo.Layout.V8, intArrayOf(0, 7, 6, 1, 5, 4, 3, 2)),
    EngineInfo("F136", "FERRARI 458", "FLAT-PLANE V8", 1000, 9000, EngineInfo.Layout.V8, intArrayOf(0, 1, 4, 5, 6, 7, 2, 3)),
    EngineInfo("1LR", "LEXUS LFA", "V10", 950, 9000, EngineInfo.Layout.V10, intArrayOf(0, 1, 8, 9, 2, 3, 4, 5, 6, 7)),
    EngineInfo("GT3", "PORSCHE 911", "FLAT 6", 900, 9000, EngineInfo.Layout.FLAT6, intArrayOf(0, 5, 2, 1, 4, 3)),
    EngineInfo("L539", "AVENTADOR", "V12", 900, 8350, EngineInfo.Layout.V12, intArrayOf(0, 11, 6, 5, 2, 9, 10, 1, 4, 7, 8, 3)),
    EngineInfo("F1", "GRAND PRIX V10", "19,000 RPM", 4200, 19000, EngineInfo.Layout.V10, intArrayOf(0, 1, 8, 9, 2, 3, 4, 5, 6, 7)),
    EngineInfo("MY K20", "YOUR REAL ENGINE", "ADD-ONS ONLY", 780, 8000, EngineInfo.Layout.I4, intArrayOf(), fxOnly = true),
)
const val MY_K20 = 12

/**
 * Every sound, on its own slider, saved per car. Order matches Synth::Fx in engine_synth.h.
 * Revs are in real rpm (on your own tach) and times in seconds; the rest run 0..1, where 0.5 is the real car.
 */
enum class Fx(val key: String, val kind: Kind, val min: Float = 0f, val max: Float = 1f) {
    POPS("pops", Kind.LEVEL), TURBO("turbo", Kind.LEVEL), BOV("bov", Kind.LEVEL), BLOWER("blower", Kind.LEVEL), FLUTTER("flutter", Kind.SWITCH),
    BURBLE("burble", Kind.LEVEL), B_AGGRO("bAggro", Kind.AMOUNT), B_RPM("bRpm", Kind.RPM, 1500f, 6500f), B_SECS("bSecs", Kind.SECS, .5f, 6f), B_TONE("bTone", Kind.TONE),
    ON_DECEL("onDecel", Kind.SWITCH), ON_SHIFT("onShift", Kind.SWITCH), ON_LIMIT("onLimit", Kind.SWITCH),
    P_RATE("pRate", Kind.AMOUNT), P_BANG("pBang", Kind.AMOUNT), P_RPM("pRpm", Kind.RPM, 1500f, 7000f), T_SIZE("tSize", Kind.SIZE),
    P_DECEL("pDecel", Kind.SWITCH), P_SHIFT("pShift", Kind.SWITCH),
    EXH("exh", Kind.LEVEL), BASS("bass", Kind.TRIM), GROWL("growl", Kind.TRIM), RASP("rasp", Kind.TRIM), ROUGH("rough", Kind.TRIM),
    INTAKE("intake", Kind.LEVEL), I_TONE("iTone", Kind.TONE), VALVES("valves", Kind.LEVEL), GEAR("gear", Kind.LEVEL), STARTER("starter", Kind.LEVEL), S_PITCH("sPitch", Kind.TONE);

    enum class Kind { LEVEL, AMOUNT, TRIM, TONE, SIZE, RPM, SECS, SWITCH }

    fun norm(v: Float) = ((v - min) / (max - min)).coerceIn(0f, 1f)
    /** Slider position to value, with small detents so it is easy to land on off, stock and round numbers. */
    fun from(n: Float): Float {
        val v = min + (max - min) * n.coerceIn(0f, 1f)
        return when {
            kind == Kind.RPM -> Math.round(v / 100f) * 100f
            kind == Kind.SECS -> Math.round(v * 10f) / 10f
            (kind == Kind.LEVEL || kind == Kind.AMOUNT) && n < 0.04f -> 0f
            kind != Kind.AMOUNT && kotlin.math.abs(n - .5f) < 0.02f -> .5f
            else -> v
        }
    }
    /** Does this car really make this sound? If so its slider reads in percent of the real thing. */
    fun real(engine: Int) = when (this) {
        TURBO, BOV -> engine in 0..3; BLOWER -> engine == 5; GEAR -> engine == 9 || engine == 11
        EXH, INTAKE, VALVES, STARTER -> engine != MY_K20; else -> false
    }
    fun def(engine: Int): Float {
        val k20 = engine == MY_K20
        return when (this) {
            TURBO -> if (k20 || real(engine)) .5f else 0f
            BOV -> if (k20) .7f else if (real(engine)) .5f else 0f
            BLOWER, GEAR -> if (real(engine)) .5f else 0f
            FLUTTER -> if (k20 || engine == 0) 1f else 0f
            BURBLE -> if (k20) .6f else BURBLES[engine]
            POPS -> if (k20) .7f else POPPY[engine]
            P_BANG -> if (k20) .6f else BANGS[engine]
            B_RPM -> 2500f; B_SECS -> 2.5f; B_TONE -> .35f; P_RPM -> 3500f
            ON_DECEL, ON_SHIFT, ON_LIMIT, P_DECEL, P_SHIFT -> 1f
            else -> .5f
        }
    }
    private companion object {
        //                    rb26  2jz  ej257  13b  f20c  cat   ls   458   lfa  gt3   v12   f1
        val BURBLES = floatArrayOf(.20f, .20f, .25f, .30f, 0f, .35f, .35f, .30f, .20f, .25f, .30f, 0f)
        val POPPY = floatArrayOf(.45f, .45f, .45f, .60f, .30f, .50f, .50f, .45f, .35f, .35f, .50f, .40f)
        val BANGS = floatArrayOf(.45f, .40f, .40f, .60f, .10f, .30f, .30f, .25f, .10f, .15f, .35f, .30f)
    }
}

/** The tabs on the TUNE page: one per sound. */
enum class SoundTab(val title: String, val level: Fx, vararg val more: Fx) {
    EXHAUST("EXHAUST", Fx.EXH, Fx.BASS, Fx.GROWL, Fx.RASP, Fx.ROUGH),
    INTAKE("INTAKE", Fx.INTAKE, Fx.I_TONE),
    TURBO("TURBO", Fx.TURBO, Fx.T_SIZE),
    BLOWOFF("BLOW-OFF", Fx.BOV, Fx.FLUTTER),
    SUPERCHARGER("SUPERCHARGER", Fx.BLOWER, Fx.S_PITCH),
    BURBLE("BURBLE", Fx.BURBLE, Fx.B_AGGRO, Fx.B_RPM, Fx.B_SECS, Fx.B_TONE, Fx.ON_DECEL, Fx.ON_SHIFT),
    POPS("POPS + BANGS", Fx.POPS, Fx.P_RATE, Fx.P_BANG, Fx.P_RPM, Fx.P_DECEL, Fx.P_SHIFT, Fx.ON_LIMIT),
    MECHANICAL("MECHANICAL", Fx.VALVES, Fx.GEAR, Fx.STARTER),
    GEARS("GEAR WHINE", Fx.GEAR);

    val all get() = listOf(level) + more
    companion object {
        fun of(engine: Int) = if (engine == MY_K20) listOf(BURBLE, POPS, TURBO, BLOWOFF, SUPERCHARGER, GEARS) else values().filter { it != GEARS }
    }
}

/**
 * Turns choppy OBD samples into the smooth rpm / throttle / load the engine simulator needs, hundreds of
 * times a second. Predicts where the revs are now instead of where they were when the adapter answered.
 * Also runs a pretend engine for the on-screen gas pedal.
 */
class SoundBrain(private val live: Live, private val store: Store) {
    // settings
    @Volatile var engine = 0
    @Volatile var realRpm = false         // false: my redline plays as their redline; true: rpm for rpm
    @Volatile var pedal = 0f              // on-screen gas, 0..1

    // outputs, read by the audio thread and the screen
    @Volatile var rpm = 0f                // rpm to simulate
    @Volatile var carRpm = 0f             // smoothed real (or pedal) rpm for the tach
    @Volatile var throttle = 0f
    @Volatile var load = 0f
    @Volatile var warm = 1f
    @Volatile var ignition = false
    @Volatile var manual = false          // pedal engine is in charge

    var car: Car = Car.DOM_SI

    // rpm tracker: position + speed, corrected by every sample
    private var x = 0.0; private var v = 0.0; private var t = 0L
    private var smooth = 0.0; private var smoothV = 0.0
    private var lastTick = 0L
    // throttle calibration, learned: a drive-by-wire plate never reads 0 or 100
    private var thrMin = store.getF("snd.thrMin", 13f); private var thrMax = store.getF("snd.thrMax", 82f)
    private var savedMin = thrMin; private var savedMax = thrMax
    private var thrS = 0.0; private var loadS = 0.0
    // pedal engine, 0 = idle, 1 = redline
    private var pf = 0.0; private var pHold = 0L; private var cut = 0.0
    private var met = false               // has the car answered since the sound was switched on?
    private var startAt = 0L              // starter sequence running since
    private val idleRpm = 780.0

    private fun track(now: Long) {
        val ts = live.at(Sig.RPM)
        if (ts != 0L && ts != t) {
            val z = live[Sig.RPM].toDouble()
            val dt = (ts - t) / 1000.0
            if (t == 0L || dt > 0.6 || dt < 0) { x = z; v = 0.0 }
            else {
                val p = x + v * dt; val r = z - p
                x = p + 0.86 * r
                v = (v + 0.55 * r / max(dt, 0.012)).coerceIn(-14000.0, 16000.0)
            }
            t = ts
        }
    }

    /** Best guess of the real rpm right now. */
    private fun predicted(now: Long): Double {
        val age = ((now - t) / 1000.0).coerceIn(0.0, 3.0)
        val tau = 0.13                                      // trust the trend for about a tenth of a second
        return max(0.0, x + v * tau * (1 - exp(-min(age, 0.5) / tau)))
    }

    /** Plays a start-up: starter, catch, flare, settle. */
    fun crank(now: Long) { startAt = if (ENGINES[engine].fxOnly) 0L else now }

    fun tick(now: Long) {
        val dt = if (lastTick == 0L) 0.005 else ((now - lastTick) / 1000.0).coerceIn(0.0, 0.1)
        lastTick = now
        track(now)
        val fresh = t != 0L && now - t < 1200
        val e = ENGINES[engine]
        if (fresh) met = true

        // ---- throttle and manifold from the car
        var th = 0.0; var ld = 0.0
        if (fresh) {
            val raw = live[Sig.THROTTLE]
            if (!raw.isNaN()) {
                if (x > 500) {
                    if (raw < thrMin) thrMin += (raw - thrMin) * 0.02f else if (raw < thrMin + 4f && x < 1500) thrMin += (raw - thrMin) * 0.0004f
                    if (raw > thrMax) thrMax = raw
                }
                th = ((raw - thrMin - 1.2) / (thrMax - thrMin - 3.0)).coerceIn(0.0, 1.0)
            }
            val rn = ((x - idleRpm) / (car.redline - idleRpm)).coerceIn(0.0, 1.0)
            // what the manifold will do for this throttle, used while the slower MAP reading catches up
            val guess = (th.pow(0.75) / (0.28 + 0.72 * rn)).coerceIn(0.0, 1.0)
            val map = live.fresh(Sig.MAP, now, 1500); val baro = live[Sig.BARO].let { if (it.isNaN()) 99f else it }
            ld = if (map.isNaN()) guess else {
                val m = ((map - 27.0) / (baro - 27.0)).coerceIn(0.0, 1.0)
                val lag = if (live.at(Sig.THROTTLE) - live.at(Sig.MAP) > 25) 0.6 else 0.35
                m + (guess - m) * lag
            }
            val cool = live[Sig.COOLANT]; warm = if (cool.isNaN()) 1f else ((cool - 15f) / 50f).coerceIn(0f, 1f)
        }
        val kT = 1 - exp(-dt / 0.018); val kL = 1 - exp(-dt / 0.030)
        thrS += (th - thrS) * kT; loadS += (ld - loadS) * kL

        // ---- second-order smoothing hides the corrections without adding noticeable lag
        val target = if (fresh) predicted(now) else 0.0
        val w = if (fresh) 55.0 else 5.0
        val steps = max(1, (dt / 0.004).toInt()); val h = dt / steps
        repeat(steps) { smoothV += (w * w * (target - smooth) - 2 * w * smoothV) * h; smooth += smoothV * h }
        if (smooth < 0) { smooth = 0.0; smoothV = 0.0 }

        // ---- pedal engine: free-revs when you press it, takes over until it settles
        val p = pedal.toDouble()
        if (p > 0.01) { if (!manual) { manual = true; pf = if (fresh) ((smooth - idleRpm) / (car.redline - idleRpm)).coerceIn(0.0, 1.0) else pf }; pHold = now }
        if (!met && !manual) { manual = true; pHold = now }      // no car yet: idle on its own so there's something to hear
        if (manual) {
            if (pf > 1.015) cut = 0.055
            cut -= dt
            val drive = if (cut > 0) 0.0 else p
            pf += (drive * 3.4 * (1.12 - 0.5 * pf) - (1 - drive) * (1.05 * pf + 0.16) - drive * 0.25 * pf) * dt
            if (pf < 0) pf = 0.0
            if (p <= 0.01 && pf <= 0.01 && met && now - pHold > (if (fresh) 1200 else 20_000)) manual = false
        }

        if (manual) {
            carRpm = (idleRpm + pf * (car.redline - idleRpm)).toFloat()
            throttle = (if (cut > 0) 0.9 * p else p).toFloat()
            load = (if (p > 0.01) 0.15 + 0.85 * p.pow(0.7) * (1.0 - 0.25 * pf) else 0.05).toFloat()
            rpm = (e.idle + pf * (e.redline - e.idle)).toFloat(); ignition = true; if (!fresh) warm = 1f
        } else {
            carRpm = smooth.toFloat(); throttle = thrS.toFloat(); load = loadS.toFloat()
            rpm = mapRpm(smooth, e).toFloat()
            ignition = smooth > 380
        }
        val st = (now - startAt) / 1000.0
        if (startAt != 0L && st >= 0) {
            val spin = min(230.0, e.idle * 0.28); val run = if (rpm > e.idle * 0.7f) rpm.toDouble() else 0.0
            when {
                run == 0.0 || st > 2.6 -> startAt = 0L                    // car isn't running: nothing to start
                st < 0.85 -> { rpm = (spin * min(1.0, st / 0.12)).toFloat(); ignition = false; throttle = 0.1f; load = 0.35f }
                else -> {
                    val u = st - 0.85; val flare = e.idle * (1.0 + 0.95 * exp(-u / 0.45)); val up = min(1.0, u / 0.22)
                    rpm = (spin + (max(run, flare) - spin) * up).toFloat(); ignition = true
                    load = max(load, (0.5 * exp(-u / 0.35)).toFloat()); throttle = max(throttle, (0.3 * exp(-u / 0.3)).toFloat())
                }
            }
        }
        if (now % 64L == 0L && (kotlin.math.abs(thrMin - savedMin) > 0.5f || kotlin.math.abs(thrMax - savedMax) > 0.5f)) {
            savedMin = thrMin; savedMax = thrMax; store.putF("snd.thrMin", thrMin); store.putF("snd.thrMax", thrMax)
        }
    }

    private fun mapRpm(r: Double, e: EngineInfo): Double {
        if (realRpm) return r
        if (r < idleRpm) return r / idleRpm * e.idle
        return min(e.redline * 1.035, e.idle + (r - idleRpm) / (car.redline - idleRpm) * (e.redline - e.idle))
    }

    fun reset() { x = 0.0; v = 0.0; t = 0L; smooth = 0.0; smoothV = 0.0; pf = 0.0; manual = false; lastTick = 0L; thrS = 0.0; loadS = 0.0; met = false; startAt = 0L }
}
