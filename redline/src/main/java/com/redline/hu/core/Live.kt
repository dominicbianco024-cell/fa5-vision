package com.redline.hu.core

/** Every live signal the app knows. Values are stored metric (km/h, °C, kPa); the UI converts. */
enum class Sig(val label: String, val kind: Kind, val min: Float, val max: Float) {
    RPM("RPM", Kind.RPM, 0f, 9000f),
    SPEED("SPEED", Kind.SPEED, 0f, 260f),
    THROTTLE("THROTTLE", Kind.PCT, 0f, 100f),
    PEDAL("PEDAL", Kind.PCT, 0f, 100f),
    LOAD("LOAD", Kind.PCT, 0f, 100f),
    ABS_LOAD("ABS LOAD", Kind.PCT, 0f, 200f),
    MAP("MAP", Kind.KPA, 0f, 260f),
    BARO("BARO", Kind.KPA, 70f, 105f),
    COOLANT("COOLANT", Kind.TEMP, -20f, 120f),
    IAT("INTAKE", Kind.TEMP, -20f, 80f),
    AMBIENT("AMBIENT", Kind.TEMP, -20f, 50f),
    OIL("OIL", Kind.TEMP, -20f, 140f),
    CAT("CAT TEMP", Kind.TEMP, 0f, 900f),
    TIMING("TIMING", Kind.DEG, -10f, 50f),
    STFT("FUEL TRIM S", Kind.TRIM, -25f, 25f),
    LTFT("FUEL TRIM L", Kind.TRIM, -25f, 25f),
    MAF("AIRFLOW", Kind.GPS, 0f, 200f),
    FUEL("FUEL LEVEL", Kind.PCT, 0f, 100f),
    ECU_V("ECU VOLTS", Kind.VOLT, 10f, 16f),
    BATT_V("BATTERY", Kind.VOLT, 10f, 16f),
    LAMBDA("CMD AFR", Kind.LAMBDA, 0.6f, 1.4f),
    O2S1("O2 FRONT", Kind.O2, 0f, 1.1f),
    O2S2("O2 REAR", Kind.O2, 0f, 1.1f),
    RUNTIME("RUN TIME", Kind.SECS, 0f, 3600f),
    DIST_CLR("SINCE CLEAR", Kind.DIST, 0f, 2000f),
    WARMUPS("WARM-UPS", Kind.COUNT, 0f, 255f),
    FUEL_STATUS("FUEL LOOP", Kind.COUNT, 0f, 16f);

    enum class Kind { RPM, SPEED, PCT, KPA, TEMP, DEG, TRIM, GPS, VOLT, LAMBDA, O2, SECS, DIST, COUNT }
}

class Dtc(val code: String, val status: String) // status: Stored / Pending / Permanent

/** Smog readiness monitor. */
class Monitor(val name: String, val supported: Boolean, val complete: Boolean)

/**
 * Shared live state. The OBD (or demo) thread writes, the UI thread reads. Single float
 * writes are atomic on the JVM, so no locks on the hot path.
 */
class Live {
    private val v = FloatArray(Sig.values().size) { Float.NaN }
    private val t = LongArray(Sig.values().size)
    @Volatile var seq = 0L

    operator fun get(s: Sig): Float = v[s.ordinal]
    fun at(s: Sig): Long = t[s.ordinal]
    fun has(s: Sig): Boolean = !v[s.ordinal].isNaN()
    /** Value if it was updated within maxAgeMs, else NaN. */
    fun fresh(s: Sig, now: Long, maxAgeMs: Long = 4000): Float =
        if (now - t[s.ordinal] <= maxAgeMs) v[s.ordinal] else Float.NaN

    fun put(s: Sig, value: Float, now: Long) {
        v[s.ordinal] = value; t[s.ordinal] = now; seq++
    }
    fun clear() { v.fill(Float.NaN); t.fill(0L); seq++ }

    // Diagnostics, replaced as whole lists so readers never see half a list.
    @Volatile var mil: Boolean? = null
    @Volatile var dtcCount: Int = -1
    @Volatile var dtcs: List<Dtc> = emptyList()
    @Volatile var dtcsReadAt: Long = 0L
    @Volatile var monitors: List<Monitor> = emptyList()
    @Volatile var supported: Set<Int> = emptySet()
}
