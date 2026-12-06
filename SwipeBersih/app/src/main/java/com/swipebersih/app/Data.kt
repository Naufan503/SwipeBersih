package com.swipebersih.app

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.time.DayOfWeek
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
    val size: Long
) {
    val key: String get() = uri.toString()
}

enum class Group(val label: String) { ALL("Semua"), MONTH("Per bulan"), WEEK("Per minggu"), FOLDER("Per folder") }

enum class Sort(val label: String) {
    NEWEST("Terbaru"), OLDEST("Terlama"), LARGEST("Terbesar"), SMALLEST("Terkecil")
}

fun loadMedia(context: Context): List<Media> {
    val result = mutableListOf<Media>()
    fun query(base: Uri, isVideo: Boolean) {
        val columns = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE
        )
        context.contentResolver.query(base, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val taken = c.getLong(2)
                result += Media(
                    uri = ContentUris.withAppendedId(base, c.getLong(0)),
                    isVideo = isVideo,
                    folder = c.getString(1) ?: "Lainnya",
                    date = if (taken > 0) taken else c.getLong(3) * 1000,
                    size = c.getLong(4)
                )
            }
        }
    }
    query(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), false)
    query(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true)
    return result
}

private val locale = Locale("id", "ID")
private val monthFormat = DateTimeFormatter.ofPattern("MMMM yyyy", locale)
private val dayFormat = DateTimeFormatter.ofPattern("d MMM yyyy", locale)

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
    private val prefs = context.getSharedPreferences("marks", Context.MODE_PRIVATE)

    fun erased(): Set<String> = prefs.getStringSet("erase", emptySet())!!.toSet()
    fun kept(): Set<String> = prefs.getStringSet("keep", emptySet())!!.toSet()
    fun save(erase: Set<String>, keep: Set<String>) {
        prefs.edit().putStringSet("erase", erase.toSet()).putStringSet("keep", keep.toSet()).apply()
    }

    var skipMarked: Boolean
        get() = prefs.getBoolean("skip", true)
        set(v) { prefs.edit().putBoolean("skip", v).apply() }

    var buttonsRight: Boolean
        get() = prefs.getBoolean("right", false)
        set(v) { prefs.edit().putBoolean("right", v).apply() }
}
