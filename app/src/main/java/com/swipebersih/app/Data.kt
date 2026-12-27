package com.swipebersih.app

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

data class Media(
    val uri: Uri,
    val isVideo: Boolean,
    val folder: String,
    val date: Long, // milidetik
    val size: Long,
    val name: String = "",
    val relPath: String = "",
    val mime: String = "",
    val durationMs: Long = 0,
    val width: Int = 0,
    val height: Int = 0
) {
    // dihitung sekali; sebelumnya membuat String baru setiap dibaca (ribuan kali per scroll)
    val key: String = uri.toString()
    /** id MediaStore + jenis (foto/video), dipakai sebagai kunci cache thumbnail mini */
    val tid: Long = ContentUris.parseId(uri) * 2 + (if (isVideo) 1 else 0)
    /** lebar / tinggi setelah orientasi; 0 jika tidak diketahui */
    val ratio: Float get() = if (width > 0 && height > 0) width.toFloat() / height else 0f
    /** Format foto yang bisa punya piksel transparan (PNG, WebP, GIF, AVIF) */
    val mayHaveAlpha: Boolean get() = !isVideo && (
        mime.lowercase() in AlphaMimes || name.substringAfterLast('.', "").lowercase() in AlphaExts
    )
}

private val AlphaMimes = setOf("image/png", "image/webp", "image/gif", "image/avif")
private val AlphaExts = setOf("png", "webp", "gif", "avif")

enum class Group(val label: String) { ALL("Semua"), MONTH("Per bulan"), WEEK("Per minggu"), FOLDER("Per folder") }

enum class Sort(val label: String) {
    NEWEST("Terbaru"), OLDEST("Terlama"), NAME("Nama"), LARGEST("Terbesar"), SMALLEST("Terkecil")
}

/** Jumlah media terbaru yang dimuat lebih dulu saat app baru dibuka (cukup untuk beberapa layar grid). */
const val QuickCount = 150
/** Batas favorit yang dicari lewat query kecil (tiap 400 id = satu query MediaStore tambahan; yang lain menyusul di daftar lengkap). */
const val FavQuickCap = 150

private val imagesUri: Uri get() = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
private val videosUri: Uri get() = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

/**
 * Satu query ke MediaStore. [limit] <= 0 = tanpa batas. Jika kolom tambahan tidak didukung di perangkat,
 * diulang dengan kolom dasar saja.
 */
private fun queryMedia(
    context: Context, base: Uri, isVideo: Boolean,
    selection: String? = null, args: Array<String>? = null,
    sortOrder: String? = null, limit: Int = 0
): List<Media> {
    val basic = arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        MediaStore.MediaColumns.DATE_TAKEN,
        MediaStore.MediaColumns.DATE_ADDED,
        MediaStore.MediaColumns.SIZE
    )
    val extra = mutableListOf(
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.RELATIVE_PATH,
        MediaStore.MediaColumns.MIME_TYPE,
        MediaStore.MediaColumns.WIDTH,
        MediaStore.MediaColumns.HEIGHT,
        MediaStore.MediaColumns.ORIENTATION
    )
    if (isVideo) extra += MediaStore.MediaColumns.DURATION

    val bundle = Bundle().apply {
        if (selection != null) putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
        if (args != null) putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
        if (sortOrder != null) putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
        if (limit > 0) putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
    }

    fun read(full: Boolean): List<Media>? = try {
        val projection = if (full) basic + extra else basic
        val out = ArrayList<Media>()
        context.contentResolver.query(base, projection, bundle, null)?.use { c ->
            while (c.moveToNext()) {
                val taken = c.getLong(2)
                var name = ""
                var rel = ""
                var mime = ""
                var w = 0
                var h = 0
                var dur = 0L
                if (full) {
                    name = c.getString(5) ?: ""
                    rel = c.getString(6) ?: ""
                    mime = c.getString(7) ?: ""
                    w = c.getInt(8)
                    h = c.getInt(9)
                    val orientation = c.getInt(10)
                    if (orientation == 90 || orientation == 270) { val t = w; w = h; h = t }
                    if (isVideo) dur = c.getLong(11)
                }
                out += Media(
                    uri = ContentUris.withAppendedId(base, c.getLong(0)),
                    isVideo = isVideo,
                    folder = c.getString(1) ?: "Lainnya",
                    date = if (taken > 0) taken else c.getLong(3) * 1000,
                    size = c.getLong(4),
                    name = name, relPath = rel, mime = mime,
                    durationMs = dur, width = w, height = h
                )
            }
        }
        out
    } catch (e: Exception) {
        null
    }
    return read(true) ?: read(false) ?: emptyList()
}

/** Muat SEMUA media (berat untuk puluhan ribu file; jalankan di latar belakang). */
fun loadMedia(context: Context): List<Media> =
    if (Remote.active) Remote.fetch(context) else queryMedia(context, imagesUri, false) + queryMedia(context, videosUri, true)

/**
 * Muat cepat untuk tampilan pertama (cold start) saat belum ada snapshot di disk: [count] media teratas
 * tiap tampilan menurut urutan yang terakhir dipakai (Foto/Video, isi [folder] terakhir, dan favorit).
 * Hasilnya sebagian saja; daftar lengkap menyusul lewat [loadMedia].
 */
