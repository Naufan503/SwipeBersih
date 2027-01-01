package com.swipebersih.app

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Mode Viewer: media ada di laptop (server/pilah_server.py). Hanya aktif di proses ":viewer",
 * jadi galeri HP di proses utama tidak tersentuh. Semua fungsi jaringan dipanggil di luar main thread.
 */
object Remote {
    @Volatile var active = false
        private set
    @Volatile private var base = ""
    @Volatile private var pin = ""
    var serverName = ""
        private set

    /** Daftar terakhir: id -> media (dipakai RemoteProvider). */
    @Volatile var items: Map<Long, Media> = emptyMap()
        private set

    /** Key media yang sudah ada di .trash laptop. */
    @Volatile var trashed: Set<String> = emptySet()
        private set

    /** Kegagalan thumbnail terakhir, ditampilkan di bar atas. */
    @Volatile var problem: String? = null

    /** Pesan pendek untuk pengguna. */
    fun explain(e: Throwable): String = when (e) {
        is java.net.SocketException, is java.net.SocketTimeoutException, is java.net.UnknownHostException ->
            "Laptop tidak terjangkau. Cek server masih jalan dan HP satu jaringan."
        else -> e.message ?: "Terjadi kesalahan"
    }

    fun bitmap(context: Context, m: Media, px: Int): Bitmap? = try {
        val id = Uri.parse(m.key).lastPathSegment!!.toLong()
        val size = if (px <= 384) 384 else 768
        val dir = File(context.cacheDir, "remote_thumbs2").apply { mkdirs() }
        val file = File(dir, "${id}_${m.size}_${m.date}_$size.jpg")
        if (!file.exists()) {
            waitTurn(id)
            val tmp = File.createTempFile("thumb", null, dir)
            tmp.writeBytes(thumb(id, size))
            tmp.renameTo(file)
        }
        val bmp = BitmapFactory.decodeFile(file.path)
        if (bmp == null) { file.delete(); throw IOException("Thumbnail rusak") }
        problem = null
        bmp
    } catch (e: Exception) {
        problem = explain(e)
        null
    }

    /** Kemajuan thumbnail di laptop: selesai to total. */
    fun status(): Pair<Int, Int> {
        val o = JSONObject(String(get("/status")))
        return o.getInt("done") to o.getInt("total")
    }

    // Prioritas: foto yang sedang dilihat diunduh dulu; thumbnail dan foto sekitar menunggu
    @Volatile private var focus = -1L
    @Volatile private var focusDone = true

    fun setFocus(uri: Uri?) {
        val id = uri?.lastPathSegment?.toLongOrNull()
        val m = id?.let { items[it] }
        focusDone = m == null || m.isVideo || m.mime == "image/gif"
        focus = id ?: -1L
    }

    /** Paling lama 3 detik supaya antrean tidak pernah macet. Bisa dibatalkan lewat interrupt. */
    private fun waitTurn(id: Long) {
        var n = 0
        while (!focusDone && id != focus && n++ < 150) Thread.sleep(20)
    }

    /** Ulangi aksi kalau jaringan putus sebentar (aman diulang). */
    private fun <T> retry(block: () -> T): T {
        repeat(2) {
            try {
                return block()
            } catch (e: java.net.SocketException) {
                Thread.sleep(800)
            } catch (e: java.net.SocketTimeoutException) {
                Thread.sleep(800)
            }
        }
        return block()
    }

    private val previewLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private const val PREVIEW_CACHE = 300L * 1024 * 1024

    /**
     * Foto seukuran layar HP (bukan file asli), disimpan di cache paling banyak 300 MB.
     * Null = bukan foto laptop atau server tidak bisa membuatnya (GIF, format asing): pakai file asli.
     */
    fun preview(context: Context, uri: Uri): File? {
        if (!active || uri.authority != "${context.packageName}.remote") return null
        val id = uri.lastPathSegment?.toLongOrNull() ?: return null
        val m = items[id] ?: return null
        if (m.isVideo || m.mime == "image/gif") return null
        val screen = context.resources.displayMetrics
        val w = minOf(screen.widthPixels, screen.heightPixels)
        val h = maxOf(screen.widthPixels, screen.heightPixels)
        val dir = File(context.cacheDir, "remote_preview").apply { mkdirs() }
        val file = File(dir, "${id}_${m.size}_${m.date}_${w}x$h.jpg")
        if (!file.exists()) waitTurn(id)
        val result = synchronized(previewLocks.getOrPut(file.name) { Any() }) {
            try {
                if (!file.exists()) {
                    val bytes = get("/preview/$id?w=$w&h=$h")
                    val tmp = File.createTempFile("prev", null, dir)
                    tmp.writeBytes(bytes)
                    tmp.renameTo(file)
                    trim(dir)
                }
                file.setLastModified(System.currentTimeMillis())
                file
            } catch (e: Exception) {
                problem = explain(e)
                null
            }
        }
        if (id == focus) focusDone = true
        return result
    }

