package com.swipebersih.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.MediaStore

/** Isi "clipboard" galeri: salin atau pindah (cut) ke album lain. */
data class Clip(val items: List<Media>, val cut: Boolean)

/** Menyalin file ke folder tujuan (RELATIVE_PATH, mis. "Pictures/Foo/"). */
fun copyMedia(context: Context, m: Media, destRelPath: String): Boolean {
    val resolver = context.contentResolver
    val collection = if (m.isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, m.name.ifBlank { if (m.isVideo) "video" else "foto" })
        if (m.mime.isNotBlank()) put(MediaStore.MediaColumns.MIME_TYPE, m.mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, destRelPath)
        put(MediaStore.MediaColumns.DATE_TAKEN, m.date)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val target = (try { resolver.insert(collection, values) } catch (e: Exception) { null }) ?: return false
    return try {
        resolver.openInputStream(m.uri)!!.use { input ->
            resolver.openOutputStream(target)!!.use { out -> input.copyTo(out) }
        }
        resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        true
    } catch (e: Exception) {
        try { resolver.delete(target, null, null) } catch (e2: Exception) {}
        false
    }
}

/** Memindah file: hanya berhasil jika izin tulis sudah diberikan lewat createWriteRequest. */
fun moveMedia(context: Context, m: Media, destRelPath: String): Boolean = try {
    val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, destRelPath) }
    context.contentResolver.update(m.uri, values, null, null) > 0
} catch (e: Exception) {
    false
}

fun shareMedia(context: Context, m: Media) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = m.mime.ifBlank { if (m.isVideo) "video/*" else "image/*" }
        putExtra(Intent.EXTRA_STREAM, m.uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Bagikan"))
}
