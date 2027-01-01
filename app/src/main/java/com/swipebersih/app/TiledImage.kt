package com.swipebersih.app

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import kotlinx.coroutines.runInterruptible
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.exifinterface.media.ExifInterface
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Keadaan zoom dari penampil (graphicsLayer di induk): skala, geser, dan rotasi (derajat).
 * Dibaca lewat lambda supaya perubahan zoom tidak merekomposisi gambar, hanya memicu pemuatan tile.
 */
class ZoomInfo(
    val scale: () -> Float,
    val offset: () -> Offset,
    val rotation: () -> Float = { 0f }
)

/** Sisi terpanjang lapisan gambaran-umum (seluruh foto, resolusi menengah) yang jadi alas di bawah wilayah tajam. */
private const val OVERVIEW_PX = 2560

/** Di bawah skala ini cukup lapisan dasar (sebesar layar); wilayah tajam dipakai saat di-zoom. */
private const val ZOOM_MIN = 1.02f

/** Batas piksel satu bitmap wilayah (8 MP = 32 MB), supaya foto sangat besar tetap ringan. */
private const val MAX_REGION_PX = 8_000_000L

/** Tambahan di sekeliling area terlihat (rasio), supaya geser pelan tidak langsung mendekode ulang. */
private const val REGION_MARGIN = 0.25f

/** Foto web: ukurannya tidak diketahui sebelum diunduh, jadi tetap dimuat besar (4608^2 x 4 byte = 85 MB, aman). */
private const val WebPhotoPx = 4608

/** Area foto yang sedang terlihat (piksel foto tegak) dan tingkat pengecilan yang pas untuk layar. */
private data class ViewPlan(val sample: Int, val l: Float, val t: Float, val r: Float, val b: Float)

/** Satu bitmap hasil dekode wilayah [l,r)x[t,b) (piksel foto tegak) pada pengecilan [sample]. */
private class Region(val img: ImageBitmap, val l: Int, val t: Int, val r: Int, val b: Int, val sample: Int)

/** Pembaca per-wilayah satu foto lokal. [rot] = rotasi EXIF (0/90/180/270) yang harus diterapkan agar tegak. */
private class TileSource(
    private val decoder: BitmapRegionDecoder,
    private val pfd: ParcelFileDescriptor,
    private val rot: Int
) {
    /** Ukuran foto setelah rotasi EXIF (yang terlihat di layar). */
    val ow = if (rot == 90 || rot == 270) decoder.height else decoder.width
    val oh = if (rot == 90 || rot == 270) decoder.width else decoder.height
    private var closed = false

    /** Dekode wilayah [l,t,r,b] (koordinat foto tegak) dengan pengecilan [sample]. */
    fun decode(l: Int, t: Int, r: Int, b: Int, sample: Int): Bitmap? = synchronized(this) {
        if (closed) return null
        val raw = when (rot) {
            90 -> Rect(t, ow - r, b, ow - l)
            180 -> Rect(ow - r, oh - b, ow - l, oh - t)
            270 -> Rect(oh - b, l, oh - t, r)
            else -> Rect(l, t, r, b)
        }
        val o = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            // samakan ruang warna dengan lapisan dasar (Coil) agar tile dan alas tidak beda nada
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val bmp = decoder.decodeRegion(raw, o) ?: return null
        if (rot == 0) bmp
        else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
    }

    /** Seluruh foto dalam resolusi menengah (sisi terpanjang <= [maxSide]); null jika foto sudah kecil. */
    fun decodeOverview(maxSide: Int): Bitmap? {
        var sample = 1
        while (max(ow, oh) / sample > maxSide) sample *= 2
        if (sample == 1) return null
        return decode(0, 0, ow, oh, sample)
    }

    fun close() = synchronized(this) {
        if (closed) return@synchronized
        closed = true
        runCatching { decoder.recycle() }
        runCatching { pfd.close() }
    }

    companion object {
        @Suppress("DEPRECATION")
        fun open(context: Context, uri: Uri): TileSource? {
            // foto cermin (EXIF 2/4/5/7) jarang; tidak ditangani, tetap tampil lewat lapisan dasar
            val exif = runCatching {
                context.contentResolver.openInputStream(uri)?.use {
                    ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                }
            }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
            val rot = when (exif) {
                ExifInterface.ORIENTATION_NORMAL, ExifInterface.ORIENTATION_UNDEFINED -> 0
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> return null
            }
            val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull() ?: return null
            return try {
                val d = BitmapRegionDecoder.newInstance(pfd.fileDescriptor, false)
                if (d == null || d.width <= 0 || d.height <= 0) {
                    runCatching { pfd.close() }
                    null
                } else TileSource(d, pfd, rot)
            } catch (e: Throwable) {
                // format tidak didukung (GIF dll.) atau sumber tidak bisa di-seek
                runCatching { pfd.close() }
                null
            }
        }
    }
}