fun loadMediaQuick(
    context: Context, count: Int, folder: String?, favKeys: Set<String>,
    mediaSort: Sort, favSort: Sort, folderSort: Sort
): StartSnapshot {
    fun order(s: Sort) = when (s) {
        Sort.NEWEST -> "${MediaStore.MediaColumns.DATE_TAKEN} DESC"
        Sort.OLDEST -> "${MediaStore.MediaColumns.DATE_TAKEN} ASC"
        Sort.NAME -> "${MediaStore.MediaColumns.DISPLAY_NAME} ASC"
        Sort.LARGEST -> "${MediaStore.MediaColumns.SIZE} DESC"
        Sort.SMALLEST -> "${MediaStore.MediaColumns.SIZE} ASC"
    }
    fun top(selection: String?, args: Array<String>?, sort: Sort): List<Media> {
        val o = order(sort)
        val merged = queryMedia(context, imagesUri, false, selection, args, o, count) +
            queryMedia(context, videosUri, true, selection, args, o, count)
        return merged.sortedFor(sort).take(count)
    }
    val recent = top(null, null, mediaSort)
    val folderItems = if (folder != null)
        top("${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME} = ?", arrayOf(folder), folderSort) else emptyList()

    val favItems = ArrayList<Media>()
    if (favKeys.isNotEmpty()) {
        val imageIds = ArrayList<Long>()
        val videoIds = ArrayList<Long>()
        for (k in favKeys.take(FavQuickCap)) {
            val id = runCatching { ContentUris.parseId(Uri.parse(k)) }.getOrNull() ?: continue
            if (k.contains("/video/")) videoIds += id else imageIds += id
        }
        fun byIds(base: Uri, isVideo: Boolean, ids: List<Long>) {
            for (chunk in ids.chunked(400)) { // id numerik saja: aman dirangkai langsung
                val sel = "${MediaStore.MediaColumns._ID} IN (${chunk.joinToString(",")})"
                favItems += queryMedia(context, base, isVideo, sel)
            }
        }
        byIds(imagesUri, false, imageIds)
        byIds(videosUri, true, videoIds)
    }
    return StartSnapshot(recent, favItems.sortedFor(favSort).take(count), folder, folderItems)
}

private val locale = Locale("id", "ID")
private val monthFormat = DateTimeFormatter.ofPattern("MMMM yyyy", locale)
private val dayFormat = DateTimeFormatter.ofPattern("d MMM yyyy", locale)
private val headerFormat = DateTimeFormatter.ofPattern("EEEE '•' d MMM yyyy", locale)
private val dateTimeFormat = DateTimeFormatter.ofPattern("EEEE, d MMM yyyy '•' HH:mm", locale)

fun localDate(millis: Long): LocalDate =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()

/** Pembatas galeri: "Minggu • 6 Des 2026" */
fun dayHeader(d: LocalDate): String = d.format(headerFormat)