    /** Buang preview yang paling lama tidak dilihat kalau melewati batas. */
    @Synchronized
    private fun trim(dir: File) {
        val files = dir.listFiles()?.filter { it.name.endsWith(".jpg") } ?: return
        var total = files.sumOf { it.length() }
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= PREVIEW_CACHE) break
            total -= f.length()
            f.delete()
        }
    }

    /** Akhiran nama penyimpanan supaya tanda dan cache tidak bercampur dengan galeri HP. */
    val suffix: String get() = if (active) "_remote" else ""

    private fun open(path: String): HttpURLConnection =
        (URL(base + path).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 60000
            setRequestProperty("X-Pin", pin)
        }

    private fun check(c: HttpURLConnection, vararg ok: Int) {
        val code = c.responseCode
        if (code in ok) return
        val detail = runCatching { JSONObject(c.errorStream.use { String(it.readBytes()) }).getString("error") }.getOrNull()
        c.disconnect()
        throw IOException(detail ?:
            when (code) {
                401 -> "PIN salah"
                429 -> "Terlalu banyak PIN salah, tunggu 1 menit"
                else -> "Server menjawab $code"
            }
        )
    }

    private fun get(path: String): ByteArray {
        val c = open(path)
        check(c, 200)
        return c.inputStream.use { it.readBytes() }
    }

    fun connect(context: Context, address: String, code: String): List<Media> {
        var a = address.trim().removePrefix("http://").trimEnd('/')
        if (':' !in a) a += ":8765"
        base = "http://$a"
        pin = code.trim()
        val list = fetch(context)
        active = true
        return list
    }

    fun disconnect() {
        active = false
        items = emptyMap()
    }

    /** Ambil daftar dari laptop; favorit mengikuti laptop. */
    fun fetch(context: Context): List<Media> {
        val o = JSONObject(String(get("/list")))
        serverName = o.getString("name")
        val a = o.getJSONArray("items")
        val map = LinkedHashMap<Long, Media>()
        val favs = HashSet<String>()
        val bin = HashSet<String>()
        for (i in 0 until a.length()) {
            val j = a.getJSONObject(i)
            val id = j.getLong("id")
            val video = j.getBoolean("video")
            val m = Media(
                uri = Uri.parse("content://${context.packageName}.remote/${if (video) "video" else "image"}/$id"),
                isVideo = video, folder = j.getString("folder"), date = j.getLong("date"),
                size = j.getLong("size"), name = j.getString("name"), relPath = j.getString("relPath"),
                mime = j.getString("mime"), durationMs = j.getLong("duration"),
                width = j.getInt("width"), height = j.getInt("height")
            )
            map[id] = m
            if (j.getBoolean("fav")) favs += m.key
            if (j.getBoolean("trashed")) bin += m.key
        }
        items = map
        val prefs = context.getSharedPreferences("marks_remote", Context.MODE_PRIVATE)
        // tanda Erase di HP dipertahankan; isi .trash laptop selalu ikut tampil di tab Erase
        val marked = prefs.getStringSet("erase", emptySet())!!.filterTo(HashSet()) { it !in trashed }
        marked.retainAll(map.values.mapTo(HashSet()) { it.key })
        marked.addAll(bin)
        trashed = bin
        prefs.edit().putStringSet("fav", favs).putStringSet("erase", marked).apply()
        return map.values.toList()
    }

    fun thumb(id: Long, size: Int): ByteArray = get("/thumb/$id?s=$size")

    /** Sebagian isi file mulai [offset]. */
    fun range(id: Long, offset: Long, length: Int): ByteArray {
        val c = open("/file/$id")
        c.setRequestProperty("Range", "bytes=$offset-${offset + length - 1}")
        check(c, 206)
        return c.inputStream.use { it.readBytes() }
    }

    private fun post(path: String, body: JSONObject): JSONObject {
        val c = open(path)
        c.requestMethod = "POST"
        c.doOutput = true
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        check(c, 200)
        return JSONObject(c.inputStream.use { String(it.readBytes()) })
    }

    private fun ids(list: Collection<String>) = JSONArray().also { a ->
        list.forEach { a.put(Uri.parse(it).lastPathSegment!!.toLong()) }
    }

    fun setFav(keys: Collection<String>, on: Boolean) {
        if (keys.isNotEmpty()) retry { post("/fav", JSONObject().put("ids", ids(keys)).put("on", on)) }
    }

    private fun act(path: String, keys: Collection<String>, extra: JSONObject.() -> Unit = {}): Int =
        JSONObject().put("ids", ids(keys)).apply(extra).let { body ->
            // salin / pindah tidak diulang: bisa jadi ganda
            (if (path == "/paste") post(path, body) else retry { post(path, body) }).getJSONArray("done").length()
        }

    /** Semua mengembalikan jumlah file yang berhasil. */
    fun trash(keys: Collection<String>) = act("/trash", keys)
    fun restore(keys: Collection<String>) = act("/restore", keys)
    fun delete(keys: Collection<String>) = act("/delete", keys)
    fun paste(keys: Collection<String>, folder: String, cut: Boolean) =
        act("/paste", keys) { put("folder", folder).put("cut", cut) }

    /** Kirim satu file HP ke folder di laptop. */
    fun upload(context: Context, uri: Uri, folder: String, onBytes: (Long, Long) -> Unit) {
        var name = ""
        var size = -1L
        var date = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                fun col(n: String) = c.getColumnIndex(n)
                col("_display_name").takeIf { it >= 0 }?.let { name = c.getString(it) ?: "" }
                col("_size").takeIf { it >= 0 }?.let { size = c.getLong(it) }
                col("datetaken").takeIf { it >= 0 }?.let { date = c.getLong(it) }
                if (date == 0L) col("date_modified").takeIf { it >= 0 }?.let { date = c.getLong(it) * 1000 }
            }
        }
        if (name.isEmpty() || size < 0) throw IOException("info file tidak terbaca")
        val c = open("/upload?name=${Uri.encode(name)}&folder=${Uri.encode(folder)}&date=$date")
        c.requestMethod = "POST"
        c.doOutput = true
        c.setFixedLengthStreamingMode(size)
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("file tidak bisa dibaca")
        input.use { i -> c.outputStream.use { o -> copyCounted(i, o) { onBytes(it, size) } } }
        check(c, 200)
        c.disconnect()
    }

    private fun copyCounted(input: java.io.InputStream, out: java.io.OutputStream, onCount: (Long) -> Unit): Long {
        val buf = ByteArray(128 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return total
            out.write(buf, 0, n)
            total += n
            onCount(total)
        }
    }

    fun idOf(m: Media) = Uri.parse(m.key).lastPathSegment!!.toLong()

    /** Unduh dari laptop ke galeri HP (DCIM/Laptop). [path] = /file/.. atau /trimfile.. */
    fun download(context: Context, path: String, name: String, mime: String, video: Boolean, date: Long,
                 onBytes: (Long, Long) -> Unit) {
        val c = open(path)
        check(c, 200)
        val total = c.contentLengthLong
        val resolver = context.contentResolver
        val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/Laptop/")
            put(MediaStore.MediaColumns.DATE_TAKEN, date)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Tidak bisa membuat file di HP")
        try {
            val got = c.inputStream.use { i -> resolver.openOutputStream(uri)!!.use { o -> copyCounted(i, o) { onBytes(it, total) } } }
            if (total >= 0 && got != total) throw IOException("Transfer terputus")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** Potong video di laptop dan simpan salinannya di sana. */
    fun trim(m: Media, start: Double, end: Double) {
        post("/trim", JSONObject().put("ids", JSONArray().put(idOf(m))).put("start", start).put("end", end))
    }
}
