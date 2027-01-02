package com.fa5.home

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import com.redline.hu.snd.ENGINES
import com.redline.hu.snd.Fx
import com.redline.hu.snd.SoundBrain

internal object EngineNative {
    val ok: Boolean = try { System.loadLibrary("fa5engine"); true } catch (_: Throwable) { false }
    @JvmStatic external fun create(): Long
    @JvmStatic external fun destroy(h: Long)
    @JvmStatic external fun engine(h: Long, i: Int)
    @JvmStatic external fun live(h: Long, rpm: Float, own: Float, thr: Float, load: Float, warm: Float, ign: Boolean)
    @JvmStatic external fun mix(h: Long, vol: Float, mix: Float, loud: Float, steps: Int)
    @JvmStatic external fun fx(h: Long, v: FloatArray)
    @JvmStatic external fun render(h: Long, out: FloatArray, frames: Int)
    @JvmStatic external fun read(h: Long, out: FloatArray): Int
    @JvmStatic external fun quickCores(): Int
    @JvmStatic external fun usbOpen(fd: Int, desc: ByteArray?, full: Boolean): Long
    @JvmStatic external fun usbWrite(h: Long, buf: FloatArray, frames: Int): Int
    @JvmStatic external fun usbText(h: Long): String
    @JvmStatic external fun usbClose(h: Long)
}

/** Plays the simulated engine. One thread: read the car, simulate 5 ms of sound, hand it to the speaker. */
class EngineAudio(private val ctx: Context, private val sp: SharedPreferences, private val brain: SoundBrain) {
    @Volatile var volume = sp.getFloat("snd.vol2", 1f)
    /** 0 natural, 1 pushed for a small speaker, 2 everything for reach: deep bass traded for the range that carries, JBL's USB volume full. */
    @Volatile var loud = sp.getInt("snd.loudness", if (sp.getBoolean("snd.loud", true)) 1 else 0).coerceIn(0, 2); private set
    fun louder() { val was = loud; loud = (loud + 1) % 3; sp.edit().putInt("snd.loudness", loud).apply(); if (was == 2 || loud == 2) wake = true }
    @Volatile var mix = sp.getFloat("snd.mix", 0.8f)

    /** Every sound's settings, per car, indexed by [Fx]. */
    private val tunes = Array(ENGINES.size) { i -> FloatArray(Fx.values().size) { val f = Fx.values()[it]; sp.getFloat("tune.$i.${f.key}", f.def(i)) } }
    /** Settings of the car that is picked right now. */
    val fx: FloatArray get() = tunes[brain.engine]

    @Volatile var level = 0f; private set
    @Volatile var spool = 0f; private set
    @Volatile var fired = 0
    @Volatile var error = ""; private set
    @Volatile var cpu = 0f; private set
    @Volatile var outName = ""; private set
    @Volatile var running = false; private set

    /** Something the driver should know that isn't fatal: sound going somewhere other than asked. */
    @Volatile var note = ""; private set

    // ------------------------------------------------------------------ where it plays

    /** 0 the JBL over USB, 1 the car's speakers, 2 both with the JBL in front, 3 another output picked from Android's list. */
    @Volatile var to = sp.getInt("snd.to", JBL); private set
    fun sendTo(i: Int) { to = i; hop = 0; blocked = false; wake = true; sp.edit().putInt("snd.to", i).apply() }
    /** How loud the car's speakers are next to the JBL when both play. */
    @Volatile var carLevel = sp.getFloat("snd.car", 0.5f); private set
    fun setCar(v: Float) { carLevel = v; sp.edit().putFloat("snd.car", v).apply() }
    /** Drive the JBL with this app's own USB driver. Off = let Android do it. */
    @Volatile var direct = sp.getBoolean("snd.direct", true); private set
    fun useDirect(on: Boolean) { direct = on; blocked = false; wake = true; sp.edit().putBoolean("snd.direct", on).apply() }
    @Volatile var usbInfo = ""; private set
    @Volatile private var wake = false
    @Volatile private var blocked = false       // the driver couldn't take the speaker; try again after a replug
    val usb = UsbSpeaker(ctx) { blocked = false; hop = 0; wake = true }
    /** The speaker is plugged in but Android hasn't been told this app may use it. */
    fun needsOk() = (to == JBL || to == BOTH) && direct && usb.find()?.let { !usb.allowed(it) } == true

