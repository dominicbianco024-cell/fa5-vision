package com.fa5.home

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/** Built-in photo picker. These head units ship without a file-picker app, so we read MediaStore ourselves. */
class ImagePicker(private val act: Activity, private val onPick: (Uri) -> Unit) {
    private class Img(val uri: Uri, val name: String)

    /** Returns false if there were no images to show. */
    fun show(title: String): Boolean {
        val list = query()
        if (list.isEmpty()) return false
        val dp = act.resources.displayMetrics.density
        val pool = Executors.newFixedThreadPool(2)
        val main = Handler(Looper.getMainLooper())
        val cache = HashMap<Uri, Bitmap?>()
        val grid = GridView(act).apply {
            numColumns = 5
            verticalSpacing = (10 * dp).toInt(); horizontalSpacing = (10 * dp).toInt()
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
        }
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = list.size
            override fun getItem(p: Int) = list[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, old: View?, parent: ViewGroup?): View {
                val v = (old as? LinearLayout) ?: LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                    addView(ImageView(act).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        background = GradientDrawable().apply { setColor(0xFF1A1A1F.toInt()); cornerRadius = 10 * dp }
                        clipToOutline = true
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (110 * dp).toInt()))
                    addView(TextView(act).apply { textSize = 11f; setTextColor(0xFFB0B0B6.toInt()); maxLines = 1; setPadding(0, (4 * dp).toInt(), 0, 0) })
                }
                val img = list[p]
                val iv = v.getChildAt(0) as ImageView
                (v.getChildAt(1) as TextView).text = img.name
                iv.tag = img.uri
                if (cache.containsKey(img.uri)) iv.setImageBitmap(cache[img.uri])
                else {
                    iv.setImageDrawable(null)
                    if (!pool.isShutdown) pool.execute {
                        val b = thumb(img.uri)
                        main.post { cache[img.uri] = b; if (iv.tag == img.uri) iv.setImageBitmap(b) }
                    }
                }
                return v
            }
        }
        val dlg = AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title).setView(grid).setNegativeButton("Cancel", null).create()
        grid.setOnItemClickListener { _, _, pos, _ -> dlg.dismiss(); onPick(list[pos].uri) }
        dlg.setOnDismissListener { pool.shutdownNow() }
        dlg.show()
        dlg.window?.setLayout((act.resources.displayMetrics.widthPixels * 0.9f).toInt(), (act.resources.displayMetrics.heightPixels * 0.9f).toInt())
        return true
    }

    private fun query(): List<Img> {
        val out = ArrayList<Img>()
        val base = if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                   else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        try {
            act.contentResolver.query(base, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME),
                null, null, MediaStore.Images.Media.DATE_ADDED + " DESC")?.use { c ->
                val idI = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nI = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                while (c.moveToNext() && out.size < 400) out.add(Img(ContentUris.withAppendedId(base, c.getLong(idI)), c.getString(nI) ?: ""))
            }
        } catch (_: Exception) { }
        return out
    }

    private fun thumb(u: Uri): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) act.contentResolver.loadThumbnail(u, Size(320, 220), null)
        else act.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 8 }) }
    } catch (_: Throwable) { null }
}