/**
 * Foto layar penuh yang hemat memori.
 * - Lapisan dasar: didekode hanya sebesar area tampil (layar), jadi foto 4K/8K/puluhan ribu piksel tidak membebani memori.
 * - Saat di-zoom ([zoom] != null): hanya tile bagian yang terlihat yang didekode dari file asli (BitmapRegionDecoder)
 *   pada resolusi yang dibutuhkan layar. Bagian di luar layar tidak didekode dan tile yang sudah lewat dibuang.
 * Harus berada di dalam Box yang diberi graphicsLayer(scale, rotasi, translasi) sesuai [zoom].
 */
@Composable
fun FullResImage(
    uri: Uri, modifier: Modifier = Modifier, zoom: ZoomInfo? = null, onReady: (() -> Unit)? = null,
    /** Kunci media (Media.key): kalau ada bitmap-nya di ThumbCache, itu jadi frame pertama (tahap 1, instan). */
    previewKey: String? = null
) {
    val context = LocalContext.current
    if (uri.isWeb) {
        var side by remember(uri) { mutableIntStateOf(WebPhotoPx) }
        val request = remember(uri, side) {
            ImageRequest.Builder(context).data(uri).size(side, side).scale(Scale.FIT).build()
        }
        AsyncImage(
            request, null, modifier, contentScale = ContentScale.Fit,
            onSuccess = { onReady?.invoke() },
            onError = { if (side > 1024) side /= 2 }
        )
        return
    }
    // Tahap 1: pinjam bitmap dari cache memori (tanpa dekode) dan gambar di frame pertama
    val preview = remember(uri, previewKey) { previewKey?.let { ThumbCache.best(it) }?.asImageBitmap() }
    // Tahap 2 baru dimulai setelah transisi buka selesai (LocalViewerSettled). Tanpa preview tidak ada yang bisa
    // ditampilkan, jadi langsung dimuat.
    val settled = LocalViewerSettled.current
    var go by remember(uri) { mutableStateOf(preview == null || settled) }
    if (!go && settled) go = true
    var sharpReady by remember(uri) { mutableStateOf(false) }
    var failed by remember(uri) { mutableStateOf(false) }
    // bar tipis muncul hanya kalau versi tajam belum siap setelah 150 ms
    var slow by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) { delay(150); slow = true }
    // tanpa crossfade: foto yang sudah disiapkan harus langsung tajam, supaya perbedaan antar foto terlihat
    val sharpAlpha = if (sharpReady || preview == null) 1f else 0f
    BoxWithConstraints(modifier) {
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        // preview dibuang setelah gambar tajam penuh terlihat (crossfade selesai)
        if (preview != null && !(sharpReady && sharpAlpha >= 1f)) {
            Image(preview, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
        // Mode Viewer: tampilkan preview seukuran layar; file asli baru diambil saat di-zoom
        val remote = Remote.active && uri.authority == "${context.packageName}.remote"
        var source by remember(uri) { mutableStateOf<Any?>(if (remote) null else uri) }
        if (remote) LaunchedEffect(uri) {
            source = runInterruptible(Dispatchers.IO) { Remote.preview(context, uri) } ?: uri
        }
        val zoomed by remember(uri, zoom) { derivedStateOf { zoom != null && zoom.scale() > ZOOM_MIN } }
        // sekali di-zoom, pembaca file asli dipertahankan supaya tidak mengunduh ulang
        var everZoomed by remember(uri) { mutableStateOf(false) }
        if (zoomed) everZoomed = true
        val data = source
        if (go && data != null) {
            val request = remember(data, w, h) {
                // seluruh pipeline Coil (cek cache, fetch, decode) di Dispatchers.IO, bukan di main thread
                ImageRequest.Builder(context).data(data).size(max(w, 1), max(h, 1)).scale(Scale.FIT)
                    .dispatcher(Dispatchers.IO).build()
            }
            AsyncImage(
                request, null, Modifier.fillMaxSize().graphicsLayer { alpha = sharpAlpha },
                contentScale = ContentScale.Fit,
                onSuccess = { sharpReady = true; onReady?.invoke() },
                onError = { failed = true }
            )
            if (zoom != null && w > 0 && h > 0 && (!remote || everZoomed)) TileLayer(uri, w, h, zoom)
        }
        if (slow && !sharpReady && !failed) {
            androidx.compose.material3.LinearProgressIndicator(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 120.dp).width(140.dp)
            )
        }
    }
}