    /** Head units differ in which sounds they let out of their own speakers. The sound test finds one that works. */
    class Way(val usage: Int, val float: Boolean, val fast: Boolean, val focus: Boolean)
    val ways = listOf(
        Way(AudioAttributes.USAGE_MEDIA, true, true, false),
        Way(AudioAttributes.USAGE_MEDIA, false, false, false),
        Way(AudioAttributes.USAGE_MEDIA, false, false, true),
        Way(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, false, false, true),
        Way(AudioAttributes.USAGE_ALARM, false, false, true),
    )
    /** Ways to the car's own speakers, best bet first: exactly what a music app does, then each output by name, then as navigation. */
    class CarRoute(val name: String, val way: Way, val pick: EngineAudio.() -> AudioDeviceInfo?)
    val carRoutes = listOf(
        CarRoute("like a music app", ways[2]) { null },
        CarRoute("head unit speakers", ways[2]) { speaker() },
        CarRoute("the unit's own output", ways[2]) { outputs().firstOrNull { !isUsb(it) && it.type !in KNOWN } },
        CarRoute("AUX / line out", ways[2]) { outputs().firstOrNull { it.type == AudioDeviceInfo.TYPE_AUX_LINE || it.type == AudioDeviceInfo.TYPE_LINE_ANALOG || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET } },
        CarRoute("like navigation", ways[3]) { null },
        CarRoute("like an alarm", ways[4]) { null },
    )
    @Volatile var carRoute = sp.getInt("snd.carroute", 0).coerceIn(0, 5); private set
    fun useCarRoute(i: Int) { carRoute = i; hop = 0; wake = true; sp.edit().putInt("snd.carroute", i).apply() }
    @Volatile private var carInfo = ""
    private val fallback = listOf(1, 5, 4, 2, 3)
    @Volatile private var hop = 0
    private fun carNow() = if (hop == 0) carRoutes[carRoute] else carRoutes[fallback[(hop - 1).coerceAtMost(fallback.size - 1)]]
    private fun nextRoute(): Boolean { if (hop >= fallback.size) return false; hop++; if (fallback[hop - 1] == carRoute) return nextRoute(); return true }
    fun usbLeftAlone() = try { android.provider.Settings.Secure.getInt(ctx.contentResolver, "usb_audio_automatic_routing_disabled", 0) == 1 } catch (_: Exception) { false }
    fun androidHasJbl() = outputs().any { isUsb(it) }

    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var thread: Thread? = null
    private var focus: AudioFocusRequest? = null

    fun save() {
        val e = sp.edit().putFloat("snd.vol2", volume).putFloat("snd.mix", mix); val i = brain.engine
        for (f in Fx.values()) { val k = "tune.$i.${f.key}"; if (tunes[i][f.ordinal] == f.def(i)) e.remove(k) else e.putFloat(k, tunes[i][f.ordinal]) }
        e.apply()
    }
    /** Back to the real car: one sound, or everything. */
    fun resetFx(only: List<Fx> = Fx.values().toList()) { val i = brain.engine; for (f in only) tunes[i][f.ordinal] = f.def(i); save() }

    fun start() {
        if (running) return
        if (!EngineNative.ok) { error = "SOUND ENGINE DIDN'T LOAD"; return }
        running = true; error = ""
        usb.find()?.let { if (needsOk()) usb.ask(it) }
        thread = Thread({ loop() }, "engine-audio").apply { start() }
    }

    fun stop() {
        if (!running) return
        running = false
        try { thread?.join(600) } catch (_: InterruptedException) { }
        thread = null; level = 0f; fired = 0
        dropFocus(); note = ""
    }

