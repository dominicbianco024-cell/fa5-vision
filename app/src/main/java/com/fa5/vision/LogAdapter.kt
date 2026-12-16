package com.fa5.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Rows for the plate log panel: thumbnail + plate + when/where. */
class LogAdapter(private val ctx: Context) : BaseAdapter() {
    private var items: List<PlateEntry> = emptyList()
    private val thumbs = LruCache<String, Bitmap>(48)
    private val d = ctx.resources.displayMetrics.density
    private val fmt = SimpleDateFormat("MMM d  h:mm:ss a", Locale.US)

    fun set(list: List<PlateEntry>) { items = list; notifyDataSetChanged() }
    override fun getCount() = items.size
    override fun getItem(position: Int): Any = items[position]
    override fun getItemId(position: Int) = items[position].time

    private class Holder(val img: ImageView, val plate: TextView, val meta: TextView)

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val row: LinearLayout
        val h: Holder
        if (convertView == null) {
            row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
            }
            val img = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.rgb(30, 30, 34)) }
            row.addView(img, LinearLayout.LayoutParams((104 * d).toInt(), (60 * d).toInt()))
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding((10 * d).toInt(), 0, 0, 0) }
            val plate = TextView(ctx).apply {
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); textSize = 21f; setTextColor(Color.WHITE)
            }
            val meta = TextView(ctx).apply { textSize = 12.5f; setTextColor(Color.rgb(170, 170, 178)) }
            col.addView(plate); col.addView(meta)
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            h = Holder(img, plate, meta)
            row.tag = h
        } else {
            row = convertView as LinearLayout
            h = row.tag as Holder
        }
        val e = items[position]
        h.plate.text = e.plate
        val parts = ArrayList<String>()
        parts.add(fmt.format(Date(e.time)))
        parts.add(e.vehicle)
        parts.add("${(e.conf * 100).toInt()}% · ${e.reads} reads")
        if (!e.mph.isNaN()) parts.add("${e.mph.toInt()} mph")
        if (e.lat.isNaN()) parts.add("no GPS")
        h.meta.text = parts.joinToString("  ·  ")
        h.img.setImageBitmap(thumb(e.snap))
        return row
    }

    private fun thumb(path: String): Bitmap? {
        if (path.isEmpty()) return null
        thumbs.get(path)?.let { return it }
        return try {
            val o = BitmapFactory.Options().apply { inSampleSize = 4 }
            BitmapFactory.decodeFile(path, o)?.also { thumbs.put(path, it) }
        } catch (_: Exception) { null }
    }
}
