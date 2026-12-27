package com.swipebersih.app

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.exifinterface.media.ExifInterface

data class Info(val device: String, val detail: String)

private fun duration(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

/** Dibaca hanya untuk media yang sedang tampil. Gagal baca = kosong, tidak membuat app crash. */
fun loadInfo(context: Context, m: Media): Info = try {
    when {
        m.isVideo -> videoInfo(context, m)
        Remote.active -> Info("", if (m.width > 0 && m.height > 0) "${m.width}x${m.height}" else "")
        else -> photoInfo(context, m)
    }
} catch (e: Exception) {
    Info("", "")
}

private fun photoInfo(context: Context, m: Media): Info {
    var w = 0
    var h = 0
    context.contentResolver.openInputStream(m.uri)?.use {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(it, null, o)
        w = o.outWidth; h = o.outHeight
    }
    var device = ""
    context.contentResolver.openInputStream(m.uri)?.use {
        val exif = ExifInterface(it)
        if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) in 5..8) { val t = w; w = h; h = t }
        val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
        device = if (model.startsWith(make, ignoreCase = true)) model else "$make $model".trim()
    }
    return Info(device, if (w > 0 && h > 0) "${w}x$h" else "")
}

private fun videoInfo(context: Context, m: Media): Info {
    val parts = mutableListOf<String>()
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(context, m.uri)
        var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
        if (w > 0 && h > 0) parts += "${w}x$h"
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { parts += duration(it) }
    } finally {
        r.release()
    }
    val ex = MediaExtractor()
    try {
        ex.setDataSource(context, m.uri, null)
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true &&
                f.containsKey(MediaFormat.KEY_FRAME_RATE)
            ) {
                val fps = try { f.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                catch (e: Exception) { f.getFloat(MediaFormat.KEY_FRAME_RATE) }
                if (fps > 0) parts += "${Math.round(fps)} fps"
                break
            }
        }
    } catch (e: Exception) {
    } finally {
        ex.release()
    }
    return Info("", parts.joinToString(" • "))
}