    private fun takeFocus(w: Way) {
        val r = AudioFocusRequest.Builder(if (w.focus) AudioManager.AUDIOFOCUS_GAIN else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs(w)).setOnAudioFocusChangeListener { }.build()
        focus = r; focusOk = am.requestAudioFocus(r) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private var focusOk = false
    private fun dropFocus() { focus?.let { if (Build.VERSION.SDK_INT >= 26) am.abandonAudioFocusRequest(it) }; focus = null }

    private fun attrs(w: Way) = AudioAttributes.Builder().setUsage(w.usage).setContentType(if (w.usage == AudioAttributes.USAGE_MEDIA) AudioAttributes.CONTENT_TYPE_MUSIC else AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    /** A USB speaker gets its own volume setting in Android, and some units leave it at zero with no way to see it. */
    private fun raise() {
        try { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) { }
        try { am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0) } catch (_: Exception) { }
    }
    private fun isUsb(d: AudioDeviceInfo?) = d != null && (d.type == AudioDeviceInfo.TYPE_USB_DEVICE || d.type == AudioDeviceInfo.TYPE_USB_HEADSET || d.type == AudioDeviceInfo.TYPE_USB_ACCESSORY)
    fun volumeText(): String = try { "${am.getStreamVolume(AudioManager.STREAM_MUSIC)} of ${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}" } catch (_: Exception) { "?" }

    // ------------------------------------------------------------------ sound test

    private fun beeps(n: Int): FloatArray {
        val on = RATE * 13 / 100; val off = RATE * 15 / 100; val lead = RATE * 3 / 10
        val f = FloatArray(((lead + n * (on + off) + RATE / 4) / FRAMES + 1) * FRAMES * 2)
        for (b in 0 until n) for (k in 0 until on) {
            val at = lead + b * (on + off) + k; val env = minOf(1f, k / 240f, (on - k) / 240f)
            val v = (Math.sin(2 * Math.PI * 660 * k / RATE) * 0.5 * env).toFloat(); f[at * 2] = v; f[at * 2 + 1] = v
        }
        return f
    }
    /** 1 beep: JBL by this app's driver. 2: JBL by Android. 3, 4, 5: the car's speakers, three ways. Call off the main thread. */
    fun test(say: (String) -> Unit) {
        stop()
        val d = usb.find()
        say("1: " + if (d == null) "no USB speaker found" else if (!usb.allowed(d)) "not allowed to use ${usb.name(d)}" else try {
            val c = usb.open(d)
            if (c == null) "couldn't open ${usb.name(d)}" else try {
                val u = EngineNative.usbOpen(c.fileDescriptor, c.rawDescriptors, loud == 2)
                if (u == 0L) EngineNative.usbText(0) else {
                    val f = beeps(1); val b = FloatArray(FRAMES * 2); var r = 0; var i = 0
                    while (i < f.size && r >= 0) { System.arraycopy(f, i, b, 0, b.size); r = EngineNative.usbWrite(u, b, FRAMES); i += b.size }
                    val t = EngineNative.usbText(u); EngineNative.usbClose(u); usbInfo = t; if (r < 0) "stopped ($r), $t" else "straight to ${usb.name(d)}, $t"
                }
            } finally { c.close() }
        } catch (e: Throwable) { e.message ?: e.javaClass.simpleName })
        Thread.sleep(if (d == null) 200 else 1800)          // the head unit needs a moment to find the speaker again
        val dev = outputs().firstOrNull { isUsb(it) }
        if (dev == null) say("2: Android sees no USB speaker") else { raise(); viaAndroid(2, ways[1], dev, say) }
        val hold = Hold()
        try {
            for ((i, c) in carRoutes.withIndex()) {
                val out = c.pick(this)
                if (out == null && i in 1..3) say("${i + 3}: ${c.name}, this unit has none") else { notMuted(c.way); viaAndroid(i + 3, c.way, out ?: if (i != 5 && outputs().any { isUsb(it) }) speaker() else null, say) }
            }
        } finally { hold.release() }
    }
    private fun viaAndroid(n: Int, w: Way, dev: AudioDeviceInfo?, say: (String) -> Unit) {
        var t: AudioTrack? = null
        try {
            if (w.focus) takeFocus(w)
            t = open(w); if (dev != null) t.preferredDevice = dev
            t.play()
            val f = beeps(n); val p = ShortArray(f.size) { (f[it] * 32767).toInt().toShort() }; val half = RATE / 5 * 2
            t.write(p, 0, half); Thread.sleep(60); say("$n: " + (t.routedDevice?.let { label(it) } ?: "nowhere") + if (w.focus && !focusOk) " (unit refused focus)" else ""); t.write(p, half, p.size - half)
            Thread.sleep(600)
        } catch (e: Exception) { say("$n: refused (${e.message ?: e.javaClass.simpleName})"); Thread.sleep(400) }
        finally { try { t?.stop(); t?.release() } catch (_: Exception) { }; dropFocus() }
    }

    // ------------------------------------------------------------------ where the sound comes out

    fun outputs(): List<AudioDeviceInfo> = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .filter { it.type !in setOf(AudioDeviceInfo.TYPE_TELEPHONY, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_REMOTE_SUBMIX) }

    fun label(d: AudioDeviceInfo): String {
        val n = d.productName?.toString()?.trim().orEmpty()
        return when (d.type) {
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB audio" + if (n.isNotEmpty()) ": $n" else ""
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth: ${n.ifEmpty { "speaker" }}  (revs will lag)"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_AUX_LINE -> "AUX / line out"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUS -> "Head unit speakers and RCAs"
            AudioDeviceInfo.TYPE_HDMI -> "HDMI"
            else -> n.ifEmpty { "Output ${d.type}" }
        }
    }
    private fun key(d: AudioDeviceInfo) = "${d.type}|${d.productName}"
    fun choose(d: AudioDeviceInfo?) { sp.edit().putString("snd.out", d?.let { key(it) } ?: "").apply(); sendTo(OTHER) }
    fun chosen(): String = sp.getString("snd.out", "") ?: ""
    fun isChosen(d: AudioDeviceInfo) = key(d) == chosen()

    private fun speaker(): AudioDeviceInfo? { val o = outputs(); return o.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: o.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUS } }
    /** Null lets the head unit choose, which is right as long as it can't choose the USB speaker. */
    private fun carDevice(): AudioDeviceInfo? { val c = carNow(); return c.pick(this) ?: if (c.way.usage != AudioAttributes.USAGE_ALARM && outputs().any { isUsb(it) }) speaker() else null }

