package com.swipebersih.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Cache thumbnail mini (96px) yang dikemas dalam "lembar" (sheet): satu lembar = 8x8 thumbnail
 * = satu gambar WebP 768x768. Dipakai grid rapat (lebih dari OpenCols = 6 kolom): grid menggambar
 * langsung dari lembar, tanpa memanggil sistem per foto.
 *
 * Ada DUA set lembar dengan isi yang sama tetapi urutan penempatan berbeda:
 *  - [date]: thumbnail ditaruh berurutan dari terbaru ke terlama. Dipakai saat urut tanggal (terbaru / terlama):
 *    tile yang bersebelahan di layar ada di lembar yang sama, jadi hanya sedikit lembar yang didekode.
 *  - [size]: thumbnail ditaruh berurutan dari ukuran terbesar ke terkecil. Dipakai saat urut ukuran (terbesar /
 *    terkecil). Dengan satu set saja, urut ukuran mengambil tile dari lembar yang tersebar di mana-mana (berat);
 *    di set ini tile bertetangga ukuran juga bertetangga di lembar. Terkecil = urutan yang sama dibaca terbalik.
 *
 * Penyimpanan per set (filesDir/<nama>): s<N>.webp per lembar dan index.bin (id media -> nomor entri).
 * Set tanggal: "sheets" (sama dengan versi lama, cache lama tetap terpakai); set ukuran: "sheets_size".
 * Entri e berada di lembar e / 64, posisi e % 64. Entri -1 = thumbnail gagal dibuat (tidak dicoba ulang).
 * Pembuatan jalan di latar belakang, dari terbaru ke terlama (set tanggal) lalu dari terbesar ke terkecil (set ukuran),
 * dan bisa dilanjutkan. Set yang sedang dilihat dibuat lebih dulu ([prefer]).
 */
/** inSampleSize per tingkat resolusi: 0 = 96px, 1 = 48px, 2 = 24px per thumbnail (top-level: aman dipakai saat inisialisasi) */
private val LODS = intArrayOf(1, 2, 4)

object ThumbSheets {
    const val CELL = 96
    const val PER_ROW = 8
    const val PER_SHEET = PER_ROW * PER_ROW
    internal const val SHEET_PX = CELL * PER_ROW

    val date = SheetSet("sheets", "", { true }, compareByDescending<Media> { it.date })
    val size = SheetSet("sheets_size", "ukuran ", { true }, compareByDescending<Media> { it.size })
    /** Hanya video: tanpa ini daftar video saja (tab Video) mengambil tile dari lembar yang tersebar di antara foto. */
    val videoDate = SheetSet("sheets_video", "video ", { it.isVideo }, compareByDescending<Media> { it.date })
    val videoSize = SheetSet("sheets_video_size", "video ukuran ", { it.isVideo }, compareByDescending<Media> { it.size })

    private val every = listOf(date, size, videoDate, videoSize)

