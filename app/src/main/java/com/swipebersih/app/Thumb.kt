package com.swipebersih.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Thumbnail dari cache thumbnail sistem (ContentResolver.loadThumbnail).
 * Ukuran yang diminta = ukuran kotak di layar (piksel perangkat, dibulatkan ke tingkat tetap),
 * jadi zoom-out ke puluhan kolom hanya memuat bitmap kecil. Bitmap yang terlalu besar
 * dikecilkan sebelum masuk cache.
 *
 * Mode [sharp] (grid biasa, 6 kolom ke bawah sampai 1 kolom): loadThumbnail hanya memberi thumbnail sistem
 * (sekitar 512 px) yang lalu diperbesar, jadi buram di 1-2 kolom. Mode ini membaca file aslinya dengan
 * pengambilan sampel (ImageDecoder / MediaMetadataRetriever) langsung ke ukuran kotak di layar, tidak lebih besar.
 */
object ThumbCache {
    private val cacheMax = (Runtime.getRuntime().maxMemory() / 10).toInt().coerceIn(16 * 1024 * 1024, 96 * 1024 * 1024)
    private val cache = object : LruCache<String, Bitmap>(cacheMax) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val sizes = HashMap<String, MutableSet<Int>>()

    // Ukuran dibulatkan ke beberapa tingkat tetap, bukan kelipatan 8. Saat cubit dari 20 ke 40 kolom
    // ukuran kotak terus berubah, tapi tingkatnya sama, jadi bitmap di cache dipakai ulang dan tidak
    // ada yang dimuat ulang.
    private val steps = intArrayOf(64, 96, 128, 192, 256, 384, 512, 768, 1024)

    // Tingkat untuk mode tajam (kotak di layar 1 sampai 6 kolom). Batas atas 2560 = layar tinggi 1 kolom.
    private val sharpSteps = intArrayOf(192, 256, 384, 512, 768, 1024, 1280, 1600, 2048, 2560)

    fun bucketFor(px: Int): Int {
        for (s in steps) if (px <= s) return s
        return ((px + 7) / 8) * 8
    }

    fun sharpBucketFor(px: Int): Int {
        for (s in sharpSteps) if (px <= s) return s
        return sharpSteps.last()
    }

    // kunci cache mode tajam terpisah dari thumbnail sistem supaya tidak saling menimpa
    private fun prefix(key: String, sharp: Boolean) = if (sharp) "$key#s" else key

    fun exact(key: String, bucket: Int, sharp: Boolean = false): Bitmap? = cache.get("${prefix(key, sharp)}@$bucket")

    /** Placeholder sementara: bitmap lain yang ukurannya masih wajar (0.5x sampai 2x). */
    fun near(key: String, bucket: Int, sharp: Boolean = false): Bitmap? {
        val p = prefix(key, sharp)
        val list = synchronized(sizes) { sizes[p]?.toList() } ?: return null
        val b = list.filter { it in (bucket / 2)..(bucket * 2) }.minByOrNull { kotlin.math.abs(it - bucket) } ?: return null
        return cache.get("$p@$b")
    }

    /**
     * Bitmap terbesar yang sedang ada di cache memori untuk media ini (tajam maupun thumbnail sistem), ukuran apa
     * pun. Tidak pernah mendekode apa pun: murni "pinjam" dari cache. Dipakai sebagai frame pertama viewer dan
     * sebagai placeholder grid saat viewer baru ditutup.
     */
    fun best(key: String): Bitmap? {
        var out: Bitmap? = null
        var bestBucket = -1
        for (sharp in booleanArrayOf(true, false)) {
            val p = prefix(key, sharp)
            val list = synchronized(sizes) { sizes[p]?.toList() } ?: continue
            for (b in list) {
                if (b <= bestBucket) continue
                val bm = cache.get("$p@$b") ?: continue
                out = bm
                bestBucket = b
            }
        }
        return out
    }

