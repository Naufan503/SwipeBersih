package com.swipebersih.app

import android.content.Context
import android.graphics.Bitmap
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
 * Ukuran yang diminta = ukuran kotak di layar (piksel perangkat, dibulatkan ke kelipatan 8),
 * jadi zoom-out ke puluhan kolom hanya memuat bitmap kecil. Bitmap yang terlalu besar
 * dikecilkan sebelum masuk cache.
 */
object ThumbCache {
    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 10).toInt().coerceIn(16 * 1024 * 1024, 96 * 1024 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val sizes = HashMap<String, MutableSet<Int>>()

    // Ukuran dibulatkan ke beberapa tingkat tetap, bukan kelipatan 8. Saat cubit dari 20 ke 40 kolom
    // ukuran kotak terus berubah, tapi tingkatnya sama, jadi bitmap di cache dipakai ulang dan tidak
    // ada yang dimuat ulang.
    private val steps = intArrayOf(64, 96, 128, 192, 256, 384, 512, 768, 1024)

    fun bucketFor(px: Int): Int {
        for (s in steps) if (px <= s) return s
        return ((px + 7) / 8) * 8
    }

    fun exact(key: String, bucket: Int): Bitmap? = cache.get("$key@$bucket")

    /** Placeholder sementara: bitmap lain yang ukurannya masih wajar (0.5x sampai 2x). */
    fun near(key: String, bucket: Int): Bitmap? {
        val list = synchronized(sizes) { sizes[key]?.toList() } ?: return null
        val b = list.filter { it in (bucket / 2)..(bucket * 2) }.minByOrNull { kotlin.math.abs(it - bucket) } ?: return null
        return cache.get("$key@$b")
    }

    private fun put(key: String, bucket: Int, bmp: Bitmap) {
        cache.put("$key@$bucket", bmp)
        synchronized(sizes) { sizes.getOrPut(key) { HashSet() }.add(bucket) }
    }

    fun load(context: Context, m: Media, w: Int, h: Int): Bitmap? = try {
        var bmp = context.contentResolver.loadThumbnail(m.uri, Size(w, h), null)
        val over = max(bmp.width.toFloat() / w, bmp.height.toFloat() / h)
        if (over > 1.25f) {
            bmp = Bitmap.createScaledBitmap(
                bmp, (bmp.width / over).toInt().coerceAtLeast(1), (bmp.height / over).toInt().coerceAtLeast(1), true
            )
        }
        put(m.key, max(w, h), bmp)
        bmp
    } catch (e: Exception) {
        null
    }
}

internal val loadGate = Semaphore(4)

/**
 * [px] = lebar kotak di layar (piksel). [heightPx] diisi jika kotak tidak persegi (mode 1 kolom).
 * [loadDelayMs] = jeda sebelum memuat; tile yang sudah lewat layar saat scroll cepat batal sebelum dimuat.
 */
@Composable
fun Thumb(m: Media, px: Int, modifier: Modifier = Modifier, heightPx: Int = px, loadDelayMs: Long = 50) {
    val context = LocalContext.current
    val w = ThumbCache.bucketFor(px)
    val h = ThumbCache.bucketFor(heightPx)
    val bucket = max(w, h)
    val bmp by produceState<ImageBitmap?>(
        (ThumbCache.exact(m.key, bucket) ?: ThumbCache.near(m.key, bucket))?.asImageBitmap(), m.key, bucket
    ) {
        val hit = ThumbCache.exact(m.key, bucket)
        if (hit != null) {
            value = hit.asImageBitmap()
        } else {
            // jeda singkat: saat cubit zoom ukuran berganti cepat, permintaan lama dibatalkan sebelum dimuat
            delay(loadDelayMs)
            val loaded = withContext(Dispatchers.IO) {
                loadGate.withPermit {
                    ensureActive()
                    ThumbCache.load(context, m, w, h)
                }
            }
            if (loaded != null) value = loaded.asImageBitmap()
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
            // terpilih: cukup lapisan terang tipis (bukan border)
            if (selected) drawRect(Color.White.copy(alpha = 0.4f))
        }
    )
}