    /** Set untuk daftar yang tampil: [videoOnly] = isinya video semua, [bySize] = diurutkan menurut ukuran. */
    fun of(bySize: Boolean, videoOnly: Boolean = false): SheetSet = when {
        videoOnly -> if (bySize) videoSize else videoDate
        else -> if (bySize) size else date
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var lastApp: Context? = null
    private var lastList: List<Media>? = null
    private var preferred: SheetSet = date

    /**
     * Tingkat resolusi lembar untuk tile sebesar [tilePx]: thumbnail terkecil yang ukurannya cukup.
     * Boleh diperbesar sampai sekitar 18%: tanpa ini grid 13-14 kolom (tile 51-55px) memakai lembar 96px
     * yang 4x lebih besar di memori, sehingga muatan layar melebihi cache dan tile berkedip kosong.
     */
    fun lodFor(tilePx: Float): Int {
        for (i in LODS.indices.reversed()) if ((CELL / LODS[i]) * 1.18f >= tilePx) return i
        return 0
    }

    /**
     * Pastikan semua media di [list] punya thumbnail mini di semua set. Aman dipanggil berulang:
     * yang sudah ada di index dilewati, pekerjaan lama dibatalkan lalu dilanjutkan.
     */
    @Synchronized
    fun sync(context: Context, list: List<Media>) {
        val app = context.applicationContext
        lastApp = app
        lastList = list
        job?.cancel()
        val order = listOf(preferred) + every.filter { it !== preferred }
        job = scope.launch {
            for (set in order) set.build(app, list)
        }
    }

    /**
     * Set yang sedang ditampilkan grid dibuat lebih dulu (dipanggil saat grid rapat muncul / urutan berganti).
     * Cache bitmap set lain dikosongkan supaya memori tidak berlipat.
     */
    @Synchronized
    fun prefer(set: SheetSet) {
        for (o in every) if (o !== set) o.trimCache()
        if (preferred === set) return
        preferred = set
        val a = lastApp ?: return
        val l = lastList ?: return
        if (every.all { it.complete }) return
        sync(a, l)
    }
}

class SheetSet internal constructor(
    private val dirName: String,
    /** Awalan teks progres ("ukuran ", "video ", ...). */
    val label: String,
    private val accepts: (Media) -> Boolean,
    private val order: Comparator<Media>
) {
    private val CELL = ThumbSheets.CELL
    private val PER_ROW = ThumbSheets.PER_ROW
    private val PER_SHEET = ThumbSheets.PER_SHEET
    private val SHEET_PX = ThumbSheets.SHEET_PX

    /** Naik tiap ada entri baru di index (grid menghitung ulang peta slot). */
    var indexVer by mutableIntStateOf(0)
        private set

    /** Naik tiap lembar selesai didekode (grid menggambar ulang). */
    var decodeVer by mutableIntStateOf(0)
        private set

    /** Kemajuan pembuatan: selesai / total media. */
    var progressDone by mutableIntStateOf(0)
        private set
    var progressTotal by mutableIntStateOf(0)
        private set

    val complete: Boolean get() = loaded && progressDone >= progressTotal

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val buildGate = Semaphore(4)
    private val decodeGate = Semaphore(3)
    private val lock = Any()      // pembuatan lembar (pekerjaan latar)
    private val loadLock = Any()  // daftar dekode; dipakai thread gambar, jangan ditahan lama

    private val index = ConcurrentHashMap<Long, Int>()
    private var loaded = false
    private var nextEntry = 0
    private var dir: File? = null

    @Volatile private var building: Bitmap? = null
    @Volatile private var buildSheet = -1

    // kunci = lembar * 4 + tingkat resolusi.
    // Dua cache terpisah: lembar besar (96px / 48px) dan lembar kasar 24px yang kecil. Lembar kasar selalu
    // muat banyak, jadi bisa dipakai sebagai cadangan (buram, bukan kosong) saat lembar besar terbuang dari cache.
    // Tiap set punya cache sendiri; yang tampil di layar hanya satu set, jadi memori tidak berlipat.
    private val maxMem = Runtime.getRuntime().maxMemory()
    private val cache = object : LruCache<Int, Bitmap>((maxMem / 8).toInt().coerceIn(24 shl 20, 64 shl 20)) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount
    }
    private val lowCache = object : LruCache<Int, Bitmap>((maxMem / 12).toInt().coerceIn(16 shl 20, 40 shl 20)) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount
    }
    private fun cacheFor(lod: Int): LruCache<Int, Bitmap> = if (lod == LODS.size - 1) lowCache else cache
    private val loading = HashSet<Int>()
    private val failed = HashSet<Int>()

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val srcRect = Rect()
    private val dstRect = Rect()

    /** Kosongkan bitmap di memori (file di penyimpanan tetap); dipakai saat set ini tidak sedang ditampilkan. */
    fun trimCache() { cache.evictAll(); lowCache.evictAll() }

    /** Nomor entri untuk media ini; -2 = belum ada, -1 = gagal dibuat, >= 0 = valid. */
    fun slotOf(m: Media): Int = index[m.tid] ?: -2

    /** Minta lembar [n] pada tingkat [lod] didekode (tidak mengembalikan apa-apa). */
    fun ensure(n: Int, lod: Int) {
        if (buildSheet == n) return
        val key = n * 4 + lod
        if (cacheFor(lod).get(key) != null) return
        val d = dir ?: return
        val start = synchronized(loadLock) { key !in failed && loading.add(key) }
        if (!start) return
        scope.launch {
            try {
                decodeGate.withPermit {
                    val f = File(d, "s$n.webp")
                    val bmp = if (f.exists()) {
                        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
                            inPreferredConfig = Bitmap.Config.RGB_565
                            inSampleSize = LODS[lod]
                        })
                    } else null
                    if (bmp != null) {
                        cacheFor(lod).put(key, bmp)
                        decodeVer++
                    } else {
                        synchronized(loadLock) { failed.add(key) }
                    }
                }
            } finally {
                synchronized(loadLock) { loading.remove(key) }
            }
        }
    }

    /**
     * Lembar [n] sebagai bitmap. Ukuran per thumbnail = lebar bitmap / PER_ROW (tergantung tingkat resolusi).
     * Jika tingkat yang diminta belum siap, dipakai tingkat lain dari lembar yang sama (supaya tidak kosong sesaat);
     * null hanya jika lembar belum pernah didekode.
     */
    fun sheet(n: Int, lod: Int): Bitmap? {
        if (buildSheet == n) building?.let { return it }
        cacheFor(lod).get(n * 4 + lod)?.let { return it }
        ensure(n, lod)
        for (o in 0..2) if (o != lod) cacheFor(o).get(n * 4 + o)?.let { return it }
        // belum ada apa pun: minta juga versi kasar (kecil, cepat) supaya yang tampil buram, bukan hitam
        if (lod != LODS.size - 1) ensure(n, LODS.size - 1)
        return null
    }

    /** Buat thumbnail yang belum ada untuk [list], urutan penempatan mengikuti [order] set ini. */
    internal suspend fun build(app: Context, list: List<Media>) {
        ensureLoaded(app)
        val mine = list.filter(accepts)
        val todo = mine.sortedWith(order).filter { !index.containsKey(it.tid) }
        progressTotal = mine.size
        progressDone = mine.size - todo.size
        if (todo.isEmpty()) return
        try {
            for (batch in todo.chunked(16)) {
                currentCoroutineContext().ensureActive()
                val smalls = coroutineScope {
                    batch.map { m -> async { buildGate.withPermit { loadSmall(app, m) } } }.awaitAll()
                }
                synchronized(lock) {
                    for (i in batch.indices) {
                        val b = smalls[i]
                        // Mode Viewer: kegagalan (jaringan, SD card) tidak dicatat permanen, dicoba lagi nanti
                        if (b != null) place(batch[i].tid, b) else if (!Remote.active) index[batch[i].tid] = -1
                    }
                }
                progressDone += batch.size
                indexVer++
            }
        } finally {
            withContext(NonCancellable) { synchronized(lock) { flush() } }
            indexVer++
        }
    }

    // ---- internal ----

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        val d = File(context.filesDir, dirName + if (Remote.active) "_remote2" else "").also { it.mkdirs() }
        dir = d
        val f = File(d, "index.bin")
        if (f.exists()) {
            try {
                var ok = false
                DataInputStream(f.inputStream().buffered()).use { s ->
                    // versi 2 menyimpan ukuran thumbnail; versi/ukuran lain (cache lama) dibuang dan dibuat ulang
                    if (s.readInt() == 2 && s.readInt() == CELL) {
                        nextEntry = s.readInt()
                        val n = s.readInt()
                        repeat(n) { index[s.readLong()] = s.readInt() }
                        ok = true
                    }
                }
                if (!ok) {
                    index.clear()
                    nextEntry = 0
                    d.listFiles()?.forEach { it.delete() }
                }
            } catch (e: Exception) {
                index.clear()
                nextEntry = 0
            }
        }
        loaded = true
        indexVer++
    }

    private fun loadSmall(context: Context, m: Media): Bitmap? = try {
        val t = if (Remote.active) Remote.bitmap(context, m, CELL)!!
        else context.contentResolver.loadThumbnail(m.uri, Size(CELL, CELL), null)
        var b = if (t.config == Bitmap.Config.HARDWARE) t.copy(Bitmap.Config.ARGB_8888, false) else t
        // kecilkan bertahap supaya hasilnya halus (bukan satu lompatan 8x)
        while (b != null && minOf(b.width, b.height) >= CELL * 2) {
            b = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
        }
        b
    } catch (e: Exception) {
        null
    }

    /** Taruh thumbnail di slot berikutnya (center-crop persegi). Dipanggil dalam lock. */
    private fun place(tid: Long, thumb: Bitmap) {
        val e = nextEntry
        val sheet = e / PER_SHEET
        if (building == null || buildSheet != sheet) startSheet(sheet, e % PER_SHEET)
        val b = building ?: return
        val pos = e % PER_SHEET
        val side = minOf(thumb.width, thumb.height)
        srcRect.set((thumb.width - side) / 2, (thumb.height - side) / 2, (thumb.width + side) / 2, (thumb.height + side) / 2)
        val x = (pos % PER_ROW) * CELL
        val y = (pos / PER_ROW) * CELL
        dstRect.set(x, y, x + CELL, y + CELL)
        Canvas(b).drawBitmap(thumb, srcRect, dstRect, paint)
        index[tid] = e
        nextEntry = e + 1
        if (pos == PER_SHEET - 1) flush()
    }

    private fun startSheet(sheet: Int, firstFree: Int) {
        val d = dir ?: return
        var bmp: Bitmap? = null
        val f = File(d, "s$sheet.webp")
        // lembar yang belum penuh dilanjutkan dari file-nya
        if (firstFree > 0 && f.exists()) {
            bmp = try {
                BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
                    inMutable = true
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                })
            } catch (e: Exception) { null }
        }
        building = bmp ?: Bitmap.createBitmap(SHEET_PX, SHEET_PX, Bitmap.Config.ARGB_8888)
        buildSheet = sheet
        dropSheet(sheet)
    }

    private fun dropSheet(n: Int) {
        for (o in 0..2) cacheFor(o).remove(n * 4 + o)
        synchronized(loadLock) { for (o in 0..2) failed.remove(n * 4 + o) }
    }

    /** Tulis lembar yang sedang dibuat dan index ke penyimpanan. Dipanggil dalam lock. */
    private fun flush() {
        val d = dir ?: return
        val b = building
        if (b != null && buildSheet >= 0) {
            try {
                val tmp = File(d, "s$buildSheet.tmp")
                tmp.outputStream().use { b.compress(Bitmap.CompressFormat.WEBP_LOSSY, 72, it) }
                tmp.renameTo(File(d, "s$buildSheet.webp"))
            } catch (e: Exception) { /* abaikan: entri dibuat ulang di sesi berikutnya */ }
            dropSheet(buildSheet)
        }
        try {
            val tmp = File(d, "index.tmp")
            DataOutputStream(tmp.outputStream().buffered()).use { s ->
                s.writeInt(2)
                s.writeInt(CELL)
                s.writeInt(nextEntry)
                val snapshot = index.entries.toList()
                s.writeInt(snapshot.size)
                for ((k, v) in snapshot) { s.writeLong(k); s.writeInt(v) }
            }
            tmp.renameTo(File(d, "index.bin"))
        } catch (e: Exception) { /* abaikan */ }
    }
}