    /** Placeholder cepat untuk mode tajam: versi tajam lain di dekatnya, thumbnail sistem kecil, atau apa pun yang ada. */
    fun placeholder(key: String, bucket: Int, quick: Int): Bitmap? =
        exact(key, bucket, true) ?: near(key, bucket, true) ?: exact(key, quick) ?: near(key, quick) ?: best(key)

    // ---- Jendela tenang untuk transisi viewer ----
    // Selama viewer terbuka dan sebentar setelah ditutup, decode tajam grid (mode sharp) ditahan: animasi buka / tutup
    // tidak berebut CPU / IO / memori dengan dekode ulang. Tile tetap tampil dari bitmap yang dipinjam dari cache.
    @Volatile var viewerOpen = false
    @Volatile private var holdUntil = 0L

    @Volatile private var closedAt = 0L

    fun holdSharp(ms: Long) {
        val now = android.os.SystemClock.uptimeMillis()
        holdUntil = max(holdUntil, now + ms)
        closedAt = now
    }

    /** true sebentar setelah viewer ditutup: tile grid yang belum punya gambar dimuat tanpa jeda tunggu. */
    fun recentlyClosed(): Boolean = !viewerOpen && android.os.SystemClock.uptimeMillis() - closedAt < 2000L

    /** Muat thumbnail sistem kecil (256) untuk media yang belum punya bitmap apa pun di cache. Dipanggil di coroutine. */
    suspend fun warm(context: Context, list: List<Media>) {
        for (m in list) {
            if (m.uri.isWeb || best(m.key) != null) continue
            withContext(Dispatchers.IO) {
                loadGate.withPermit {
                    ensureActive()
                    load(context, m, 256, 256)
                }
            }
        }
    }

    /** Menunggu sampai viewer tertutup dan jendela tenang setelahnya habis. Hanya delay, tidak memblokir thread. */
    suspend fun awaitSharpWindow() {
        while (true) {
            val wait = if (viewerOpen) 80L else holdUntil - android.os.SystemClock.uptimeMillis()
            if (wait <= 0L) return
            delay(wait.coerceIn(16L, 120L))
        }
    }

    /** Sisakan hanya yang baru dipakai (seperempat kapasitas). */
    fun trimIdle() { cache.trimToSize(cacheMax / 4) }

    /** Gambar buram sementara untuk viewer, dipotong dari lembar mini grid rapat. */
    fun putPreview(key: String, bmp: Bitmap) { put(key, bmp.width, bmp) }

    private fun put(key: String, bucket: Int, bmp: Bitmap, sharp: Boolean = false) {
        val p = prefix(key, sharp)
        cache.put("$p@$bucket", bmp)
        synchronized(sizes) { sizes.getOrPut(p) { HashSet() }.add(bucket) }
    }

    private fun systemThumb(context: Context, m: Media, w: Int, h: Int): Bitmap? = try {
        var bmp = if (Remote.active) Remote.bitmap(context, m, max(w, h))!!
        else context.contentResolver.loadThumbnail(m.uri, Size(w, h), null)
        val over = max(bmp.width.toFloat() / w, bmp.height.toFloat() / h)
        if (over > 1.25f) {
            bmp = Bitmap.createScaledBitmap(
                bmp, (bmp.width / over).toInt().coerceAtLeast(1), (bmp.height / over).toInt().coerceAtLeast(1), true
            )
        }
        bmp
    } catch (e: Exception) {
        null
    }

    fun load(context: Context, m: Media, w: Int, h: Int): Bitmap? {
        val bmp = systemThumb(context, m, w, h) ?: return null
        put(m.key, max(w, h), bmp)
        return bmp
    }

    /**
     * Skala "cover" ke kotak [w] x [h] (sisi terpendek bitmap tidak lebih kecil dari kotak, supaya crop tetap tajam),
     * tidak pernah memperbesar, dan dibatasi supaya satu bitmap tidak memakan lebih dari sepertiga cache.
     */
    private fun targetScale(iw: Int, ih: Int, w: Int, h: Int): Float {
        var s = max(w.toFloat() / iw, h.toFloat() / ih)
        val capPx = (cacheMax / 3f) / 4f
        val cap = kotlin.math.sqrt(capPx / (iw.toFloat() * ih))
        if (s > cap) s = cap
        return if (s > 1f) 1f else s
    }