/**
 * true setelah transisi buka viewer selesai. Selama false, [FullResImage] hanya menampilkan preview dari cache
 * dan belum menjalankan dekode tajam / TileLayer. Default true (pemakai lain tidak terpengaruh).
 */
val LocalViewerSettled = compositionLocalOf { true }

@Composable
private fun TileLayer(uri: Uri, w: Int, h: Int, zoom: ZoomInfo) {
    val context = LocalContext.current
    var region by remember(uri) { mutableStateOf<Region?>(null) }
    var src by remember(uri) { mutableStateOf<TileSource?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    var overview by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    val want by remember(uri) { derivedStateOf { zoom.scale() > ZOOM_MIN } }

    // Buka pembaca (hanya baca header, murah) sebentar setelah foto tampil, supaya zoom pertama tidak menunggu
    LaunchedEffect(uri, want) {
        if (src != null || failed) return@LaunchedEffect
        if (!want) return@LaunchedEffect // belum di-zoom: tidak ada decoder full-res
        var opened: TileSource? = null
        try {
            withContext(Dispatchers.IO) { opened = TileSource.open(context, uri) }
        } finally {
            val got = opened
            if (got != null) {
                if (isActive) src = got else got.close()
            }
        }
        if (src == null) failed = true
    }
    DisposableEffect(uri) {
        onDispose {
            val s = src
            src = null
            region = null
            overview = null
            if (s != null) Thread { s.close() }.start()
        }
    }

    // Gambaran-umum: seluruh foto sekali dekode (resolusi menengah) sebagai alas selagi wilayah tajam didekode
    LaunchedEffect(src, want) {
        val s = src ?: return@LaunchedEffect
        if (!want || overview != null) return@LaunchedEffect
        val bmp = withContext(Dispatchers.IO) { runCatching { s.decodeOverview(OVERVIEW_PX) }.getOrNull() }
        if (bmp != null) overview = bmp.asImageBitmap()
    }

    // Satu bitmap saja untuk area yang terlihat (+ sedikit tepi), seukuran kebutuhan layar. Tanpa tile, jadi
    // tidak ada sambungan. Saat digeser/dicubit bitmap lama tetap tampil (ikut transformasi induk); setelah
    // gerakan berhenti sebentar, wilayah baru didekode hanya kalau bitmap lama tidak cukup menutupi / kurang tajam.
    LaunchedEffect(src, w, h) {
        val s = src ?: return@LaunchedEffect
        snapshotFlow { makeView(s, w, h, zoom) }
            .distinctUntilChanged()
            .collectLatest { v ->
                if (v == null) {
                    region = null
                    return@collectLatest
                }
                delay(140) // tunggu gerakan berhenti
                val c = region
                if (c != null && c.sample <= v.sample && c.l <= v.l && c.t <= v.t && c.r >= v.r && c.b >= v.b) {
                    return@collectLatest
                }
                val mx = (v.r - v.l) * REGION_MARGIN
                val my = (v.b - v.t) * REGION_MARGIN
                val l = max(v.l - mx, 0f).toInt()
                val t = max(v.t - my, 0f).toInt()
                val r = min(ceil(v.r + mx).toInt(), s.ow)
                val b = min(ceil(v.b + my).toInt(), s.oh)
                if (r <= l || b <= t) return@collectLatest
                var sample = v.sample
                while (sample < 64 && ((r - l).toLong() / sample) * ((b - t).toLong() / sample) > MAX_REGION_PX) sample *= 2
                val bmp = withContext(Dispatchers.IO + NonCancellable) {
                    runCatching { s.decode(l, t, r, b, sample) }.getOrNull()
                }
                currentCoroutineContext().ensureActive()
                if (bmp != null) region = Region(bmp.asImageBitmap(), l, t, r, b, sample)
            }
    }

    Canvas(Modifier.fillMaxSize()) {
        val s = src ?: return@Canvas
        val ov = overview
        val rg = region
        if (rg == null && ov == null) return@Canvas
        val ow = s.ow.toFloat()
        val oh = s.oh.toFloat()
        val k = min(size.width / ow, size.height / oh)
        val fx = (size.width - ow * k) / 2f
        val fy = (size.height - oh * k) / 2f
        if (ov != null) {
            drawImage(
                ov, IntOffset.Zero, IntSize(ov.width, ov.height),
                IntOffset(floor(fx).toInt(), floor(fy).toInt()),
                IntSize(max(ceil(ow * k).toInt(), 1), max(ceil(oh * k).toInt(), 1)),
                filterQuality = FilterQuality.Low
            )
        }
        if (rg != null) {
            val left = floor(fx + rg.l * k).toInt()
            val top = floor(fy + rg.t * k).toInt()
            val right = ceil(fx + rg.r * k).toInt()
            val bottom = ceil(fy + rg.b * k).toInt()
            drawImage(
                rg.img, IntOffset.Zero, IntSize(rg.img.width, rg.img.height),
                IntOffset(left, top), IntSize(max(right - left, 1), max(bottom - top, 1)),
                filterQuality = FilterQuality.Low
            )
        }
    }
}

/**
 * Hitung area foto yang terlihat. Titik layar p = pusat + geser + R(rot) * skala * (q - pusat),
 * jadi q (koordinat kotak) = pusat + R(-rot) * (p - pusat - geser) / skala; sudut layar dipetakan balik ke foto.
 */
private fun makeView(s: TileSource, w: Int, h: Int, z: ZoomInfo): ViewPlan? {
    val sc = z.scale()
    if (sc <= ZOOM_MIN) return null
    val off = z.offset()
    val a = Math.toRadians(z.rotation().toDouble())
    val ow = s.ow.toFloat()
    val oh = s.oh.toFloat()
    val wf = w.toFloat()
    val hf = h.toFloat()
    val k0 = min(wf / ow, hf / oh) // piksel kotak per piksel foto
    val fw = ow * k0
    val fh = oh * k0
    // sama dengan penyesuaian di graphicsLayer penampil: foto yang diputar diperkecil agar tetap utuh
    val c = abs(cos(a)).toFloat()
    val sn = abs(sin(a)).toFloat()
    val bw = fw * c + fh * sn
    val bh = fw * sn + fh * c
    val fit = if (bw > 0f && bh > 0f) min(wf / bw, hf / bh) else 1f
    val total = sc * fit
    if (total <= 0f) return null

    val cosT = cos(-a).toFloat()
    val sinT = sin(-a).toFloat()
    var minX = Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE
    var maxY = -Float.MAX_VALUE
    for ((px, py) in listOf(0f to 0f, wf to 0f, 0f to hf, wf to hf)) {
        val dx = px - wf / 2f - off.x
        val dy = py - hf / 2f - off.y
        val qx = wf / 2f + (dx * cosT - dy * sinT) / total
        val qy = hf / 2f + (dx * sinT + dy * cosT) / total
        minX = min(minX, qx); maxX = max(maxX, qx)
        minY = min(minY, qy); maxY = max(maxY, qy)
    }
    val l = max((minX - (wf - fw) / 2f) / k0, 0f)
    val r = min((maxX - (wf - fw) / 2f) / k0, ow)
    val t = max((minY - (hf - fh) / 2f) / k0, 0f)
    val b = min((maxY - (hf - fh) / 2f) / k0, oh)
    if (r <= l || b <= t) return null

    // satu piksel bitmap kira-kira satu piksel layar (boleh sampai ~20% lebih kasar): hanya yang dibutuhkan layar
    val screenPerImagePx = total * k0
    var sample = 1
    while (sample < 64 && sample * 2 <= 1.2f / screenPerImagePx) sample *= 2
    return ViewPlan(sample, l, t, r, b)
}
