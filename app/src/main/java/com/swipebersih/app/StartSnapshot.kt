package com.swipebersih.app

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Catat waktu sejak proses app dimulai (lihat di logcat dengan filter tag PilahStart). */
fun startLog(msg: String) {
    Log.d("PilahStart", "${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()} ms  $msg")
}

/**
 * Snapshot layar pertama di disk: media terbaru (tampilan default), favorit terbaru, dan isi folder album
 * yang terakhir dibuka. Dibaca langsung dari file kecil saat cold start, tanpa menunggu MediaStore,
 * sehingga layar pertama tampil seketika. Ditulis ulang di latar belakang setelah daftar lengkap dimuat.
 */
class StartSnapshot(
    val recent: List<Media>,
    val favs: List<Media>,
    val folder: String?,
    val folderItems: List<Media>
) {
    /** Daftar awal untuk layar: terbaru + favorit + (jika cocok) isi folder yang akan dipulihkan. */
    fun initialList(restoreFolder: String?): List<Media> =
        (recent + favs + (if (restoreFolder != null && restoreFolder == folder) folderItems else emptyList()))
            .distinctBy { it.key }

    companion object {
        /**
         * Susun snapshot dari daftar lengkap ([visible], tanpa item erase): tiap bagian sudah dalam urutan
         * yang terakhir dipakai di tampilannya, jadi layar pertama sama persis dengan tampilan sebelumnya.
         */
        fun build(visible: List<Media>, favs: Set<String>, folder: String?, store: Store, count: Int): StartSnapshot =
            StartSnapshot(
                recent = visible.sortedFor(store.mediaSortEnum).take(count),
                favs = visible.filter { it.key in favs }.sortedFor(store.favSortEnum).take(count),
                folder = folder,
                folderItems = if (folder == null) emptyList()
                else visible.filter { it.folder == folder }.sortedFor(store.albumSortEnum).take(count)
            )

        private const val FILE = "start_snapshot.json"

        fun load(context: Context): StartSnapshot? = try {
            val f = File(context.filesDir, FILE)
            if (!f.exists()) null else {
                val o = JSONObject(f.readText())
                fun list(k: String): List<Media> {
                    val a = o.optJSONArray(k) ?: return emptyList()
                    return List(a.length()) { mediaFromJson(a.getJSONObject(it)) }
                }
                StartSnapshot(list("recent"), list("favs"), o.optString("folder").ifEmpty { null }, list("folderItems"))
            }
        } catch (e: Exception) {
            null
        }

        fun save(context: Context, snap: StartSnapshot) {
            try {
                fun arr(l: List<Media>) = JSONArray().also { a -> l.forEach { a.put(it.toJson()) } }
                val o = JSONObject().apply {
                    put("recent", arr(snap.recent)); put("favs", arr(snap.favs))
                    if (snap.folder != null) put("folder", snap.folder)
                    put("folderItems", arr(snap.folderItems))
                }
                val tmp = File(context.filesDir, "$FILE.tmp")
                tmp.writeText(o.toString())
                tmp.renameTo(File(context.filesDir, FILE))
            } catch (_: Exception) {
            }
        }
    }
}
