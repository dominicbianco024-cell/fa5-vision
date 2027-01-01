// Renders the SOUND page playing a list of traces: one CSV per engine (t,rpm,throttle,load at 30 fps), raw RGB to stdout.
import com.fa5.home.*
import com.redline.hu.snd.ENGINES
import java.awt.image.DataBufferInt
import java.io.*

fun main(a: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val fonts = AwtGfx.fonts(a[0]); val H = 660; val o = BufferedOutputStream(FileOutputStream(FileDescriptor.out), 1 shl 20)
    val f = SoundFace(); val s = SoundState(); val b = ByteArray(1280 * H * 3); var spool = 0f
    for (k in 1 until a.size) {
        val (id, csv) = a[k].split(':'); val e = ENGINES[id.toInt()]; s.glow.fill(0f); var ph = 0.0; var idx = 0; spool = 0f
        for (ln in File(csv).readLines()) {
            val v = ln.split(',').map { it.toFloat() }; val fr = (v[1] - e.idle) / (e.redline - e.idle)
            s.on = true; s.engine = id.toInt(); for (q in com.redline.hu.snd.Fx.values()) s.fx[q.ordinal] = q.def(id.toInt()); s.tuning = e.fxOnly; s.simRpm = v[1]; s.carRpm = 780 + fr * 7220; s.throttle = v[2]; s.load = v[3]; s.link = "LIVE"; s.linkColor = 0xFF34D17A.toInt(); s.hz = 42f; s.out = "USB AUDIO"
            val turbo = e.config.contains("TURBO") || e.code in setOf("2JZ", "EJ257", "13B") || e.fxOnly; val tg = if (turbo) v[3] * (fr * 1.4f).coerceIn(0f, 1f) else 0f; spool += (tg - spool) * .07f; s.spool = if (turbo) spool else 0f
            for (i in s.glow.indices) s.glow[i] = (s.glow[i] - .3f).coerceAtLeast(0f)
            ph += v[1] / 60.0 / 30 * e.fires.size / 2; if (e.fires.isEmpty()) ph = 0.0; while (ph >= 1) { ph -= 1; s.glow[e.fires[idx++ % e.fires.size]] = 1f }
            val px = (AwtGfx.image(1280, H, fonts) { f.draw(it, 1280f, H.toFloat(), s) }.raster.dataBuffer as DataBufferInt).data
            for (i in px.indices) { b[i * 3] = (px[i] shr 16).toByte(); b[i * 3 + 1] = (px[i] shr 8).toByte(); b[i * 3 + 2] = px[i].toByte() }
            o.write(b)
        }
    }
    o.flush()
}
