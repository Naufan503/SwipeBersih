package com.swipebersih.app

import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.toSize
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Scale
import kotlin.math.roundToInt

/** Animasi tutup viewer: foto utuh mengecil ke tile-nya di grid. */
internal object CloseAnim {
    class Req(val key: String, val uri: Uri, val ratio: Float)

    var req by mutableStateOf<Req?>(null)
    /** true = penutupan terakhir pakai animasi: penandanya kedip border, bukan huruf X. */
    var fromAnim = false
    /** Grid rapat: seberapa jauh tile sudah digambar, melingkar dari foto tujuan (1 = semua). */
    var reveal by mutableFloatStateOf(1f)
    /** Grid rapat sedang tampil: foto melesat dulu (0,25 dtk), baru grid meledak dari tile-nya (0,25 dtk). */
    var coarse = false
    /** Posisi tile (koordinat root) yang dilaporkan grid. */
    var target by mutableStateOf<Pair<String, Rect>?>(null)

    /** Grid perlu melacak posisi media ini? */
    fun tracks(key: String): Boolean = key == ViewerEvents.viewing || key == req?.key
}

/** Dipasang di tile grid biasa. [key] = media yang mungkin dituju animasi (null = bukan). */
internal fun Modifier.closeTarget(key: String?): Modifier =
    if (key == null) this
    else this.onGloballyPositioned { CloseAnim.target = key to Rect(it.positionInRoot(), it.size.toSize()) }

@Composable
internal fun CloseAnimOverlay() {
    val r = CloseAnim.req ?: return
    key(r) {
        val context = LocalContext.current
        val progress = remember { Animatable(0f) }
        val burst = remember { CloseAnim.coarse }
        var origin by remember { mutableStateOf(Offset.Zero) }
        LaunchedEffect(Unit) {
            withFrameNanos { }
            // grid rapat: lambat di awal, cepat di akhir
            progress.animateTo(
                1f,
                if (burst) tween(250, easing = CubicBezierEasing(0.55f, 0f, 0.85f, 0.35f))
                else tween(300, easing = FastOutSlowInEasing)
            )
            if (CloseAnim.req === r) CloseAnim.req = null
        }
        // keluar dari layar ini di tengah animasi: jangan sampai tertinggal
        DisposableEffect(Unit) { onDispose { if (CloseAnim.req === r) CloseAnim.req = null } }
        fun target(): Rect? = CloseAnim.target?.takeIf { it.first == r.key }?.second?.translate(-origin)
        BoxWithConstraints(
            Modifier.fillMaxSize().clipToBounds().onGloballyPositioned { origin = it.positionInRoot() }
        ) {
            // grid rapat tidak butuh latar: area gridnya sendiri masih kosong sampai foto tiba
            if (!burst) Canvas(Modifier.fillMaxSize()) { drawRect(Color.Black.copy(alpha = 1f - progress.value)) }
            // ukuran sudah diketahui di frame pertama, jadi tidak ada celah grid terlihat sekilas
            if (constraints.maxWidth > 0) {
                val w = constraints.maxWidth.toFloat()
                val h = constraints.maxHeight.toFloat()
                val ratio = if (r.ratio > 0f) r.ratio else w / h
                val from = if (ratio > w / h) Rect(0f, (h - w / ratio) / 2f, w, (h + w / ratio) / 2f)
                else Rect((w - h * ratio) / 2f, 0f, (w + h * ratio) / 2f, h)
                // ukuran kotak berubah dari rasio asli ke persegi, isinya Crop: foto utuh menyusut jadi tile
                val box = Modifier.layout { measurable, c ->
                    val t = target() ?: from
                    val p = progress.value
                    fun mix(a: Float, b: Float) = a + (b - a) * p
                    val bw = mix(from.width, t.width).roundToInt().coerceAtLeast(1)
                    val bh = mix(from.height, t.height).roundToInt().coerceAtLeast(1)
                    val placeable = measurable.measure(Constraints.fixed(bw, bh))
                    layout(c.maxWidth, c.maxHeight) {
                        placeable.place(mix(from.left, t.left).roundToInt(), mix(from.top, t.top).roundToInt())
                    }
                }
                Box(box.clipToBounds()) {
                    val preview = remember { ThumbCache.best(r.key)?.asImageBitmap() }
                    var sharp by remember { mutableStateOf(false) }
                    if (preview != null && !sharp) Image(preview, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    val request = remember {
                        ImageRequest.Builder(context).data(r.uri)
                            .size(w.roundToInt(), h.roundToInt()).scale(Scale.FIT).build()
                    }
                    AsyncImage(
                        request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                        onSuccess = { sharp = true }
                    )
                }
            }
        }
    }
}
