package com.redline.hu.core

/** One car the gauges are tuned for. Everything the math needs lives here. */
data class Car(
    val id: String,
    val name: String,          // short name shown on the gauges ("Dom SI")
    val full: String,          // "2007 Civic Si (FA5)"
    val redline: Int,          // tach redline, rpm
    val limiter: Int,          // fuel cut, rpm
    val tachMax: Int,          // top of the tach scale, rpm
    val vtec: Int,             // VTEC crossover rpm, 0 = no VTEC alert
    val turbo: Boolean,
    val gears: DoubleArray,    // gear ratios 1st..6th
    val finalDrive: Double,
    val tireCirc: Double,      // rolling circumference, metres
    val massKg: Double,        // car + driver
    val cdA: Double,           // drag coefficient x frontal area, m^2
    val displacementL: Double, // for speed-density airflow when the car has no MAF
    val ve: Double,            // volumetric efficiency guess for speed-density
    val drivetrainLoss: Double,
    val boostMin: Double,      // boost dial scale, psi
    val boostMax: Double,
) {
    /** Road speed (m/s) per engine rpm in a gear. */
    fun msPerRpm(gear: Int): Double = tireCirc / (60.0 * gears[gear - 1] * finalDrive)

    companion object {
        // 2007 Honda Civic Si sedan, K20Z3, 6MT, 215/45R17
        val DOM_SI = Car(
            id = "dom_si", name = "Dom SI", full = "2007 Civic Si (FA5)",
            redline = 8000, limiter = 8300, tachMax = 9000, vtec = 5800, turbo = false,
            gears = doubleArrayOf(3.267, 2.130, 1.517, 1.147, 0.921, 0.738), finalDrive = 4.764,
            tireCirc = 1.964, massKg = 1290.0 + 80.0, cdA = 0.31 * 2.08,
            displacementL = 1.998, ve = 0.88, drivetrainLoss = 0.12,
            boostMin = -15.0, boostMax = 25.0,
        )
        // 2023 Honda Civic Type R, K20C1 turbo, 6MT, 265/30R19
        val DAD_R = Car(
            id = "dad_r", name = "Dad R", full = "2023 Civic Type R (FL5)",
            redline = 7000, limiter = 7200, tachMax = 8000, vtec = 0, turbo = true,
            gears = doubleArrayOf(3.625, 2.115, 1.529, 1.125, 0.911, 0.734), finalDrive = 4.105,
            tireCirc = 2.016, massKg = 1430.0 + 80.0, cdA = 0.30 * 2.20,
            displacementL = 1.996, ve = 0.95, drivetrainLoss = 0.13,
            boostMin = -15.0, boostMax = 25.0,
        )
        val ALL = listOf(DOM_SI, DAD_R)
        fun byId(id: String?) = ALL.firstOrNull { it.id == id } ?: DOM_SI
    }
}