/** Judul viewer: "Minggu, 6 Des 2026 • 14:32" */
fun dateTimeText(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(dateTimeFormat)

fun durationText(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = total % 3600 / 60
    val sec = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun groupName(m: Media, group: Group): String {
    val day = Instant.ofEpochMilli(m.date).atZone(ZoneId.systemDefault()).toLocalDate()
    return when (group) {
        Group.ALL -> "Semua"
        Group.MONTH -> day.format(monthFormat)
        Group.WEEK -> {
            val monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            monday.format(dayFormat) + " - " + monday.plusDays(6).format(dayFormat)
        }
        Group.FOLDER -> m.folder
    }
}

fun List<Media>.sortedFor(sort: Sort): List<Media> = when (sort) {
    Sort.NEWEST -> sortedByDescending { it.date }
    Sort.OLDEST -> sortedBy { it.date }
    Sort.NAME -> sortedBy { it.name.lowercase() }
    Sort.LARGEST -> sortedByDescending { it.size }
    Sort.SMALLEST -> sortedBy { it.size }
}

fun dateText(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(dayFormat)

fun sizeText(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(locale, "%.2f GB", bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> String.format(locale, "%.1f MB", bytes / (1L shl 20).toDouble())
    else -> "${bytes / 1024} KB"
}

/** Hanya mencatat lokasi (URI) file. File tidak disentuh sampai hapus permanen. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("marks" + Remote.suffix, Context.MODE_PRIVATE)

    fun erased(): Set<String> = prefs.getStringSet("erase", emptySet())!!.toSet()
    fun kept(): Set<String> = prefs.getStringSet("keep", emptySet())!!.toSet()
    fun save(erase: Set<String>, keep: Set<String>) {
        prefs.edit().putStringSet("erase", erase.toSet()).putStringSet("keep", keep.toSet()).apply()
    }

    /** Kapan (ms) tiap media ditandai erase, untuk pengurutan "masuk erase". Entri lama sebelum fitur ini tidak punya waktu. */
    fun erasedAt(): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (e in prefs.getStringSet("erase_at", emptySet())!!) {
            val i = e.indexOf('|')
            if (i <= 0) continue
            val t = e.substring(0, i).toLongOrNull() ?: continue
            out[e.substring(i + 1)] = t
        }
        return out
    }
    fun saveErasedAt(m: Map<String, Long>) {
        prefs.edit().putStringSet("erase_at", m.mapTo(HashSet()) { "${it.value}|${it.key}" }).apply()
    }

    var eraseSort: String
        get() = prefs.getString("eraseSort", "ADDED_NEWEST") ?: "ADDED_NEWEST"
        set(v) { prefs.edit().putString("eraseSort", v).apply() }

    var eraseSeparators: Boolean
        get() = prefs.getBoolean("eraseSep", true)
        set(v) { prefs.edit().putBoolean("eraseSep", v).apply() }

    private val rotPrefs = context.getSharedPreferences("preview_rot", Context.MODE_PRIVATE)

    /** Rotasi preview (derajat, kelipatan 90). Hanya tampilan, file tidak diubah. */
    fun rotation(key: String): Int = rotPrefs.getInt(key, 0)
    fun setRotation(key: String, degrees: Int) {
        rotPrefs.edit().apply { if (degrees == 0) remove(key) else putInt(key, degrees) }.apply()
    }

    fun favs(): Set<String> = prefs.getStringSet("fav", emptySet())!!.toSet()
    fun saveFavs(f: Set<String>) { prefs.edit().putStringSet("fav", f.toSet()).apply() }

    /** Latar foto transparan di penampil: 0 = papan catur, 1 = putih, 2 = hitam */
    var alphaBg: Int
        get() = prefs.getInt("alphaBg", 0)
        set(v) { prefs.edit().putInt("alphaBg", v).apply() }

    /** Pembatas tanggal di tab Foto/Video (semua folder) */
    var mediaSeparators: Boolean
        get() = prefs.getBoolean("mediaSep", true)
        set(v) { prefs.edit().putBoolean("mediaSep", v).apply() }

    /** Urutan tab Foto/Video (nama enum Sort) */
    var mediaSort: String
        get() = prefs.getString("mediaSort", Sort.NEWEST.name) ?: Sort.NEWEST.name
        set(v) { prefs.edit().putString("mediaSort", v).apply() }

    /** Urutan tab Favorit (nama enum Sort) */
    var favSort: String
        get() = prefs.getString("favSort", Sort.NEWEST.name) ?: Sort.NEWEST.name
        set(v) { prefs.edit().putString("favSort", v).apply() }

    var favAlbumView: Boolean
        get() = prefs.getBoolean("favAlbumView", false)
        set(v) { prefs.edit().putBoolean("favAlbumView", v).apply() }

    var albumListSort: String
        get() = prefs.getString("albumListSort", "NEWEST") ?: "NEWEST"
        set(v) { prefs.edit().putString("albumListSort", v).apply() }

    /** Folder album yang sedang dibuka saat app ditutup; null = tampilan default (Foto & Video). Dipakai pulih saat cold start. */
    var lastFolder: String?
        get() = prefs.getString("lastFolder", null)
        set(v) { prefs.edit().apply { if (v == null) remove("lastFolder") else putString("lastFolder", v) }.apply() }

    /** Tampilkan media yang sudah ditandai erase di galeri (gelap, dengan ikon erase). Default mati. */
    var showErased: Boolean
        get() = prefs.getBoolean("showErased", false)
        set(v) { prefs.edit().putBoolean("showErased", v).apply() }

    /** True kalau app ditutup saat berada di tab Album (daftar album atau isi sebuah folder). */
    var lastAlbumTab: Boolean
        get() = prefs.getBoolean("lastAlbumTab", false)
        set(v) { prefs.edit().putBoolean("lastAlbumTab", v).apply() }

    /** Urutan terakhir tiap tampilan, dipakai membuat snapshot layar pertama sesuai urutan yang dilihat. */
    val mediaSortEnum: Sort
        get() = runCatching { Sort.valueOf(mediaSort) }.getOrDefault(Sort.NEWEST).takeIf { it in GallerySorts } ?: Sort.NEWEST
    val favSortEnum: Sort
        get() = runCatching { Sort.valueOf(favSort) }.getOrDefault(Sort.NEWEST).takeIf { it in GallerySorts } ?: Sort.NEWEST
    val albumSortEnum: Sort
        get() = runCatching { Sort.valueOf(albumSort) }.getOrDefault(Sort.NEWEST)

    var albumSeparators: Boolean
        get() = prefs.getBoolean("albumSep", false)
        set(v) { prefs.edit().putBoolean("albumSep", v).apply() }

    var albumSort: String
        get() = prefs.getString("albumSort", Sort.NEWEST.name) ?: Sort.NEWEST.name
        set(v) { prefs.edit().putString("albumSort", v).apply() }

    var skipMarked: Boolean
        get() = prefs.getBoolean("skip", true)
        set(v) { prefs.edit().putBoolean("skip", v).apply() }

    var buttonsRight: Boolean
        get() = prefs.getBoolean("right", false)
        set(v) { prefs.edit().putBoolean("right", v).apply() }
}