    /** The unit's own volume sits at zero for the speakers on some units after a USB speaker was in charge. */
    private fun notMuted(w: Way) { val st = if (w.usage == AudioAttributes.USAGE_ALARM) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC; try { if (am.getStreamVolume(st) == 0) { am.adjustStreamVolume(st, AudioManager.ADJUST_UNMUTE, 0); if (am.getStreamVolume(st) == 0) am.setStreamVolume(st, am.getStreamMaxVolume(st) / 2, 0) } } catch (_: Exception) { } }

    /** Takes the JBL away from Android without playing on it, so everything else goes back to the car's speakers. */
    private inner class Hold {
        private var c: android.hardware.usb.UsbDeviceConnection? = null; private var u = 0L
        init { usb.find()?.let { d -> if (direct && usb.allowed(d)) { c = usb.open(d); c?.let { u = EngineNative.usbOpen(it.fileDescriptor, it.rawDescriptors, false) } } }; if (u != 0L) usbGone { true } }
        fun release() { if (u != 0L) EngineNative.usbClose(u); u = 0L; c?.close(); c = null }
    }
    /** Android takes a moment to notice the JBL is no longer its to play on. */
    private fun usbGone(go: () -> Boolean) { for (i in 0 until 10) { if (!go() || outputs().none { isUsb(it) }) break; Thread.sleep(100) }; if (go()) Thread.sleep(150) }

