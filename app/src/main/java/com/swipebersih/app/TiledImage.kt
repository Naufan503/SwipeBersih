package com.swipebersih.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Canvas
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

/**
 * Sisi tile (piksel bitmap hasil dekode). Kecil sengaja: tile 512 pada foto 8000x4000 yang di-zoom 2x mencakup
 * 2048 piksel foto, sehingga foto hanya terbagi ~4 bagian besar yang muncul satu per satu (garis potong di tengah).
 * Tile 256 membuat potongan 4x lebih kecil, didekode lebih cepat, dan munculnya halus.
 */
private const val TILE = 256

/**
 * Tepi tambahan (piksel hasil dekode) di sekeliling tiap tile yang ikut didekode lalu dipotong saat digambar.
 * Dekoder JPEG yang memotong wilayah (BitmapRegionDecoder) membuat warna/kecerahan baris-kolom pinggir wilayah
 * sedikit berbeda (interpolasi chroma kehilangan tetangga), sehingga batas tile terlihat sebagai kotak.
 * Kelipatan 16 supaya sejajar dengan blok JPEG.
 */
private const val MARGIN = 16

/** true = gambar garis batas tile (warna menurut tingkat pengecilan) untuk mendiagnosis masalah. */
private const val DEBUG_TILES = false

/** Sisi terpanjang lapisan gambaran-umum (seluruh foto, resolusi menengah) yang jadi alas di bawah tile. */
private const val OVERVIEW_PX = 2560

/** Di bawah skala ini cukup lapisan dasar (sebesar layar); tile baru dipakai saat di-zoom. */
private const val ZOOM_MIN = 1.02f

/** Maksimum tile di memori (~0,25 MB per tile, jadi sekitar 50 MB). */
private const val MAX_TILES = 200

/** Foto web: ukurannya tidak diketahui sebelum diunduh, jadi tetap dimuat besar (4608^2 x 4 byte = 85 MB, aman). */
private const val WebPhotoPx = 4608

private data class TileKey(val sample: Int, val tx: Int, val ty: Int)

/** Tile hasil dekode: [img] berisi tepi tambahan; hanya bagian (insL, insT, w, h) yang digambar. */
private class Tile(val img: ImageBitmap, val insL: Int, val insT: Int, val w: Int, val h: Int)

private data class TilePlan(val sample: Int, val x0: Int, val x1: Int, val y0: Int, val y1: Int)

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
fun FullResImage(uri: Uri, modifier: Modifier = Modifier, zoom: ZoomInfo? = null) {
    val context = LocalContext.current
    if (uri.isWeb) {
        var side by remember(uri) { mutableIntStateOf(WebPhotoPx) }
        val request = remember(uri, side) {
            ImageRequest.Builder(context).data(uri).size(side, side).scale(Scale.FIT).build()
        }
        AsyncImage(
            request, null, modifier, contentScale = ContentScale.Fit,
            onError = { if (side > 1024) side /= 2 }
        )
        return
    }
    BoxWithConstraints(modifier) {
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val request = remember(uri, w, h) {
            ImageRequest.Builder(context).data(uri).size(max(w, 1), max(h, 1)).scale(Scale.FIT).build()
        }
        AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        if (zoom != null && w > 0 && h > 0) TileLayer(uri, w, h, zoom)
    }
}

