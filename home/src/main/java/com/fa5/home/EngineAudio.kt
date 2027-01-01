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
}

/** Plays the simulated engine. One thread: read the car, simulate 5 ms of sound, hand it to the speaker. */
class EngineAudio(private val ctx: Context, private val sp: SharedPreferences, private val brain: SoundBrain) {
    @Volatile var volume = sp.getFloat("snd.vol2", 1f)
    /** Pushed as loud as a small speaker goes, instead of the natural range between idle and flat out. */
    @Volatile var loud = sp.getBoolean("snd.loud", true); private set
    fun setLoud(on: Boolean) { loud = on; sp.edit().putBoolean("snd.loud", on).apply() }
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

    /**
     * Head units differ in which sounds they let out of which socket. These are the ways to ask; the sound
     * test plays each one so the driver can pick the one that reaches the speaker.
     */
    class Way(val usage: Int, val stream: Int, val float: Boolean, val fast: Boolean, val prefer: Boolean, val focus: Boolean)
    val ways = listOf(
        Way(AudioAttributes.USAGE_MEDIA, AudioManager.STREAM_MUSIC, true, true, true, false),
        Way(AudioAttributes.USAGE_MEDIA, AudioManager.STREAM_MUSIC, false, false, true, false),
        Way(AudioAttributes.USAGE_MEDIA, AudioManager.STREAM_MUSIC, false, false, true, true),
        Way(AudioAttributes.USAGE_MEDIA, AudioManager.STREAM_MUSIC, false, false, false, true),
        Way(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, AudioManager.STREAM_MUSIC, false, false, true, true),
        Way(AudioAttributes.USAGE_ALARM, AudioManager.STREAM_ALARM, false, false, true, true),
    )
    @Volatile var way = sp.getInt("snd.way", 0).coerceIn(0, 5); private set
    fun useWay(i: Int) { way = i; sp.edit().putInt("snd.way", i).apply(); if (running) { stop(); start() } }

    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var thread: Thread? = null
    private var focus: AudioFocusRequest? = null
    @Volatile private var reroute = false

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
        if (ways[way].focus || sp.getBoolean("snd.focus", false)) takeFocus(ways[way])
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
        focus = r; am.requestAudioFocus(r)
    }

    private fun dropFocus() { focus?.let { if (Build.VERSION.SDK_INT >= 26) am.abandonAudioFocusRequest(it) }; focus = null }

    private fun attrs(w: Way) = AudioAttributes.Builder().setUsage(w.usage).setContentType(if (w.usage == AudioAttributes.USAGE_MEDIA) AudioAttributes.CONTENT_TYPE_MUSIC else AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    /** A USB speaker gets its own volume setting in Android, and some units leave it at zero with no way to see it. */
    private fun raise(w: Way) {
        try { am.adjustStreamVolume(w.stream, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) { }
        try { am.setStreamVolume(w.stream, am.getStreamMaxVolume(w.stream), 0) } catch (_: Exception) { }
    }
    private fun usb(d: AudioDeviceInfo?) = d != null && (d.type == AudioDeviceInfo.TYPE_USB_DEVICE || d.type == AudioDeviceInfo.TYPE_USB_HEADSET || d.type == AudioDeviceInfo.TYPE_USB_ACCESSORY)
    fun volumeText(): String = try { "${am.getStreamVolume(AudioManager.STREAM_MUSIC)} of ${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}" } catch (_: Exception) { "?" }

    /** Plays 1 beep the first way, 2 beeps the second, and so on. Call off the main thread. [say] gets a line per step. */
    fun test(say: (String) -> Unit) {
        stop()
        for ((i, w) in ways.withIndex()) {
            var t: AudioTrack? = null
            var line = "Test ${i + 1}: "
            try {
                if (w.focus) takeFocus(w)
                t = open(w); val d = wanted(); if (w.prefer && d != null) t.preferredDevice = d
                if (usb(d)) raise(w)
                t.play()
                val on = RATE * 13 / 100; val off = RATE * 15 / 100; val lead = RATE * 4 / 10; val n = lead + (i + 1) * (on + off) + RATE / 2
                val f = FloatArray(n * 2)
                for (b in 0..i) for (k in 0 until on) {
                    val at = lead + b * (on + off) + k; val env = minOf(1f, k / 240f, (on - k) / 240f)
                    val v = (Math.sin(2 * Math.PI * 660 * k / RATE) * 0.5 * env).toFloat(); f[at * 2] = v; f[at * 2 + 1] = v
                }
                val half = lead * 2
                if (w.float) { t.write(f, 0, half, AudioTrack.WRITE_BLOCKING); line += where(t); say(line); t.write(f, half, f.size - half, AudioTrack.WRITE_BLOCKING) }
                else { val p = ShortArray(f.size) { (f[it] * 32767).toInt().toShort() }; t.write(p, 0, half); line += where(t); say(line); t.write(p, half, p.size - half) }
                Thread.sleep(700)
            } catch (e: Exception) { say(line + "refused (${e.message ?: e.javaClass.simpleName})"); Thread.sleep(500) }
            finally { try { t?.stop(); t?.release() } catch (_: Exception) { }; dropFocus() }
        }
    }
    private fun where(t: AudioTrack): String { Thread.sleep(150); return "playing to " + (t.routedDevice?.let { label(it) } ?: "nowhere") }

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
    fun choose(d: AudioDeviceInfo?) { sp.edit().putString("snd.out", d?.let { key(it) } ?: "").apply(); reroute = true }
    fun chosen(): String = sp.getString("snd.out", "") ?: ""
    fun isChosen(d: AudioDeviceInfo) = key(d) == chosen()

    /** Nothing picked: a USB audio device is almost certainly the cable to the speaker. */
    private fun wanted(): AudioDeviceInfo? {
        val k = chosen()
        return if (k.isEmpty()) outputs().firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET } else outputs().firstOrNull { key(it) == k }
    }
    private var raisedFor = -1
    private fun route(t: AudioTrack) {
        val w = ways[way]; val d = wanted()
        if (w.prefer && t.preferredDevice?.id != d?.id) t.preferredDevice = d
        if (usb(d)) { if (raisedFor != d!!.id) { raisedFor = d.id; raise(w) } } else raisedFor = -1
        // say where the sound really goes, not where it was asked to go
        val real = t.routedDevice
        outName = short(real ?: d)
        note = if (d != null && real != null && real.id != d.id) "HEAD UNIT WON'T SEND SOUND TO ${short(d)}. TAP OUT" else ""
    }
    private fun short(d: AudioDeviceInfo?) = when (d?.type) {
        null -> "HEAD UNIT"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB AUDIO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUS -> "HEAD UNIT"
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

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val h = EngineNative.create()
        var track: AudioTrack? = null
        try {
            val buf = FloatArray(FRAMES * 2); val pcm = ShortArray(FRAMES * 2); val info = FloatArray(2)
            var busy = 0.0; var n = 0; var fails = 0
            while (running) {                        // one pass per opened output; unplugging a cable lands back here
                val w = ways[way]; var float = w.float
                val t = try { open(w) } catch (_: Exception) { float = false; open(w, false) }
                track = t
                route(t)
                // start tight for quick response; grow only if this unit can't keep up
                var size = if (w.fast) FRAMES * 4 else t.bufferCapacityInFrames / 2; var under = 0
                t.setBufferSizeInFrames(size)
                t.play()
                while (running) {
                    val t0 = System.nanoTime()
                    brain.tick(System.currentTimeMillis())
                    EngineNative.engine(h, brain.engine)
                    EngineNative.live(h, brain.rpm, brain.carRpm, brain.throttle, brain.load, brain.warm, brain.ignition)
                    EngineNative.mix(h, volume, mix, if (loud) 1f else 0f, 1)
                    EngineNative.fx(h, fx)
                    EngineNative.render(h, buf, FRAMES)
                    busy += ((System.nanoTime() - t0) / BLOCK_NS - busy) * 0.02
                    val sent = if (float) t.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING) else {
                        for (i in buf.indices) pcm[i] = (buf[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                        t.write(pcm, 0, pcm.size)
                    }
                    if (sent < 0) { if (++fails > 20) throw IllegalStateException("audio output closed ($sent)"); break }
                    fired = fired or EngineNative.read(h, info); level = info[0]; spool = info[1]
                    if (++n % 64 == 0) {
                        cpu = busy.toFloat()
                        val u = t.underrunCount
                        if (u > under && size < t.bufferCapacityInFrames) { size = (size + FRAMES * 2).coerceAtMost(t.bufferCapacityInFrames); t.setBufferSizeInFrames(size) }
                        under = u
                        if (reroute || n % 512 == 0) { reroute = false; route(t); fails = 0 }
                    }
                }
                try { t.pause(); t.flush(); t.release() } catch (_: Exception) { }
                track = null
                if (running) Thread.sleep(250)
            }
        } catch (e: Throwable) {
            error = (e.message ?: e.javaClass.simpleName).uppercase()
            running = false
        } finally {
            try { track?.pause(); track?.flush(); track?.release() } catch (_: Exception) { }
            EngineNative.destroy(h)
        }
    }

    private companion object { const val RATE = 48000; const val FRAMES = 256; const val BLOCK_NS = FRAMES * 1e9 / RATE }
}
