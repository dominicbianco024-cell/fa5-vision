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
        if (sp.getBoolean("snd.focus", false)) takeFocus()
        thread = Thread({ loop() }, "engine-audio").apply { start() }
    }

    fun stop() {
        if (!running) return
        running = false
        try { thread?.join(600) } catch (_: InterruptedException) { }
        thread = null; level = 0f; fired = 0
        focus?.let { if (Build.VERSION.SDK_INT >= 26) am.abandonAudioFocusRequest(it) }; focus = null
    }

    private fun takeFocus() {
        val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs()).setOnAudioFocusChangeListener { }.build()
        focus = r; am.requestAudioFocus(r)
    }

    private fun attrs() = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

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

    private fun route(t: AudioTrack) {
        val k = chosen()
        // nothing picked: a USB audio adapter is almost certainly the cable to the speaker
        val d = if (k.isEmpty()) outputs().firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET } else outputs().firstOrNull { key(it) == k }
        if (t.preferredDevice?.id != d?.id) t.preferredDevice = d
        outName = when (d?.type) {
            null -> "HEAD UNIT"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB AUDIO"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUS -> "HEAD UNIT"
            else -> "AUX"
        }
    }

    // ------------------------------------------------------------------ audio thread

    private fun open(float: Boolean): AudioTrack {
        val enc = if (float) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT
        val frame = if (float) 8 else 4
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, enc).coerceAtLeast(FRAMES * 4 * frame)
        return AudioTrack.Builder().setAudioAttributes(attrs())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(enc).build())
            .setBufferSizeInBytes(min * 2).setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build()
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
                var float = true
                val t = try { open(true) } catch (_: Exception) { float = false; open(false) }
                track = t
                route(t)
                // start tight for quick response; grow only if this unit can't keep up
                var size = FRAMES * 4; var under = 0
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
                    val w = if (float) t.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING) else {
                        for (i in buf.indices) pcm[i] = (buf[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                        t.write(pcm, 0, pcm.size)
                    }
                    if (w < 0) { if (++fails > 20) throw IllegalStateException("audio output closed ($w)"); break }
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