    private fun decodeImage(context: Context, m: Media, w: Int, h: Int): Bitmap {
        val src = ImageDecoder.createSource(context.contentResolver, m.uri)
        return ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val iw = info.size.width
            val ih = info.size.height
            val s = targetScale(iw, ih, w, h)
            if (s < 1f) {
                decoder.setTargetSize((iw * s).roundToInt().coerceAtLeast(1), (ih * s).roundToInt().coerceAtLeast(1))
            }
        }
    }

    private fun decodeVideo(context: Context, m: Media, w: Int, h: Int): Bitmap? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, m.uri)
            val vw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            val vh = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val turned = rot == 90 || rot == 270
            val iw = if (turned) vh else vw
            val ih = if (turned) vw else vh
            val s = targetScale(iw, ih, w, h)
            val tw = (iw * s).roundToInt().coerceAtLeast(2)
            val th = (ih * s).roundToInt().coerceAtLeast(2)
            val t = (m.durationMs / 3).coerceAtLeast(0L) * 1000L
            val frame = r.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th) ?: return null
            // jaga-jaga: kalau sumbu tertukar (video terotasi) buang, pakai thumbnail sistem
            val want = iw.toFloat() / ih
            val got = frame.width.toFloat() / frame.height
            return if (got / want in 0.85f..1.18f) frame else null
        } finally {
            r.release()
        }
    }

    /**
     * Muat gambar / frame video sebesar kotak [w] x [h] dari file aslinya. Gagal (format aneh, kehabisan memori,
     * dll.) = jatuh ke thumbnail sistem, jadi tampilan tidak pernah kosong.
     */
    fun loadSharp(context: Context, m: Media, w: Int, h: Int): Bitmap? {
        val bmp: Bitmap? = try {
            // Video memakai thumbnail sistem (frame yang sama dengan tahap 1), bukan frame di 1/3 durasi:
            // frame berbeda membuat gambar video "berubah" sekitar satu detik setelah tampil.
            // Mode Viewer: jangan unduh file asli untuk grid, cukup thumbnail dari laptop
            if (m.isVideo || Remote.active) null else decodeImage(context, m, w, h)
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
        val out = bmp ?: systemThumb(context, m, w, h) ?: return null
        put(m.key, max(w, h), out, sharp = true)
        return out
    }
}

internal val loadGate = Semaphore(4)

// dekode dari file asli lebih berat daripada loadThumbnail: dibatasi 2 sekaligus (memori dan CPU)
internal val sharpGate = Semaphore(2)

/**
 * [px] = lebar kotak di layar (piksel). [heightPx] diisi jika kotak tidak persegi (mode 1 kolom).
 * [loadDelayMs] = jeda sebelum memuat; tile yang sudah lewat layar saat scroll cepat batal sebelum dimuat.
 * [sharp] = tajam sesuai ukuran kotak di layar (grid biasa 1-6 kolom): thumbnail sistem kecil muncul dulu
 * sebagai placeholder, lalu diganti versi yang dibaca dari file aslinya.
 */
