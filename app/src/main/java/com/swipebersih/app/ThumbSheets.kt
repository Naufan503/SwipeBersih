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
 * Penyimpanan (filesDir/sheets): s<N>.webp per lembar dan index.bin (id media -> nomor entri).
 * Entri e berada di lembar e / 64, posisi e % 64. Entri -1 = thumbnail gagal dibuat (tidak dicoba ulang).
 * Pembuatan jalan di latar belakang, dari media terbaru ke terlama, dan bisa dilanjutkan.
 */
object ThumbSheets {
    const val CELL = 96
    /** inSampleSize per tingkat resolusi: 0 = 96px, 1 = 48px, 2 = 24px per thumbnail */
    private val LODS = intArrayOf(1, 2, 4)
    const val PER_ROW = 8
    const val PER_SHEET = PER_ROW * PER_ROW
    private const val SHEET_PX = CELL * PER_ROW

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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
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
    private val maxMem = Runtime.getRuntime().maxMemory()
    private val cache = object : LruCache<Int, Bitmap>((maxMem / 7).toInt().coerceIn(28 shl 20, 72 shl 20)) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount
    }
    private val lowCache = object : LruCache<Int, Bitmap>((maxMem / 8).toInt().coerceIn(24 shl 20, 40 shl 20)) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount
    }
    private fun cacheFor(lod: Int): LruCache<Int, Bitmap> = if (lod == LODS.size - 1) lowCache else cache
    private val loading = HashSet<Int>()
    private val failed = HashSet<Int>()

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val srcRect = Rect()
    private val dstRect = Rect()

    /** Nomor entri untuk media ini; -2 = belum ada, -1 = gagal dibuat, >= 0 = valid. */
    fun slotOf(m: Media): Int = index[m.tid] ?: -2

    /**
     * Tingkat resolusi lembar untuk tile sebesar [tilePx]: thumbnail terkecil yang ukurannya cukup.
     * Boleh diperbesar sampai sekitar 18%: tanpa ini grid 13-14 kolom (tile 51-55px) memakai lembar 96px
     * yang 4x lebih besar di memori, sehingga muatan layar melebihi cache dan tile berkedip kosong.
     */
    fun lodFor(tilePx: Float): Int {
        for (i in LODS.indices.reversed()) if ((CELL / LODS[i]) * 1.18f >= tilePx) return i
        return 0
    }

    /** Jumlah lembar yang muat di cache pada tingkat [lod] (lembar didekode sebagai RGB_565). */
    fun capacity(lod: Int): Int {
        val side = SHEET_PX / LODS[lod]
        return (cacheFor(lod).maxSize().toLong() / (side * side * 2L)).toInt().coerceAtLeast(1)
    }

    /**
     * Turunkan tingkat resolusi jika layar butuh terlalu banyak lembar berbeda sekaligus (mis. urutan ukuran:
     * foto bertetangga berasal dari lembar yang acak). Jika tidak, cache terus penuh-terbuang dan lembar
     * didekode ulang tanpa henti: berat, dan tile bergantian tajam / buram (berkedip).
     */
    fun fitLod(base: Int, distinctSheets: Int): Int {
        var lod = base
        while (lod < LODS.size - 1 && distinctSheets > capacity(lod) * 0.6f) lod++
        return lod
    }

    /** Dipanggil grid tiap menggambar. Permintaan dekode yang tidak diminta lagi beberapa gambar terakhir dibatalkan. */
    @Volatile private var frame = 0
    private val wanted = ConcurrentHashMap<Int, Int>()
    fun nextFrame() { frame++ }

    /** Minta lembar [n] pada tingkat [lod] didekode (tidak mengembalikan apa-apa). */
    fun ensure(n: Int, lod: Int) {
        if (buildSheet == n) return
        val key = n * 4 + lod
        if (cacheFor(lod).get(key) != null) return
        wanted[key] = frame
        val d = dir ?: return
        val start = synchronized(loadLock) { key !in failed && loading.add(key) }
        if (!start) return
        scope.launch {
            try {
                decodeGate.withPermit {
                    // sudah lewat layar saat giliran tiba (scroll cepat): lewati, minta lagi kalau muncul lagi
                    if (frame - (wanted[key] ?: frame) > 20) return@withPermit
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

    /**
     * Pastikan semua media di [list] punya thumbnail mini. Aman dipanggil berulang:
     * yang sudah ada di index dilewati, pekerjaan lama dibatalkan lalu dilanjutkan.
     */
    fun sync(context: Context, list: List<Media>) {
        val app = context.applicationContext
        job?.cancel()
        job = scope.launch {
            ensureLoaded(app)
            val todo = list.sortedByDescending { it.date }.filter { !index.containsKey(it.tid) }
            progressTotal = list.size
            progressDone = list.size - todo.size
            if (todo.isEmpty()) return@launch
            try {
                for (batch in todo.chunked(16)) {
                    ensureActive()
                    val smalls = coroutineScope {
                        batch.map { m -> async { buildGate.withPermit { loadSmall(app, m) } } }.awaitAll()
                    }
                    synchronized(lock) {
                        for (i in batch.indices) {
                            val b = smalls[i]
                            if (b == null) index[batch[i].tid] = -1 else place(batch[i].tid, b)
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
    }

    // ---- internal ----

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        val d = File(context.filesDir, "sheets").also { it.mkdirs() }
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
        val t = context.contentResolver.loadThumbnail(m.uri, Size(CELL, CELL), null)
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
