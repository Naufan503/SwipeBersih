package com.swipebersih.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.MediaStore

/** Isi "clipboard" galeri: salin atau pindah (cut) ke album lain. */
data class Clip(val items: List<Media>, val cut: Boolean)

/** Hasil satu operasi file. [error] berisi alasan singkat jika gagal. */
data class OpResult(val ok: Boolean, val error: String? = null, val sourceKept: Boolean = false)

/**
 * Android hanya mengizinkan foto/video disimpan di folder tertentu (DCIM, Pictures, Movies).
 * Folder milik aplikasi lain (mis. Android/media/com.whatsapp/...) tidak bisa jadi tujuan.
 * Fungsi ini memilih lokasi tujuan yang valid untuk file [m] di album bernama [folder].
 */
fun destRelPath(m: Media, folder: String, all: List<Media>): String? {
    val inFolder = all.filter { it.folder == folder && it.relPath.isNotBlank() }
    if (inFolder.isEmpty()) return (if (m.isVideo) "Movies" else "Pictures") + "/" + folder + "/"
    val base = (inFolder.firstOrNull { it.isVideo == m.isVideo } ?: inFolder.first()).relPath
    val parts = base.trim('/').split('/').filter { it.isNotEmpty() }
    val top = parts.firstOrNull() ?: return null
    val allowedTop = if (m.isVideo) setOf("DCIM", "Movies") else setOf("DCIM", "Pictures")
    if (top in allowedTop && top != "Android") return parts.joinToString("/") + "/"
    // lokasi album tidak cocok untuk jenis file ini: pakai folder standar dengan nama album yang sama
    return (if (m.isVideo) "Movies" else "Pictures") + "/" + folder + "/"
}

/** Menyalin file ke folder tujuan (RELATIVE_PATH, mis. "Movies/ScreenRecord/"). */
fun copyMedia(context: Context, m: Media, destRelPath: String): OpResult {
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
    val target = try {
        resolver.insert(collection, values)
    } catch (e: Exception) {
        return OpResult(false, "folder tujuan ditolak sistem (${e.message ?: e.javaClass.simpleName})")
    } ?: return OpResult(false, "sistem menolak membuat file di $destRelPath")
    return try {
        val input = resolver.openInputStream(m.uri) ?: throw IllegalStateException("file asal tidak bisa dibaca")
        input.use { i -> resolver.openOutputStream(target)!!.use { out -> i.copyTo(out) } }
        resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        OpResult(true)
    } catch (e: Exception) {
        try { resolver.delete(target, null, null) } catch (e2: Exception) {}
        OpResult(false, e.message ?: e.javaClass.simpleName)
    }
}

/**
 * Memindah file. Pertama coba ganti RELATIVE_PATH (instan, butuh izin tulis dari createWriteRequest).
 * Jika sistem menolak (mis. file dari folder aplikasi lain), salin lalu hapus file asal.
 */
fun moveMedia(context: Context, m: Media, destRelPath: String): OpResult {
    val resolver = context.contentResolver
    val direct = try {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, destRelPath) }
        if (resolver.update(m.uri, values, null, null) > 0) null else "tidak ada perubahan"
    } catch (e: Exception) {
        e.message ?: e.javaClass.simpleName
    }
    if (direct == null) return OpResult(true)

    val copy = copyMedia(context, m, destRelPath)
    if (!copy.ok) return OpResult(false, copy.error ?: direct)
    return try {
        if (resolver.delete(m.uri, null, null) > 0) OpResult(true)
        else OpResult(true, "file asal tidak bisa dihapus (jadi tersalin)", sourceKept = true)
    } catch (e: Exception) {
        OpResult(true, "file asal tidak bisa dihapus (jadi tersalin)", sourceKept = true)
    }
}

fun shareMedia(context: Context, m: Media) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = m.mime.ifBlank { if (m.isVideo) "video/*" else "image/*" }
        putExtra(Intent.EXTRA_STREAM, m.uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Bagikan"))
}