@Composable
fun Thumb(
    m: Media, px: Int, modifier: Modifier = Modifier, heightPx: Int = px, loadDelayMs: Long = 50,
    sharp: Boolean = false
) {
    val context = LocalContext.current
    val w = if (sharp) ThumbCache.sharpBucketFor(px) else ThumbCache.bucketFor(px)
    val h = if (sharp) ThumbCache.sharpBucketFor(heightPx) else ThumbCache.bucketFor(heightPx)
    val bucket = max(w, h)
    // ukuran placeholder cepat (thumbnail sistem) untuk mode tajam
    val quick = ThumbCache.bucketFor(px.coerceAtMost(384))
    val first = if (sharp) ThumbCache.placeholder(m.key, bucket, quick)
    else ThumbCache.exact(m.key, bucket) ?: ThumbCache.near(m.key, bucket)
    val bmp by produceState<ImageBitmap?>(first?.asImageBitmap(), m.key, bucket, sharp) {
        val hit = ThumbCache.exact(m.key, bucket, sharp)
        if (hit != null) {
            value = hit.asImageBitmap()
        } else {
            // jeda singkat: saat cubit zoom ukuran berganti cepat, permintaan lama dibatalkan sebelum dimuat
            if (!(sharp && ThumbCache.recentlyClosed())) delay(loadDelayMs)
            if (sharp) {
                if (value == null) {
                    val q = withContext(Dispatchers.IO) {
                        loadGate.withPermit {
                            ensureActive()
                            ThumbCache.load(context, m, quick, quick)
                        }
                    }
                    if (q != null && value == null) value = q.asImageBitmap()
                }
                // Tahap 2: upgrade ke tajam hanya setelah viewer tertutup dan transisi selesai (tile tetap tampil
                // dari bitmap yang dipinjam dari cache); lalu bertahap lewat sharpGate (2 sekaligus)
                ThumbCache.awaitSharpWindow()
                val loaded = withContext(Dispatchers.IO) {
                    sharpGate.withPermit {
                        ensureActive()
                        ThumbCache.loadSharp(context, m, w, h)
                    }
                }
                if (loaded != null) value = loaded.asImageBitmap()
            } else {
                val loaded = withContext(Dispatchers.IO) {
                    loadGate.withPermit {
                        ensureActive()
                        ThumbCache.load(context, m, w, h)
                    }
                }
                if (loaded != null) value = loaded.asImageBitmap()
            }
        }
    }
    Box(modifier.background(Color(0xFF202020))) {
        bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/**
 * Versi ringan untuk grid rapat (banyak kolom): hanya satu node per tile dan bitmap digambar langsung
 * (center-crop). Bitmap dibaca di fase gambar, jadi thumbnail yang selesai dimuat tidak merekomposisi tile.
 */
@Composable
fun ThumbLite(m: Media, px: Int, modifier: Modifier, selected: Boolean = false, loadDelayMs: Long = 140L) {
    val context = LocalContext.current
    val bucket = ThumbCache.bucketFor(px)
    val bmpState = produceState<ImageBitmap?>(
        (ThumbCache.exact(m.key, bucket) ?: ThumbCache.near(m.key, bucket))?.asImageBitmap(), m.key, bucket
    ) {
        val hit = ThumbCache.exact(m.key, bucket)
        if (hit != null) {
            value = hit.asImageBitmap()
        } else {
            delay(loadDelayMs)
            val loaded = withContext(Dispatchers.IO) {
                loadGate.withPermit {
                    ensureActive()
                    ThumbCache.load(context, m, bucket, bucket)
                }
            }
            if (loaded != null) value = loaded.asImageBitmap()
        }
    }
    Spacer(
        modifier.drawBehind {
            // tanpa latar per tile: celah dan tile kosong transparan, latar hitam hanya satu di belakang grid
            val img = bmpState.value
            if (img != null) {
                val dw = size.width
                val dh = size.height
                val scale = max(dw / img.width, dh / img.height)
                val sw = (dw / scale).roundToInt().coerceIn(1, img.width)
                val sh = (dh / scale).roundToInt().coerceIn(1, img.height)
                drawImage(
                    img,
                    srcOffset = IntOffset((img.width - sw) / 2, (img.height - sh) / 2),
                    srcSize = IntSize(sw, sh),
                    dstSize = IntSize(dw.roundToInt(), dh.roundToInt())
                )
            }
            // terpilih: lapisan biru transparan (thumbnail tetap kelihatan)
            if (selected) drawRect(Color(0xFF2196F3).copy(alpha = 0.4f))
        }
    )
}
