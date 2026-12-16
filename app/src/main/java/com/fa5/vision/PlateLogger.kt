package com.fa5.vision

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.location.Location
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class PlateEntry(
    val time: Long, val plate: String, val conf: Float, val reads: Int,
    val lat: Double, val lon: Double, val mph: Float, val vehicle: String, val snap: String,
)

/**
 * Append-only plate log: plates.csv + one JPEG snapshot per sighting, under
 * Android/data/com.fa5.vision/files/plates/. The same plate is logged at most once per 5 minutes.
 */
class PlateLogger(private val ctx: Context) {
    val dir: File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "plates").apply { mkdirs() }
    val csv = File(dir, "plates.csv")
    private val io = Executors.newSingleThreadExecutor()
    private val recent = ArrayList<PlateEntry>()
    private val lastLogged = HashMap<String, Long>()
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile var loaded = false

    init { io.execute { load() } }

    fun snapshot(): List<PlateEntry> = synchronized(recent) { ArrayList(recent) }
    fun count(): Int = synchronized(recent) { recent.size }

    fun commit(text: String, conf: Float, reads: Int, vehicle: String, snap: Bitmap?, loc: Location?) {
        val now = System.currentTimeMillis()
        synchronized(lastLogged) {
            val last = lastLogged[text]
            lastLogged[text] = now
            if (last != null && now - last < DEDUPE_MS) return
        }
        io.execute {
            var path = ""
            if (snap != null) {
                try {
                    val d = File(dir, SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(now))).apply { mkdirs() }
                    val f = File(d, SimpleDateFormat("HHmmss", Locale.US).format(Date(now)) + "_" + text + ".jpg")
                    FileOutputStream(f).use { snap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                    path = f.absolutePath
                } catch (_: Exception) { }
            }
            val e = PlateEntry(
                now, text, conf, reads,
                loc?.latitude ?: Double.NaN, loc?.longitude ?: Double.NaN,
                if (loc != null && loc.hasSpeed()) loc.speed * 2.23694f else Float.NaN,
                vehicle, path,
            )
            try {
                val newFile = !csv.exists()
                java.io.FileWriter(csv, true).use { w ->
                    if (newFile) w.write(HEADER + "\n")
                    w.write(line(e) + "\n")
                }
            } catch (_: IOException) { }
            synchronized(recent) {
                recent.add(0, e)
                if (recent.size > MAX_RECENT) recent.removeAt(recent.size - 1)
            }
            onChange?.invoke()
        }
    }

    private fun line(e: PlateEntry): String {
        val iso = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(e.time))
        fun d(v: Double) = if (v.isNaN()) "" else String.format(Locale.US, "%.6f", v)
        val mph = if (e.mph.isNaN()) "" else String.format(Locale.US, "%.0f", e.mph)
        return listOf(e.time.toString(), iso, e.plate, String.format(Locale.US, "%.2f", e.conf), e.reads.toString(),
            d(e.lat), d(e.lon), mph, e.vehicle, e.snap).joinToString(",")
    }

    private fun load() {
        if (!csv.exists()) { loaded = true; onChange?.invoke(); return }
        try {
            val lines = csv.readLines().drop(1).takeLast(MAX_RECENT)
            val list = ArrayList<PlateEntry>()
            for (l in lines) {
                val p = l.split(",")
                if (p.size < 10) continue
                list.add(PlateEntry(
                    p[0].toLongOrNull() ?: continue, p[2], p[3].toFloatOrNull() ?: 0f, p[4].toIntOrNull() ?: 1,
                    p[5].toDoubleOrNull() ?: Double.NaN, p[6].toDoubleOrNull() ?: Double.NaN,
                    p[7].toFloatOrNull() ?: Float.NaN, p[8], p[9],
                ))
            }
            list.reverse()
            synchronized(recent) { recent.clear(); recent.addAll(list) }
        } catch (_: Exception) { }
        loaded = true
        onChange?.invoke()
    }

    /** Copies plates.csv to Downloads/FA5Vision (Android 10+) and returns where it went. */
    fun export(): String {
        if (!csv.exists()) throw IOException("No plates logged yet")
        val name = "fa5vision_plates_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".csv"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FA5Vision")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Couldn't create file in Downloads")
            val out = ctx.contentResolver.openOutputStream(uri) ?: throw IOException("Couldn't open Downloads file")
            out.use { o -> csv.inputStream().use { it.copyTo(o) } }
            return "Downloads/FA5Vision/$name"
        }
        return csv.absolutePath
    }

    fun clear() {
        io.execute {
            dir.listFiles()?.forEach { it.deleteRecursively() }
            synchronized(recent) { recent.clear() }
            synchronized(lastLogged) { lastLogged.clear() }
            onChange?.invoke()
        }
    }

    companion object {
        const val HEADER = "epoch_ms,local_time,plate,confidence,reads,lat,lon,speed_mph,vehicle,snapshot"
        const val DEDUPE_MS = 5 * 60_000L
        const val MAX_RECENT = 300
    }
}