@Composable
private fun TileLayer(uri: Uri, w: Int, h: Int, zoom: ZoomInfo) {
    val context = LocalContext.current
    val tiles = remember(uri) { mutableStateMapOf<TileKey, Tile>() }
    var src by remember(uri) { mutableStateOf<TileSource?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    var overview by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    val want by remember(uri) { derivedStateOf { zoom.scale() > ZOOM_MIN } }

    // Buka pembaca (hanya baca header, murah) sebentar setelah foto tampil, supaya zoom pertama tidak menunggu
    LaunchedEffect(uri, want) {
        if (src != null || failed) return@LaunchedEffect
        if (!want) delay(350)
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
            tiles.clear()
            overview = null
            if (s != null) Thread { s.close() }.start()
        }
    }

    // Gambaran-umum: seluruh foto sekali dekode (resolusi menengah) sebagai alas, jadi bagian yang tilenya
    // belum selesai tidak jatuh ke lapisan dasar yang buram dan tidak ada "lubang" di antara tile tajam.
    LaunchedEffect(src, want) {
        val s = src ?: return@LaunchedEffect
        if (!want || overview != null) return@LaunchedEffect
        val bmp = withContext(Dispatchers.IO) { runCatching { s.decodeOverview(OVERVIEW_PX) }.getOrNull() }
        if (bmp != null) overview = bmp.asImageBitmap()
    }

    // Rencana tile mengikuti zoom/geser; hanya tile yang terlihat yang didekode
    LaunchedEffect(src, w, h) {
        val s = src ?: return@LaunchedEffect
        snapshotFlow { makePlan(s, w, h, zoom) }
            .distinctUntilChanged()
            .collectLatest { plan ->
                if (plan == null) {
                    tiles.clear()
                    return@collectLatest
                }
                delay(50) // saat cubit, rencana lama dibatalkan sebelum mulai mendekode
                val cx = (plan.x0 + plan.x1) / 2f
                val cy = (plan.y0 + plan.y1) / 2f
                val needed = buildList {
                    for (ty in plan.y0..plan.y1) for (tx in plan.x0..plan.x1) add(TileKey(plan.sample, tx, ty))
                }.sortedBy { abs(it.tx - cx) + abs(it.ty - cy) }
                val neededSet = needed.toHashSet()
                for (k in needed) {
                    if (k in tiles) continue
                    currentCoroutineContext().ensureActive()
                    // NonCancellable: dekode yang sudah jalan tidak dibuang saat rencana berubah karena geser/cubit
                    // (dulu hasilnya hilang dan tile besar tak pernah selesai kalau layar terus digeser)
                    val tile = withContext(Dispatchers.IO + NonCancellable) {
                        val t = TILE * k.sample
                        val l = k.tx * t
                        val tp = k.ty * t
                        val r = min(l + t, s.ow)
                        val b = min(tp + t, s.oh)
                        if (r > l && b > tp) runCatching {
                            val m = MARGIN * k.sample
                            val rl = max(l - m, 0)
                            val rt = max(tp - m, 0)
                            val rr = min(r + m, s.ow)
                            val rb = min(b + m, s.oh)
                            val bmp = s.decode(rl, rt, rr, rb, k.sample)
                            if (bmp == null) null else {
                                val il = (l - rl) / k.sample
                                val jt = (tp - rt) / k.sample
                                val iw = min(ceil((r - l).toFloat() / k.sample).toInt(), bmp.width - il)
                                val ih = min(ceil((b - tp).toFloat() / k.sample).toInt(), bmp.height - jt)
                                if (iw > 0 && ih > 0) Tile(bmp.asImageBitmap(), il, jt, iw, ih) else null
                            }
                        }.getOrNull() else null
                    }
                    if (tile != null) {
                        tiles[k] = tile
                        if (tiles.size > MAX_TILES) {
                            tiles.keys.filter { it !in neededSet }.take(tiles.size - MAX_TILES).forEach { tiles.remove(it) }
                        }
                    }
                }
                // semua tile yang dibutuhkan sudah ada: buang sisanya (tingkat lain / di luar layar)
                if (needed.all { it in tiles }) tiles.keys.filter { it !in neededSet }.forEach { tiles.remove(it) }
            }
    }

    Canvas(Modifier.fillMaxSize()) {
        val s = src ?: return@Canvas
        val ov = overview
        if (tiles.isEmpty() && ov == null) return@Canvas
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
        // tingkat kasar digambar dulu, tingkat halus di atasnya
        for ((key, tile) in tiles.entries.sortedByDescending { it.key.sample }) {
            val t = TILE * key.sample
            val l = key.tx * t
            val tp = key.ty * t
            val r = min(l + t, s.ow)
            val b = min(tp + t, s.oh)
            val left = floor(fx + l * k).toInt()
            val top = floor(fy + tp * k).toInt()
            val right = ceil(fx + r * k).toInt()
            val bottom = ceil(fy + b * k).toInt()
            drawImage(
                tile.img, IntOffset(tile.insL, tile.insT), IntSize(tile.w, tile.h),
                IntOffset(left, top), IntSize(max(right - left, 1), max(bottom - top, 1)),
                filterQuality = FilterQuality.Low
            )
            if (DEBUG_TILES) {
                val c = when (key.sample) {
                    1 -> androidx.compose.ui.graphics.Color.Red
                    2 -> androidx.compose.ui.graphics.Color.Green
                    4 -> androidx.compose.ui.graphics.Color.Yellow
                    else -> androidx.compose.ui.graphics.Color.Magenta
                }
                drawRect(
                    c, Offset(left.toFloat(), top.toFloat()),
                    androidx.compose.ui.geometry.Size((right - left).toFloat(), (bottom - top).toFloat()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f)
                )
            }
        }
    }
}

/**
 * Hitung tile yang terlihat. Titik layar p = pusat + geser + R(rot) * skala * (q - pusat),
 * jadi q (koordinat kotak) = pusat + R(-rot) * (p - pusat - geser) / skala; sudut layar dipetakan balik ke foto.
 */
private fun makePlan(s: TileSource, w: Int, h: Int, z: ZoomInfo): TilePlan? {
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
    // ke piksel foto, dengan sedikit tepi cadangan supaya geser pelan tidak langsung menampilkan kosong
    val ix0 = (minX - (wf - fw) / 2f) / k0
    val ix1 = (maxX - (wf - fw) / 2f) / k0
    val iy0 = (minY - (hf - fh) / 2f) / k0
    val iy1 = (maxY - (hf - fh) / 2f) / k0
    val mx = (ix1 - ix0) * 0.15f
    val my = (iy1 - iy0) * 0.15f
    val l = max(ix0 - mx, 0f)
    val r = min(ix1 + mx, ow)
    val t = max(iy0 - my, 0f)
    val b = min(iy1 + my, oh)
    if (r <= l || b <= t) return null

    // satu piksel bitmap kira-kira satu piksel layar: pengecilan = pangkat 2 terbesar yang tidak lebih halus dari kebutuhan
    val screenPerImagePx = total * k0
    var sample = 1
    while (sample < 64 && sample * 2 <= 1.5f / screenPerImagePx) sample *= 2

    val tpx = (TILE * sample).toFloat()
    val maxTx = ceil(ow / tpx).toInt() - 1
    val maxTy = ceil(oh / tpx).toInt() - 1
    return TilePlan(
        sample,
        floor(l / tpx).toInt().coerceIn(0, maxTx), floor((r - 0.001f) / tpx).toInt().coerceIn(0, maxTx),
        floor(t / tpx).toInt().coerceIn(0, maxTy), floor((b - 0.001f) / tpx).toInt().coerceIn(0, maxTy)
    )
}
