// Start-up, idle with no car, gas pad stabs: checks the pretend engine and writes its trace.
import com.redline.hu.core.*
import com.redline.hu.snd.*
import java.io.File
fun main(a: Array<String>) {
    val b = SoundBrain(Live(), MemStore()); b.engine = a[0].toInt(); b.reset(); var now = 1_000_000L; b.crank(now + 120)
    val rows = StringBuilder(); var t = 0.0
    while (t < 12) {
        b.pedal = when { t in 4.0..4.25 -> .8f; t in 5.6..5.85 -> .9f; t in 7.5..9.4 -> 1f; else -> 0f }
        b.tick(now); rows.append("%.3f,%.1f,%.3f,%.3f,%d\n".format(t, b.rpm, b.throttle, b.load, if (b.ignition) 1 else 0)); now += 5; t += .005
    }
    File(a[1]).writeText(rows.toString())
}
