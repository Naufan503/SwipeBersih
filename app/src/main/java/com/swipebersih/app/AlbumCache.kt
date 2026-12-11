package com.swipebersih.app

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Cache ringkasan album (nama, cover, jumlah, ukuran) di disk, dipakai untuk menampilkan tab Album
 * seketika saat cold start sebelum seluruh MediaStore selesai dimuat. Dibuat ulang setiap daftar
 * lengkap selesai dimuat, jadi isinya selalu menyusul yang terbaru.
 */
internal fun Media.toJson(): JSONObject = JSONObject().apply {
    put("uri", uri.toString()); put("v", isVideo); put("folder", folder)
    put("date", date); put("size", size); put("n", name); put("rel", relPath)
    put("mime", mime); put("dur", durationMs); put("w", width); put("h", height)
}

internal fun mediaFromJson(c: JSONObject): Media = Media(
    uri = Uri.parse(c.getString("uri")), isVideo = c.getBoolean("v"),
    folder = c.getString("folder"), date = c.getLong("date"), size = c.getLong("size"),
    name = c.optString("n"), relPath = c.optString("rel"), mime = c.optString("mime"),
    durationMs = c.optLong("dur"), width = c.optInt("w"), height = c.optInt("h")
)

object AlbumCache {
    private const val FILE = "albums_cache.json"

    fun load(context: Context): List<AlbumInfo>? = try {
        val f = File(context.filesDir, FILE)
        if (!f.exists()) null else {
            val arr = JSONArray(f.readText())
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val c = o.getJSONObject("cover")
                AlbumInfo(
                    name = o.getString("name"),
                    cover = Media(
                        uri = Uri.parse(c.getString("uri")), isVideo = c.getBoolean("v"),
                        folder = c.getString("folder"), date = c.getLong("date"), size = c.getLong("size"),
                        name = c.optString("n"), relPath = c.optString("rel"), mime = c.optString("mime"),
                        durationMs = c.optLong("dur"), width = c.optInt("w"), height = c.optInt("h")
                    ),
                    count = o.getInt("count"), size = o.getLong("size")
                )
            }
        }
    } catch (e: Exception) {
        null
    }

    fun save(context: Context, albums: List<AlbumInfo>) {
        try {
            val arr = JSONArray()
            for (a in albums) {
                val c = a.cover
                arr.put(JSONObject().apply {
                    put("name", a.name); put("count", a.count); put("size", a.size)
                    put("cover", JSONObject().apply {
                        put("uri", c.uri.toString()); put("v", c.isVideo); put("folder", c.folder)
                        put("date", c.date); put("size", c.size); put("n", c.name); put("rel", c.relPath)
                        put("mime", c.mime); put("dur", c.durationMs); put("w", c.width); put("h", c.height)
                    })
                })
            }
            val tmp = File(context.filesDir, "$FILE.tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(File(context.filesDir, FILE))
        } catch (_: Exception) {
        }
    }
}