    /** What Android should play through, when it is Android doing the playing. */
    private fun wanted(): AudioDeviceInfo? = when (to) {
        CAR -> carDevice()
        OTHER -> outputs().firstOrNull { key(it) == chosen() }
        else -> outputs().firstOrNull { isUsb(it) } ?: carDevice()
    }
    private var raisedFor = -1
    private fun route(t: AudioTrack) {
        val d = wanted()
        if (t.preferredDevice?.id != d?.id) t.preferredDevice = d
        if (isUsb(d)) { if (raisedFor != d!!.id) { raisedFor = d.id; raise() } } else raisedFor = -1
        val real = t.routedDevice                    // say where the sound really goes, not where it was asked to go
        outName = short(real ?: d)
        if (why.isNotEmpty()) note = why
        else if ((to == JBL || to == BOTH) && !isUsb(d)) note = "JBL NOT FOUND ON USB, USING CAR SPEAKERS"
        else note = if (d != null && real != null && real.id != d.id) "HEAD UNIT WON'T SEND SOUND TO ${short(d)}" else ""
    }
    private fun short(d: AudioDeviceInfo?) = when (d?.type) {
        null, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUS -> "CAR"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB AUDIO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH"
        else -> "AUX"
    }

    // ------------------------------------------------------------------ audio thread

