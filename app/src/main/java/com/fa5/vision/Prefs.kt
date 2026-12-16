package com.fa5.vision

import android.content.Context
import android.content.SharedPreferences
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** All user settings, persisted in SharedPreferences. Reads are cheap (in-memory map). */
class Prefs(ctx: Context) {
    val sp: SharedPreferences = ctx.getSharedPreferences("fa5vision", Context.MODE_PRIVATE)

    private fun bool(key: String, def: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Boolean = sp.getBoolean(key, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) { sp.edit().putBoolean(key, value).apply() }
    }
    private fun int(key: String, def: Int) = object : ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Int = sp.getInt(key, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) { sp.edit().putInt(key, value).apply() }
    }
    private fun float(key: String, def: Float) = object : ReadWriteProperty<Any?, Float> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Float = sp.getFloat(key, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Float) { sp.edit().putFloat(key, value).apply() }
    }
    private fun str(key: String, def: String) = object : ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): String = sp.getString(key, def) ?: def
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) { sp.edit().putString(key, value).apply() }
    }

    // ---- source ----
    var sourceType by str("sourceType", "rtsp")      // rtsp | mjpeg | camera | file
    var streamUrl by str("streamUrl", "")
    var cameraId by str("cameraId", "")
    var fileUri by str("fileUri", "")
    var novatekWake by bool("novatekWake", true)
    var forceTcp by bool("forceTcp", false)
    /** "lite" = built-in forgiving RTSP player, "exo" = Media3 ExoPlayer (backup). */
    var rtspEngine by str("rtspEngine", "lite")

    // ---- cameras: streamUrl is the FRONT stream ----
    var rearUrl by str("rearUrl", "")
    var activeCam by str("activeCam", "front")      // front | rear
    var camSetupDone by bool("camSetupDone", false)
    var lvPar by int("lvPar", -1)           // Novatek live view size option that gave the biggest picture
    var lvTuned by bool("lvTuned", false)
    var camButton by bool("camButton", false)  // cameras picked with the dashcam's own view button
    /** Optional HTTP commands that switch a single-stream cam's live view (filled in once known). */
    var frontCmd by str("frontCmd", "")
    var rearCmd by str("rearCmd", "")

    // ---- dashcam Wi-Fi + startup ----
    var autoConnect by bool("autoConnect", true)
    var camSsid by str("camSsid", "")
    var camPass by str("camPass", "12345678")
    var autoStart by bool("autoStart", true)
    var askedOverlay by bool("askedOverlay", false)
    /** App the CARPLAY button jumps to (the head unit's CarPlay / phone-link app). */
    var switchPkg by str("switchPkg", "")

    // ---- features ----
    var showObjects by bool("showObjects", true)
    var showLanes by bool("showLanes", true)
    var platesOn by bool("platesOn", true)

    // ---- detector ----
    var detConf by float("detConf", 0.35f)
    var detWidth by int("detWidth", 512)             // 384 | 448 | 512 (height follows 16:9)
    var threads by int("threads", 4)
    var nnapi by bool("nnapi", false)
    var captureWidth by int("captureWidth", 1280)    // size frames are pulled from the stream at

    // ---- plates ----
    var plateMinConf by float("plateMinConf", 0.68f)
    var plateEveryN by int("plateEveryN", 1)

    // ---- lane calibration (fractions of the frame) ----
    var laneCx by float("laneCx", 0.50f)
    var laneTop by float("laneTop", 0.62f)
    var laneBottom by float("laneBottom", 0.86f)
    var laneTopHW by float("laneTopHW", 0.07f)
    var laneBotHW by float("laneBotHW", 0.42f)
    var showCalib by bool("showCalib", false)

    // ---- alerts ----
    var fcw by bool("fcw", true)
    var ldw by bool("ldw", true)
    var sound by bool("sound", true)
    var ldwMinMph by int("ldwMinMph", 25)

    val rear: Boolean get() = activeCam == "rear"

    /** URL for the camera currently selected (rear falls back to the front stream on single-stream cams). */
    fun currentUrl(): String = if (rear && rearUrl.isNotEmpty()) rearUrl else streamUrl

    /** Detector input (w, h). Height = 16:9 of width, rounded up to a multiple of 32. */
    fun detSize(): IntArray {
        val w = detWidth
        val h = ((w * 9 / 16 + 31) / 32) * 32
        return intArrayOf(w, h)
    }

    fun resetLaneCalib() {
        laneCx = 0.50f; laneTop = 0.62f; laneBottom = 0.86f; laneTopHW = 0.07f; laneBotHW = 0.42f
    }
}
