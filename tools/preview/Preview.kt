import com.fa5.home.*
import java.io.File
import javax.imageio.ImageIO

fun main(a: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val fonts = AwtGfx.fonts(a[0]); val dir = a[1]; val H = a[2].toInt()
    val tiles = listOf(Tile("Zlink5", "carplay"), Tile("FA5 Vision", "vision"), Tile("Settings", "settings"), Tile("Radio", "radio"), Tile("Music", "music"), Tile("Maps", "nav"))
    ImageIO.write(AwtGfx.image(1280, H, fonts) { HomeFace().draw(it, 1280f, H.toFloat(), tiles, "2:04", "PM", "FRI  ·  JAN 1", 34f) }, "png", File("$dir/home.png"))
    ImageIO.write(AwtGfx.image(1280, H, fonts) { HomeFace().apply { soundOn = true; soundLevel = .7f }.draw(it, 1280f, H.toFloat(), tiles, "2:04", "PM", "FRI  ·  JAN 1", 34f) }, "png", File("$dir/home_on.png"))
    val s = SoundState().apply { on = true; engine = 6; carRpm = 6240f; simRpm = 5340f; throttle = .92f; load = .88f; link = "LIVE"; linkColor = 0xFF34D17A.toInt(); hz = 41f; out = "USB AUDIO"; glow[1] = 1f; glow[4] = .6f }
    ImageIO.write(AwtGfx.image(1280, H, fonts) { SoundFace().draw(it, 1280f, H.toFloat(), s) }, "png", File("$dir/sound_on.png"))
    val t = SoundState().apply { engine = 3; carRpm = 0f; link = "SEARCHING"; out = ""; pedal = 0f }
    ImageIO.write(AwtGfx.image(1280, H, fonts) { SoundFace().draw(it, 1280f, H.toFloat(), t) }, "png", File("$dir/sound_off.png"))
    val u = SoundState().apply { on = true; engine = 0; carRpm = 7810f; simRpm = 7790f; throttle = .8f; load = .9f; spool = .83f; manual = true; pedal = .8f; out = "BLUETOOTH"; error = ""; glow[2] = 1f }
    ImageIO.write(AwtGfx.image(1280, H, fonts) { SoundFace().apply { pressed = "sl:mix" }.draw(it, 1280f, H.toFloat(), u) }, "png", File("$dir/sound_gas.png"))
}