    private fun open(w: Way, float: Boolean = w.float): AudioTrack {
        val enc = if (float) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT
        val frame = if (float) 8 else 4
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, enc).coerceAtLeast(FRAMES * 4 * frame)
        return AudioTrack.Builder().setAudioAttributes(attrs(w))
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(enc).build())
            .setBufferSizeInBytes(min * 2).setTransferMode(AudioTrack.MODE_STREAM)
            .apply { if (w.fast) setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY) }.build()
            .also { if (it.state != AudioTrack.STATE_INITIALIZED) { it.release(); throw IllegalStateException("no audio output") } }
    }

    private var busy = 0.0
    @Volatile private var why = ""              // why the JBL isn't being driven directly
    private val info = FloatArray(2)

    /** The next 5 ms of engine. */
    private fun next(h: Long, buf: FloatArray) {
        val t0 = System.nanoTime()
        brain.tick(System.currentTimeMillis())
        EngineNative.engine(h, brain.engine)
        EngineNative.live(h, brain.rpm, brain.carRpm, brain.throttle, brain.load, brain.warm, brain.ignition)
        EngineNative.mix(h, volume, mix, loud.toFloat(), if (lite) 0 else 1)
        EngineNative.fx(h, fx)
        EngineNative.render(h, buf, FRAMES)
        fired = fired or EngineNative.read(h, info); level = info[0]; spool = info[1]
        busy += ((System.nanoTime() - t0) / BLOCK_NS - busy) * 0.02
        // running out of processor sounds like stutter, so step down to the lighter model well before that
        if (brain.engine != liteFor) { liteFor = brain.engine; lite = false; hot = 0; busy = minOf(busy, 0.5) }
        hot = if (busy > 0.78) hot + 1 else 0
        if (hot > 90) lite = true
    }
    /** The lighter engine model is on because this unit's processor can't keep up with the full one. */
    @Volatile var lite = false; private set
    private var liteFor = -1; private var hot = 0; private var cores = 0
    fun details() = "Engine: ${ENGINES[brain.engine].code}${if (lite) ", light model" else ""}\nProcessor: ${(busy * 100).toInt()}% of one core ($cores fast cores)\nPlaying on: $outName\n$usbInfo\n${if (carInfo.isEmpty()) "" else "Car speakers: $carInfo\\n"}USB routing: ${if (usbLeftAlone()) "freed (good)" else "still auto"}, Android ${if (androidHasJbl()) "holds" else "released"} JBL\nAndroid volume: ${volumeText()}\n${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"


    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        cores = try { EngineNative.quickCores() } catch (_: Throwable) { 0 }
        busy = 0.0; lite = false; hot = 0; liteFor = -1
        val h = EngineNative.create()
        try {
            while (running) {                        // one pass per opened output; plugging, unplugging or picking another lands back here
                wake = false; why = ""
                val d = if (to == JBL || to == BOTH) usb.find() else null
                var played = false
                if (d != null && direct) {
                    if (!usb.allowed(d)) why = "TAP OUT, THEN JBL, AND ALLOW IT"
                    else if (blocked) why = lastWhy
                    else played = toUsb(h, d)
                }
                if (!played && running) toAndroid(h)
                if (running) Thread.sleep(120)
            }
        } catch (e: Throwable) {
            error = (e.message ?: e.javaClass.simpleName).uppercase()
            running = false
        } finally {
            EngineNative.destroy(h)
        }
    }

    private var lastWhy = ""; private var flops = 0
    private fun block(reason: String): Boolean { lastWhy = reason.uppercase(); why = lastWhy; blocked = true; return false }

    /** Straight to the speaker. False if it couldn't be opened, so Android gets a go instead. */
    private fun toUsb(h: Long, d: android.hardware.usb.UsbDevice): Boolean {
        val c = usb.open(d) ?: return block("couldn't open the JBL, replug it")
        var u = 0L; var car: CarFeed? = null; val t0 = System.currentTimeMillis(); var r = 0
        try {
            u = EngineNative.usbOpen(c.fileDescriptor, c.rawDescriptors, loud == 2)
            if (u == 0L) return block(EngineNative.usbText(0))
            usbInfo = EngineNative.usbText(u); note = ""
            outName = if (to == BOTH) "JBL + CAR" else "JBL"
            if (to == BOTH) car = CarFeed()
            val buf = FloatArray(FRAMES * 2); var n = 0
            while (running && !wake && r >= 0) {
                next(h, buf); car?.put(buf)
                r = EngineNative.usbWrite(u, buf, FRAMES)
                if (++n % 128 == 0) { cpu = busy.toFloat(); usbInfo = EngineNative.usbText(u) }
            }
        } finally {
            car?.stop(); if (u != 0L) EngineNative.usbClose(u); c.close()
        }
        if (r < 0 && System.currentTimeMillis() - t0 < 3000) { if (++flops >= 3) { flops = 0; return block("JBL stopped taking sound ($r), replug it") } } else flops = 0
        return true
    }

    /** The car's speakers, playing along behind the JBL. Each has its own clock, so this one is nudged to keep step. */
    private inner class CarFeed {
        private val ring = FloatArray(CAP * 2); @Volatile private var w = 0L; @Volatile private var live = true
        private val th = Thread({ run() }, "car-audio").apply { start() }
        fun put(b: FloatArray) { var p = (w % CAP).toInt(); for (i in 0 until FRAMES) { ring[p * 2] = b[i * 2]; ring[p * 2 + 1] = b[i * 2 + 1]; if (++p == CAP) p = 0 }; w += FRAMES }
        fun stop() { live = false; try { th.join(500) } catch (_: InterruptedException) { } }
        private fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val out = ShortArray(FRAMES * 2)
            while (live && running) {
                var t: AudioTrack? = null; val route = carNow(); val way = route.way
                try {
                    if (hop == 0 && !usbLeftAlone()) usbGone { live && running }; notMuted(way)
                    if (way.focus) takeFocus(way)
                    t = open(way, false); val dev = carDevice(); if (dev != null) t.preferredDevice = dev
                    t.play(); var blocks = 0
                    var r = -1.0; var avg = HOLD.toDouble(); var g = carLevel
                    while (live && running) {
                        val have = w - r
                        if (r < 0 || have > CAP * 3 / 4) { if (w < HOLD) { Thread.sleep(5); continue }; r = (w - HOLD).toDouble(); avg = HOLD.toDouble() }
                        else if (have < FRAMES + 8) java.util.Arrays.fill(out, 0)
                        if (w - r >= FRAMES + 8) {
                            avg += ((w - r) - avg) * 0.01; val step = 1.0 + ((avg - HOLD) / HOLD * 0.004).coerceIn(-0.004, 0.004)
                            for (i in 0 until FRAMES) {
                                val k = r.toLong(); val f = (r - k).toFloat(); val a = (k % CAP).toInt(); val b = if (a + 1 == CAP) 0 else a + 1
                                g += (carLevel - g) * 0.001f
                                for (ch in 0..1) out[i * 2 + ch] = ((ring[a * 2 + ch] * (1 - f) + ring[b * 2 + ch] * f) * g * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                                r += step
                            }
                        }
                        val sent = t.write(out, 0, out.size); if (sent < 0) { carInfo = "closed ($sent), trying again"; break }
                        if (++blocks % 200 == 40) {
                            val real = t.routedDevice
                            carInfo = "${route.name}, going to ${real?.let { label(it) } ?: "nowhere"}${if (way.focus && !focusOk) ", unit refused focus" else ""}, loudness ${(carLevel * 100).toInt()}%"
                            if (isUsb(real) && way.usage != AudioAttributes.USAGE_ALARM && nextRoute()) break      // the unit sent it to the JBL's old output: next route
                        }
                    }
                } catch (e: Exception) { carInfo = "failed: ${e.message ?: e.javaClass.simpleName}" } finally { try { t?.pause(); t?.flush(); t?.release() } catch (_: Exception) { }; dropFocus() }
                if (live && running) Thread.sleep(300)
            }
        }
    }

    /** Through Android: the car's speakers, AUX, Bluetooth, or USB when this app can't drive it. */
    private fun toAndroid(h: Long) {
        var track: AudioTrack? = null; val hold = if (to == CAR && !usbLeftAlone()) Hold() else null
        val w = if (to == OTHER || (to != CAR && isUsb(wanted()))) ways[0] else carNow().way
        try {
            if (to == CAR) notMuted(w)
            if (w.focus) takeFocus(w)
            val buf = FloatArray(FRAMES * 2); val pcm = ShortArray(FRAMES * 2); var n = 0
            var float = w.float
            val t = try { open(w) } catch (_: Exception) { float = false; open(w, false) }
            track = t; route(t)
            // start tight for quick response; grow only if this unit can't keep up
            var size = if (w.fast) FRAMES * 4 else t.bufferCapacityInFrames / 2; var under = 0
            t.setBufferSizeInFrames(size)
            t.play()
            while (running && !wake) {
                next(h, buf)
                val sent = if (float) t.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING) else {
                    for (i in buf.indices) pcm[i] = (buf[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    t.write(pcm, 0, pcm.size)
                }
                if (sent < 0) { if (++fails > 20) throw IllegalStateException("audio output closed ($sent)"); Thread.sleep(150); return }
                if (++n % 64 == 0) {
                    cpu = busy.toFloat()
                    val u = t.underrunCount
                    if (u > under && size < t.bufferCapacityInFrames) { size = (size + FRAMES * 2).coerceAtMost(t.bufferCapacityInFrames); t.setBufferSizeInFrames(size) }
                    under = u
                    if (n % 512 == 0 || n == 64) { route(t); fails = 0; if (to == CAR && isUsb(t.routedDevice) && w.usage != AudioAttributes.USAGE_ALARM && nextRoute()) return }
                }
            }
        } finally {
            try { track?.pause(); track?.flush(); track?.release() } catch (_: Exception) { }
            dropFocus(); hold?.release()
        }
    }
    private var fails = 0

    companion object {
        const val JBL = 0; const val CAR = 1; const val BOTH = 2; const val OTHER = 3
        private const val RATE = 48000; private const val FRAMES = 256; private const val BLOCK_NS = FRAMES * 1e9 / RATE
        private val KNOWN = setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUS, AudioDeviceInfo.TYPE_AUX_LINE, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HDMI)
        private const val CAP = 16384; private const val HOLD = 2400     // car speakers run 50 ms behind the ring's write head
    }
}
