package com.swipebersih.app

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import kotlinx.coroutines.flow.first
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import android.graphics.Paint
import android.graphics.Rect as IRect
import android.graphics.RectF
import android.graphics.Typeface
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Menyimpan "sel paling atas" per LazyGridState selama grid rapat (Canvas) tampil, supaya posisi scroll
 * tidak hilang saat berpindah antara grid biasa dan grid rapat, atau berpindah tab.
 */
internal object GridAnchors {
    // Disimpan sebagai kunci sel (bukan indeks): grid biasa dan grid rapat bisa memakai daftar sel yang berbeda
    // (lipatan burst/erase), jadi indeks yang sama menunjuk sel yang berbeda. "" = paling atas.
    private val map = WeakHashMap<LazyGridState, String>()
    fun peek(s: LazyGridState): String? = map[s]
    fun put(s: LazyGridState, key: String) { map[s] = key; lazyMap.remove(s) }
    fun take(s: LazyGridState): String? = map.remove(s)

    // Sel tengah layar yang dicatat grid biasa terus-menerus. Grid rapat dibuat SEBELUM grid biasa dibuang dari
    // komposisi, jadi mencatat saat dibuang terlambat; harus sudah tersedia sebelum itu.
    private val lazyMap = WeakHashMap<LazyGridState, String>()
    fun peekLazy(s: LazyGridState): String? = lazyMap[s]
    fun putLazy(s: LazyGridState, key: String) { lazyMap[s] = key }
}

/** Kunci sel untuk [GridAnchors]. */
internal fun cellKeyOf(c: Cell): String = when (c) {
    is TileCell -> c.m.key
    is GroupCell -> c.members.first().key
    is HeaderCell -> c.id
}

/** Indeks sel yang memuat kunci [key] di [cells], atau -1. */
internal fun cellIndexOfKey(cells: List<Cell>, key: String): Int {
    for (i in cells.indices) {
        when (val c = cells[i]) {
            is TileCell -> if (c.m.key == key) return i
            is GroupCell -> if (c.members.any { it.key == key }) return i
            is HeaderCell -> if (c.id == key) return i
        }
    }
    return -1
}

/**
 * Sel acuan posisi saat berpindah antara grid biasa dan grid rapat: sel yang paling dekat dengan titik tengah
 * layar. Tengah layar yang dipertahankan, jadi foto yang sedang dilihat tetap di tengah setelah kolom berganti.
 */
internal fun gridCenterAnchor(s: LazyGridState): Int {
    val info = s.layoutInfo
    val vis = info.visibleItemsInfo
    if (vis.isEmpty()) return s.firstVisibleItemIndex
    val cy = info.viewportSize.height / 2
    val cx = info.viewportSize.width / 2
    val row = vis.filter { cy >= it.offset.y && cy < it.offset.y + it.size.height }.ifEmpty { vis }
    return row.minByOrNull {
        abs(it.offset.x + it.size.width / 2 - cx) + abs(it.offset.y + it.size.height / 2 - cy)
    }!!.index
}

/** Tata letak baris untuk grid rapat. Baris pembatas hari (rowCount = -1) lebar penuh, baris tile berisi sampai [cols] sel. */
internal class CoarseLayout(
    val cells: List<Cell>, val cols: Int, widthPx: Float, val gap: Float, val headerH: Float
) {
    // semua ukuran bulat (piksel utuh): tile tidak berkedip/bergetar saat digeser pelan
    val ts: Float = kotlin.math.floor((widthPx - gap * (cols - 1)) / cols).coerceAtLeast(1f)
    val pitch: Float = ts + gap
    val left: Float = kotlin.math.floor((widthPx - (cols * ts + (cols - 1) * gap)) / 2f).coerceAtLeast(0f)
    val rowTop = FloatArray(cells.size + 1)
    val rowFirst = IntArray(cells.size + 1)
    val rowCount = IntArray(cells.size + 1)
    val rows: Int
    val contentH: Float

    /** Daftar baris yang berisi tile (tanpa pembatas hari), dipakai kaca pembesar. */
    val tileRows = IntArray(cells.size + 1)
    val ordOfRow = IntArray(cells.size + 1) { -1 }
    var tileRowN = 0
        private set

    init {
        var r = 0
        var y = 0f
        var open = false
        for (i in cells.indices) {
            if (cells[i] is HeaderCell) {
                rowTop[r] = y; rowFirst[r] = i; rowCount[r] = -1
                y += headerH; r++; open = false
            } else if (!open || rowCount[r - 1] >= cols) {
                rowTop[r] = y; rowFirst[r] = i; rowCount[r] = 1
                ordOfRow[r] = tileRowN; tileRows[tileRowN++] = r
                y += pitch; r++; open = true
            } else {
                rowCount[r - 1]++
            }
        }
        rows = r
        contentH = y
    }

    /** Baris yang berisi koordinat y (koordinat isi, bukan layar). */
    fun rowAt(y: Float): Int {
        if (rows == 0) return 0
        var lo = 0
        var hi = rows - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (rowTop[mid] <= y) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun cellAtY(y: Float): Int = if (rows == 0) 0 else rowFirst[rowAt(y)]

    /** Sel di tengah layar (kolom tengah dari baris di tengah) untuk posisi gulir [scroll]. */
    fun centerCell(scroll: Float, heightPx: Float): Int {
        if (rows == 0) return 0
        val r = rowAt(scroll + heightPx / 2f)
        if (rowCount[r] <= 0) return rowFirst[r]
        return rowFirst[r] + (rowCount[r] / 2).coerceAtMost(cols / 2).coerceIn(0, rowCount[r] - 1)
    }

    /** Posisi gulir yang menaruh sel [i] di tengah layar. */
    fun scrollForCenter(i: Int, heightPx: Float): Float {
        if (rows == 0) return 0f
        val r = rowOfCell(i)
        val h = if (rowCount[r] < 0) headerH else ts
        return rowTop[r] + h / 2f - heightPx / 2f
    }

    /** Baris yang memuat sel [i]. */
    fun rowOfCell(i: Int): Int {
        if (rows == 0) return 0
        var lo = 0
        var hi = rows - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (rowFirst[mid] <= i) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun yOfCell(i: Int): Float = if (rows == 0) 0f else rowTop[rowOfCell(i)]

    /** Indeks sel tile di titik (x, y) koordinat isi, atau -1 (pembatas / celah luar / kosong). */
    fun tileAt(x: Float, y: Float): Int {
        if (rows == 0 || y < 0f || x < 0f) return -1
        val r = rowAt(y)
        if (rowCount[r] <= 0) return -1
        val c = ((x - left) / pitch).toInt()
        if (x < left || c >= rowCount[r]) return -1
        return rowFirst[r] + c
    }
}

/** Daftar tersebar (isi album, favorit, dll.) memuat thumbnail langsung dari ThumbCache sampai sebanyak ini kolom. */
internal const val DirectScatterCols = 24

/**
 * True kalau tile bertetangga di [l] rata-rata berada di lembar thumbnail yang berjauhan: satu baris menyentuh
 * jauh lebih banyak lembar daripada daftar yang utuh (utuh = [cols] / PER_SHEET + 1 lembar per baris).
 */
internal fun isScattered(l: CoarseLayout, slots: IntArray): Boolean {
    var rowsCounted = 0
    var spanSum = 0L
    for (r in 0 until l.rows) {
        val n = l.rowCount[r]
        if (n < 2) continue
        val a = slots[l.rowFirst[r]]
        val b = slots[l.rowFirst[r] + n - 1]
        if (a < 0 || b < 0) continue
        spanSum += kotlin.math.abs(b / ThumbSheets.PER_SHEET - a / ThumbSheets.PER_SHEET) + 1
        rowsCounted++
    }
    if (rowsCounted < 4) return false
    val avg = spanSum.toFloat() / rowsCounted
    val expected = l.cols.toFloat() / ThumbSheets.PER_SHEET + 1f
    return avg > expected * 1.5f
}

/**
 * Jumlah tile per sisi kaca pembesar: LensMaxN (7) di kolom terbanyak (MaxCols), mengecil linear sampai
 * LensMinN (4) di kolom pertama yang memakai kaca (DirectOpenCols + 1 = 13). Ukuran genap: tile yang diketuk
 * ada sedikit di kanan-bawah titik tengah.
 */
internal fun lensN(cols: Int): Int {
    val from = DirectOpenCols + 1
    val f = ((cols - from).toFloat() / (MaxCols - from).coerceAtLeast(1)).coerceIn(0f, 1f)
    return (LensMinN + f * (LensMaxN - LensMinN)).roundToInt().coerceIn(LensMinN, LensMaxN)
}

/** Status kaca pembesar (muncul saat satu foto diketuk di grid rapat). */
internal class Lens {
    var active by mutableStateOf(false)
    /** posisi (0 until n*n) di kaca pembesar yang sedang disorot border, -1 = tidak ada */
    var hover by mutableIntStateOf(-1)
    /** naik tiap thumbnail tajam selesai dimuat (kaca pembesar menggambar ulang) */
    var tick by mutableIntStateOf(0)
    /** n*n indeks sel grid (urutan baris demi baris), -1 = kotak kosong */
    var cells by mutableStateOf(IntArray(0))
    var idx = -1
    var n = 5
    var left = 0f
    var top = 0f
    var size = 0f
    var pad = 0f
    val cell: Float get() = (size - 2f * pad) / n

    /** Posisi kotak di kaca pembesar untuk titik layar (x, y), -1 jika di luar atau kotak kosong. */
    fun cellAt(x: Float, y: Float): Int {
        val gx = x - left - pad
        val gy = y - top - pad
        if (gx < 0f || gy < 0f) return -1
        val cs = cell
        val j = (gx / cs).toInt()
        val i = (gy / cs).toInt()
        if (j >= n || i >= n) return -1
        val k = i * n + j
        return if (cells.getOrElse(k) { -1 } >= 0) k else -1
    }

    fun close() { active = false; hover = -1 }
}

/**
 * Tetangga tile [idx] dalam kotak n x n (urutan grid tetap utuh, tidak diacak): tile yang ditahan di tengah,
 * bergeser kalau dekat tepi supaya kotak tetap penuh. Baris pembatas hari dilewati.
 */
internal fun lensCells(l: CoarseLayout, idx: Int, n: Int): IntArray {
    val out = IntArray(n * n) { -1 }
    val r = l.rowOfCell(idx)
    val ord = l.ordOfRow[r]
    if (ord < 0) return out
    val col = idx - l.rowFirst[r]
    val h = n / 2
    val total = l.tileRowN
    val o0 = (ord - h).coerceIn(0, (total - n).coerceAtLeast(0))
    val c0 = (col - h).coerceIn(0, (l.cols - n).coerceAtLeast(0))
    for (i in 0 until n) {
        val o = o0 + i
        if (o >= total) break
        val lr = l.tileRows[o]
        for (j in 0 until n) {
            val c = c0 + j
            if (c < l.rowCount[lr]) out[i * n + j] = l.rowFirst[lr] + c
        }
    }
    return out
}

/** Lama animasi penanda foto terakhir dilihat (ms). Dipakai juga oleh grid biasa di Gallery.kt. */
internal const val MarkTotalMs = 1450f

/** Kedipan border penanda: tiga kali nyala 200 ms / mati 200 ms. Dipakai grid rapat (7-12 kolom) dan grid biasa. */
internal fun markBlinkVisible(t: Float): Boolean = t >= 0f && t < 1200f && (t / 200f).toInt() % 2 == 0

private class MarkPaints(val dp: Float) {
    val fill = Paint().apply { style = Paint.Style.FILL; color = 0xFFFFFFFF.toInt() }
    val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFF000000.toInt(); strokeCap = Paint.Cap.ROUND; strokeWidth = 6f * dp
    }
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFFFFFFFF.toInt(); strokeCap = Paint.Cap.ROUND; strokeWidth = 3.5f * dp
    }
}

/**
 * Penanda foto terakhir dilihat di atas [MarkerXCols] kolom: huruf X besar yang pusatnya tepat di foto itu,
 * diam 100 ms, lalu mengecil diikuti lingkaran yang berakhir mengelilingi foto. Foto diberi blok putih polos.
 * [t] = waktu sejak mulai (ms).
 */
private fun drawMarkerX(
    nc: android.graphics.Canvas, p: MarkPaints, tx: Float, ty: Float, ts: Float, t: Float, w: Float, h: Float
) {
    val hold = 100f
    val shrink = 650f
    val linger = 300f
    val fade = 350f
    val cx = tx + ts / 2f
    val cy = ty + ts / 2f
    val endShow = hold + shrink + linger
    val fadeA = if (t <= endShow) 1f else (1f - (t - endShow) / fade).coerceIn(0f, 1f)
    // blok putih polos di foto (ukuran minimum supaya tetap kelihatan di 60 kolom)
    val hs = maxOf(ts, 9f * p.dp) / 2f
    p.fill.alpha = (fadeA * 235f).toInt()
    nc.drawRect(cx - hs, cy - hs, cx + hs, cy + hs, p.fill)

    val ringMin = maxOf(ts * 0.75f, 11f * p.dp)
    // X: diam dulu 100 ms, lalu mengecil ke foto
    val sp = ((t - hold) / shrink).coerceIn(0f, 1f)
    val se = 1f - (1f - sp) * (1f - sp) * (1f - sp)
    val armMax = maxOf(w, h) * 0.55f
    val arm = armMax + (ringMin * 0.9f - armMax) * se
    val xAlpha = if (t < hold + shrink) 1f else (1f - (t - hold - shrink) / (linger * 0.5f)).coerceIn(0f, 1f)
    if (xAlpha > 0f) {
        val d = arm * 0.70710678f
        p.shadow.alpha = (xAlpha * 150f).toInt()
        p.line.alpha = (xAlpha * 255f).toInt()
        nc.drawLine(cx - d, cy - d, cx + d, cy + d, p.shadow)
        nc.drawLine(cx - d, cy + d, cx + d, cy - d, p.shadow)
        nc.drawLine(cx - d, cy - d, cx + d, cy + d, p.line)
        nc.drawLine(cx - d, cy + d, cx + d, cy - d, p.line)
    }
    // lingkaran menyusul sedikit di belakang X, berakhir di foto
    val rp = ((t - hold - 120f) / shrink).coerceIn(0f, 1f)
    val re = 1f - (1f - rp) * (1f - rp) * (1f - rp)
    val ringMax = maxOf(w, h) * 0.38f
    val ringR = ringMax + (ringMin - ringMax) * re
    val ringA = ((t - hold) / 120f).coerceIn(0f, 1f) * fadeA
    if (ringA > 0f) {
        p.shadow.alpha = (ringA * 150f).toInt()
        p.line.alpha = (ringA * 255f).toInt()
        nc.drawCircle(cx, cy, ringR, p.shadow)
        nc.drawCircle(cx, cy, ringR, p.line)
    }
}

/** Penanda foto terakhir dilihat sampai [MarkerXCols] kolom: border foto berkedip tiga kali. */
private fun drawMarkerBlink(nc: android.graphics.Canvas, p: MarkPaints, tx: Float, ty: Float, ts: Float, t: Float) {
    if (!markBlinkVisible(t)) return
    val o = p.dp * 1.5f
    p.shadow.alpha = 170
    p.line.alpha = 255
    nc.drawRect(tx - o, ty - o, tx + ts + o, ty + ts + o, p.shadow)
    nc.drawRect(tx - o, ty - o, tx + ts + o, ty + ts + o, p.line)
}

/**
 * Grid rapat (lebih dari OpenCols = 6 kolom): satu Canvas, tanpa node per tile. Thumbnail diambil langsung
 * dari lembar thumbnail mini ([ThumbSheets]). Scroll, fling, cubit zoom, ketuk, tahan dan seret-pilih
 * dihitung sendiri dari posisi sentuhan.
 *
 * Sampai DirectOpenCols (12) kolom ketuk langsung membuka foto. Di atasnya, ketuk satu foto: muncul kaca pembesar (n x n foto di sekitarnya, urutan grid tetap, bukan zoom
 * biasa), foto lain meredup. Pilih foto dengan mengetuknya, atau sentuh kaca lalu geser jempol dan lepas.
 * Foto langsung dibuka; setelah viewer ditutup grid tetap di jumlah kolom semula.
 */
@Composable
internal fun CoarseGrid(
    cells: List<Cell>,
    /** Set lembar thumbnail: urut tanggal = [ThumbSheets.date], urut ukuran = [ThumbSheets.size]. */
    sheets: SheetSet,
    cols: Int,
    colsF: MutableFloatState,
    gridState: LazyGridState,
    selection: SelectionState,
    widthPx: Float,
    heightPx: Float,
    onMarquee: (Rect?) -> Unit,
    blink: () -> Unit,
    days: DayGroups,
    onOpen: (Media) -> Unit,
    markKey: String?,
    viewKey: String? = null,
    onMarkDone: () -> Unit
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val gap = with(density) { 1.dp.toPx() }.roundToInt().coerceAtLeast(1).toFloat()
    val headerH = with(density) { 38.dp.toPx() }.roundToInt().toFloat()
    val layout = remember(cells, cols, widthPx) { CoarseLayout(cells, cols, widthPx, gap, headerH) }
    fun maxScroll(l: CoarseLayout) = (l.contentH - heightPx).coerceAtLeast(0f)

    var scroll by remember { mutableFloatStateOf(0f) }

    // Tata letak berubah (kolom diganti, daftar berubah): pertahankan sel paling atas yang sama
    val holder = remember { arrayOfNulls<CoarseLayout>(1) }
    if (holder[0] !== layout) {
        val old = holder[0]
        val anchor = if (old == null) {
            val k = GridAnchors.peek(gridState) ?: GridAnchors.peekLazy(gridState)
            if (k != null) (if (k.isEmpty()) 0 else cellIndexOfKey(cells, k).coerceAtLeast(0))
            else Snapshot.withoutReadObservation { gridCenterAnchor(gridState) }
        } else {
            old.centerCell(Snapshot.withoutReadObservation { scroll }, heightPx)
        }
        scroll = layout.scrollForCenter(anchor.coerceIn(0, (cells.size - 1).coerceAtLeast(0)), heightPx)
            .coerceIn(0f, maxScroll(layout))
        holder[0] = layout
    }
    LaunchedEffect(layout) {
        snapshotFlow { layout.centerCell(scroll, heightPx) }.collect { i ->
            cells.getOrNull(i)?.let { GridAnchors.put(gridState, cellKeyOf(it)) }
        }
    }

    val scrollState = rememberScrollableState { delta ->
        val max = maxScroll(layout)
        val next = (scroll - delta).coerceIn(0f, max)
        val consumed = scroll - next
        scroll = next
        consumed
    }

    val selecting = selection.active
    val selected = selection.keys
    val selectedNow by rememberUpdatedState(selected)

    val slots = remember(cells, sheets, sheets.indexVer) {
        IntArray(cells.size) { i -> (cells[i] as? TileCell)?.let { sheets.slotOf(it.m) } ?: -2 }
    }

    val textPaint = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFE0E0E0.toInt()
            textSize = with(density) { 14.sp.toPx() }
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }
    val bmpPaint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val boxPx = with(density) { 20.dp.toPx() }
    val cornerPx = with(density) { 4.dp.toPx() }
    val checkInset = with(density) { 44.dp.toPx() }
    val outlinePaint = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = with(density) { 2.dp.toPx() }; color = 0xB3FFFFFF.toInt()
        }
    }
    val fillPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF2196F3.toInt() } }
    val markPaint = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = with(density) { 2.5.dp.toPx() }
            strokeCap = Paint.Cap.ROUND; color = 0xFFFFFFFF.toInt()
        }
    }
    val tmpRect = remember { RectF() }
    val markPaints = remember(density) { MarkPaints(density.density) }
    val dimPaint = remember { Paint().apply { style = Paint.Style.FILL; color = 0xC7000000.toInt() } }
    val lensBg = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF141414.toInt() } }
    val lensBlank = remember { Paint().apply { style = Paint.Style.FILL; color = 0xFF262626.toInt() } }
    val lensFrame = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = with(density) { 2.dp.toPx() }; color = 0xFFFFFFFF.toInt()
        }
    }
    val hoverOuter = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = with(density) { 6.dp.toPx() }; color = 0xCC000000.toInt()
        }
    }
    val hoverPaint = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = with(density) { 3.5.dp.toPx() }; color = 0xFFFFFFFF.toInt()
        }
    }
    val sepPaint = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = with(density) { 2.dp.toPx() }; color = 0xB3FFFFFF.toInt()
        }
    }
    val lensPad = with(density) { 6.dp.toPx() }
    val lensGap = with(density) { 1.5.dp.toPx() }
    val lensRadius = with(density) { 14.dp.toPx() }
    // terpilih: biru transparan (bukan putih) supaya thumbnail di bawahnya tetap kelihatan
    val selPaint = remember { Paint().apply { color = 0x662196F3 } }
    val src = remember { IRect() }
    val dst = remember { RectF() }
    val padX = with(density) { 12.dp.toPx() }

    fun keyOf(idx: Int): String? = (cells.getOrNull(idx) as? TileCell)?.m?.key

    fun toggleDay(d: Int) {
        val now = selectedNow
        val ks = days.keysOf(d)
        selection.keys = if (days.state(d, now) == 2) now - ks.toSet() else now + ks
    }

    /** Buka viewer; kalau belum ada thumbnail di cache, pinjam potongan lembar mini supaya tidak hitam dulu. */
    fun openMedia(m: Media) {
        val slot = sheets.slotOf(m)
        if (slot >= 0 && ThumbCache.best(m.key) == null) {
            val sheet = sheets.sheet(slot / ThumbSheets.PER_SHEET, 0)
            if (sheet != null) {
                val cp = sheet.width / ThumbSheets.PER_ROW
                val pos = slot % ThumbSheets.PER_SHEET
                ThumbCache.putPreview(
                    m.key,
                    android.graphics.Bitmap.createBitmap(sheet, (pos % ThumbSheets.PER_ROW) * cp, (pos / ThumbSheets.PER_ROW) * cp, cp, cp)
                )
            }
        }
        onOpen(m)
    }

    // ---- kaca pembesar ----
    val lens = remember { Lens() }
    DisposableEffect(Unit) { onDispose { lens.close() } }

    fun openLens(idx: Int, lay: CoarseLayout) {
        val n = lensN(lay.cols)
        val size = minOf(widthPx * 0.92f, heightPx * 0.62f)
        val row = lay.rowOfCell(idx)
        val cx = lay.left + (idx - lay.rowFirst[row]) * lay.pitch + lay.ts / 2f
        val cy = lay.rowTop[row] - scroll + lay.ts / 2f
        val margin = with(density) { 12.dp.toPx() }
        val topMin = with(density) { 72.dp.toPx() } // ruang untuk petunjuk di atas
        lens.n = n
        lens.size = size
        lens.pad = lensPad
        // pusat kaca pembesar = pusat foto yang ditahan; digeser seperlunya supaya tidak keluar layar
        lens.left = (cx - size / 2f).coerceIn(margin, (widthPx - size - margin).coerceAtLeast(margin))
        lens.top = (cy - size / 2f).coerceIn(topMin, (heightPx - size - margin).coerceAtLeast(topMin))
        lens.cells = lensCells(lay, idx, n)
        lens.idx = idx
        lens.hover = lens.cells.indexOf(idx)
        lens.tick++
        lens.active = true
    }

    /** Buka foto di kotak [k] kaca pembesar. */
    fun openCell(k: Int) {
        val m = (cells.getOrNull(lens.cells.getOrElse(k) { -1 }) as? TileCell)?.m
        lens.close()
        if (m != null) openMedia(m)
    }

    // thumbnail tajam untuk kotak di kaca pembesar, dari tengah ke luar (lembar mini hanya cadangan buram)
    LaunchedEffect(lens.active, lens.idx) {
        if (!lens.active) return@LaunchedEffect
        val n = lens.n
        val bucket = ThumbCache.bucketFor(lens.cell.roundToInt())
        val c = lens.cells.indexOf(lens.idx)
        val order = lens.cells.indices.filter { lens.cells[it] >= 0 }
            .sortedBy { maxOf(abs(it / n - c / n), abs(it % n - c % n)) }
        coroutineScope {
            for (k in order) {
                val m = (cells.getOrNull(lens.cells[k]) as? TileCell)?.m ?: continue
                if (ThumbCache.exact(m.key, bucket) != null) continue
                launch {
                    val bmp = withContext(Dispatchers.IO) {
                        loadGate.withPermit {
                            ensureActive()
                            ThumbCache.load(context, m, bucket, bucket)
                        }
                    }
                    if (bmp != null) lens.tick++
                }
            }
        }
    }

    // ---- daftar yang "tersebar" di lembar thumbnail ----
    // Lembar thumbnail disusun menurut SELURUH media. Daftar bagian (isi album, favorit, foto saja) mengambil tile
    // dari lembar yang saling berjauhan: satu baris bisa menyentuh belasan lembar, muatan layar melebihi cache,
    // lembar terus dibuang dan didekode ulang, dan tile tampak kedut-kedut (sama seperti masalah video saja di
    // update 17). Untuk daftar seperti ini (sampai DirectScatterCols kolom) tile diambil langsung dari ThumbCache.
    val scattered = remember(layout, slots) { isScattered(layout, slots) }
    val direct = layout.ts > ThumbSheets.CELL || (scattered && cols <= DirectScatterCols)

    // ---- thumbnail tajam untuk tile besar ----
    // Lembar mini hanya 96px per foto. Begitu tile di layar lebih besar dari itu (sekitar 7-10 kolom) hasilnya
    // pecah/buram karena diperbesar, jadi baris yang kelihatan (plus 2 baris di atas dan bawah) dimuat dari
    // ThumbCache seperti grid biasa. Selama belum siap tetap dipakai lembar mini (tidak ada tile kosong).
    var hiTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(layout, direct) {
        val l = layout
        if (!direct || l.rows == 0) return@LaunchedEffect
        val bucket = ThumbCache.bucketFor(l.ts.roundToInt())
        snapshotFlow { l.rowAt(scroll) }.collectLatest { first ->
            val last = l.rowAt(scroll + heightPx)
            val from = (first - 2).coerceAtLeast(0)
            val to = (last + 2).coerceAtMost(l.rows - 1)
            // yang kelihatan dulu, baru baris cadangan
            val order = (first..last).toList() + ((last + 1)..to).toList() + (from until first).toList()
            coroutineScope {
                for (row in order) {
                    if (l.rowCount[row] <= 0) continue
                    for (k in 0 until l.rowCount[row]) {
                        val m = (cells.getOrNull(l.rowFirst[row] + k) as? TileCell)?.m ?: continue
                        if (ThumbCache.exact(m.key, bucket) != null) continue
                        launch {
                            val bmp = withContext(Dispatchers.IO) {
                                loadGate.withPermit {
                                    ensureActive()
                                    ThumbCache.load(context, m, bucket, bucket)
                                }
                            }
                            if (bmp != null) hiTick++
                        }
                    }
                }
            }
        }
    }

    // ---- penanda foto terakhir dilihat ----
    val traceContext = androidx.compose.ui.platform.LocalContext.current
    val markIdx = remember(cells, markKey) {
        if (markKey == null) -1 else cells.indexOfFirst { it is TileCell && it.m.key == markKey }
    }
    // Layout dan tinggi viewport TERBARU (bukan yang tertangkap saat efek diluncurkan): bar sistem yang tampil / hilang
    // saat viewer dibuka / ditutup mengubah heightPx.
    val layoutNow by rememberUpdatedState(layout)
    val heightNow by rememberUpdatedState(heightPx)
    val safeMarginPx = with(density) { 72.dp.toPx() }
    /** Gulir ke tengah layar kalau sel [idx] terlalu dekat tepi (zona aman 72dp), memakai tinggi viewport terbaru. */
    fun keepInSafeZone(idx: Int) {
        val l = layoutNow
        val h = heightNow
        val y = l.yOfCell(idx)
        if (y - scroll < safeMarginPx || y - scroll + l.ts > h - safeMarginPx) {
            scroll = (y - (h - l.ts) / 2f).coerceIn(0f, (l.contentH - h).coerceAtLeast(0f))
        }
    }
    // selagi viewer terbuka: gulir ke media yang sedang dilihat, supaya saat viewer ditutup penanda langsung berkedip
    LaunchedEffect(viewKey) {
        val vk = viewKey ?: return@LaunchedEffect
        val vi = cells.indexOfFirst { it is TileCell && it.m.key == vk }
        if (vi >= 0) keepInSafeZone(vi)
    }
    val markT = remember { Animatable(0f) }
    var markOn by remember { mutableStateOf(false) }
    var touched by remember { mutableStateOf(false) }
    // posisi tile media yang dilihat, dilaporkan untuk animasi tutup
    var origin by remember { mutableStateOf(Offset.Zero) }
    var closeCell by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val viewingNow = ViewerEvents.viewing
    LaunchedEffect(viewKey, viewingNow, cells) {
        if (viewKey == null || viewingNow == null) return@LaunchedEffect
        val i = cells.indexOfFirst { it is TileCell && it.m.key == viewKey }
        closeCell = if (i >= 0) viewingNow to i else null
    }
    LaunchedEffect(layout, closeCell) {
        val (k, i) = closeCell ?: return@LaunchedEffect
        if (i >= cells.size) return@LaunchedEffect
        snapshotFlow { Triple(scroll, origin, CloseAnim.tracks(k)) }.collect { (sc, o, on) ->
            if (!on) return@collect
            val row = layout.rowOfCell(i)
            val x = o.x + layout.left + (i - layout.rowFirst[row]) * layout.pitch
            val y = o.y + layout.rowTop[row] - sc
            CloseAnim.target = k to Rect(x, y, x + layout.ts, y + layout.ts)
        }
    }
    LaunchedEffect(markIdx, ViewerEvents.closed) {
        if (markIdx < 0) {
            markOn = false
            touched = false
            if (markKey != null) onMarkDone()
            return@LaunchedEffect
        }
        if (!touched) keepInSafeZone(markIdx)
        trace(traceContext, "Penanda (grid rapat): ${(cells[markIdx] as? TileCell)?.m?.name} | sel ${markIdx + 1}/${cells.size} | $cols kolom")
        snapshotFlow { CloseAnim.req }.first { it == null }
        markT.snapTo(0f)
        markOn = true
        markT.animateTo(MarkTotalMs, tween(MarkTotalMs.toInt(), easing = LinearEasing))
        markOn = false
        onMarkDone()
    }
    // sehabis viewer ditutup dengan animasi: tile digambar melingkar dari foto tujuan
    DisposableEffect(Unit) { CloseAnim.coarse = true; onDispose { CloseAnim.coarse = false } }
    // begitu foto tiba (req kosong): cepat di awal, lambat di akhir
    LaunchedEffect(ViewerEvents.closed, CloseAnim.req == null) {
        if (CloseAnim.req == null && CloseAnim.reveal < 1f) {
            animate(0f, 1f, animationSpec = tween(250, easing = CubicBezierEasing(0.1f, 0.7f, 0.25f, 1f))) { v, _ ->
                CloseAnim.reveal = v
            }
        }
    }
    // kaca pembesar dibuka: penanda langsung dibuang
    LaunchedEffect(lens.active) {
        if (lens.active) { markOn = false; onMarkDone() }
    }
    // tinggi viewport berubah selagi penanda tampil (bar sistem kembali setelah viewer ditutup): sesuaikan lagi posisinya
    LaunchedEffect(heightPx) {
        if (markOn && !touched && markIdx >= 0) keepInSafeZone(markIdx)
    }

    // clipToBounds: Canvas tidak memotong gambarnya sendiri, tanpa ini baris yang separuh tergulir ke atas
    // menimpa panel di atas grid (juga tanda X / lingkaran penanda yang melewati batas)
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }.clipToBounds().background(Color.Black)) {
        Box(
            Modifier.fillMaxSize()
                // cubit dua jari: ubah jumlah kolom
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        touched = true // penanda tetap jalan sampai durasinya habis, grid tidak digeser paksa
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                val zoom = event.calculateZoom()
                                if (zoom != 1f) {
                                    colsF.floatValue = (colsF.floatValue / zoom).coerceIn(1f, MaxCols.toFloat())
                                }
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                // seret-pilih: (a) tahan satu foto lalu langsung geser tanpa mengangkat jari, atau (b) di mode select,
                // geser kiri-kanan. Gayanya (kotak / urut tanggal) dari DragSelectPrefs.style. Kunci pointerInput tidak
                // memuat `selecting`: mode select menyala di tengah gerakan tahan dan gerakannya tidak boleh terputus.
                .pointerInput(layout, days) {
                    val edge = 72.dp.toPx()
                    val host = object : DragHost {
                        override fun cellAt(x: Float, y: Float): Int = layout.tileAt(x, y + scroll)

                        override fun keysOfCell(i: Int): List<String> = keyOf(i)?.let { listOf(it) } ?: emptyList()

                        override fun boxQuery(rect: Rect, hit: MutableSet<String>, visible: MutableSet<String>) {
                            val top = rect.top + scroll
                            val bottom = rect.bottom + scroll
                            var r = layout.rowAt(top)
                            while (r < layout.rows && layout.rowTop[r] < bottom) {
                                val cnt = layout.rowCount[r]
                                if (cnt > 0 && layout.rowTop[r] + layout.ts > top) {
                                    val c0 = ((rect.left - layout.left) / layout.pitch).toInt().coerceAtLeast(0)
                                    val c1 = minOf(((rect.right - layout.left) / layout.pitch).toInt(), cnt - 1)
                                    for (c in c0..c1) keyOf(layout.rowFirst[r] + c)?.let { hit += it }
                                }
                                r++
                            }
                            // tile yang kelihatan di layar
                            var vr = layout.rowAt(scroll)
                            while (vr < layout.rows && layout.rowTop[vr] < scroll + heightPx) {
                                for (c in 0 until layout.rowCount[vr].coerceAtLeast(0)) keyOf(layout.rowFirst[vr] + c)?.let { visible += it }
                                vr++
                            }
                        }

                        // dy > 0 = maju; ScrollableState memakai tanda sebaliknya
                        override suspend fun scrollForward(dy: Float): Float = -scrollState.scrollBy(-dy)
                    }
                    val selector = DragSelector(selection, host, scope) { onMarquee(it) }

                    // hari di bawah titik (pembatas atau tile), -1 jika tidak ada
                    fun dayAtPoint(x: Float, y: Float): Int {
                        val cy = y + scroll
                        if (layout.rows == 0 || cy < 0f) return -1
                        val rr = layout.rowAt(cy)
                        val first = layout.rowFirst[rr]
                        val ci = if (layout.rowCount[rr] < 0) first else layout.tileAt(x, cy).let { if (it >= 0) it else first }
                        return days.dayOfCell.getOrElse(ci) { -1 }
                    }

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val slop = viewConfiguration.touchSlop

                        // Pembatas tanggal: ketuk = pilih / lepas satu hari, tahan lalu seret ke tanggal lain = pilih rentang hari
                        val dayA = if (selection.active && layout.rows > 0 && down.position.y + scroll >= 0f &&
                            layout.rowCount[layout.rowAt(down.position.y + scroll)] < 0
                        ) days.dayOfCell.getOrElse(layout.rowFirst[layout.rowAt(down.position.y + scroll)]) { -1 } else -1
                        if (dayA >= 0) {
                            var out = 0
                            val res = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                while (out == 0) {
                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                    if (ev.changes.count { it.pressed } > 1) {
                                        out = 3
                                    } else {
                                        val ch = ev.changes.firstOrNull { it.id == down.id }
                                        if (ch == null) out = 3
                                        else if (!ch.pressed) out = 1
                                        else if ((ch.position - down.position).getDistance() > slop) out = 2
                                    }
                                }
                                out
                            }
                            if (res == 1) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                toggleDay(dayA)
                            } else if (res == null) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                val base = selectedNow
                                val addMode = days.state(dayA, base) != 2
                                var dayB = dayA
                                var curX = down.position.x
                                var curY = down.position.y
                                fun applyDays() {
                                    val rg = days.range(dayA, dayB)
                                    selection.keys = if (addMode) base + rg else base - rg
                                }
                                applyDays()
                                val scroller = scope.launch {
                                    while (true) {
                                        delay(16)
                                        val h = size.height.toFloat()
                                        val dy = when {
                                            curY < edge -> -(edge - curY) / edge * 28f
                                            curY > h - edge -> (curY - (h - edge)) / edge * 28f
                                            else -> 0f
                                        }
                                        if (dy != 0f) {
                                            scrollState.scrollBy(-dy)
                                            val d = dayAtPoint(curX, curY)
                                            if (d >= 0 && d != dayB) { dayB = d; applyDays() }
                                        }
                                    }
                                }
                                try {
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                                        val ch = ev.changes.firstOrNull { it.id == down.id }
                                        ev.changes.forEach { it.consume() }
                                        if (ch == null || !ch.pressed) break
                                        curX = ch.position.x
                                        curY = ch.position.y
                                        val d = dayAtPoint(curX, curY)
                                        if (d >= 0 && d != dayB) { dayB = d; applyDays() }
                                    }
                                } finally {
                                    scroller.cancel()
                                }
                            }
                            return@awaitEachGesture
                        }

                        // tahan satu foto lalu geser tanpa mengangkat jari: mulai mode select dan langsung seret-pilih
                        val heldCell = host.cellAt(down.position.x, down.position.y)
                        if (heldCell >= 0) {
                            val res = awaitHold(down, slop, viewConfiguration.longPressTimeoutMillis)
                            if (res == HoldLong) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                val heldKeys = host.keysOfCell(heldCell)
                                val fresh = !selection.active
                                val wasSelected = heldKeys.isNotEmpty() && heldKeys.all { it in selectedNow }
                                if (fresh) selection.start(heldKeys.firstOrNull())
                                selector.begin(
                                    DragSelectPrefs.style, down.position.x, down.position.y,
                                    size.height.toFloat(), edge, forceAdd = fresh || !wasSelected
                                )
                                try {
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                                        val ch = ev.changes.firstOrNull { it.id == down.id }
                                        ev.changes.forEach { it.consume() } // ketukan setelah tahan tidak boleh membuka foto
                                        if (ch == null || !ch.pressed) break
                                        selector.move(ch.position.x, ch.position.y)
                                    }
                                } finally {
                                    selector.finish()
                                }
                                return@awaitEachGesture
                            }
                            if (res != HoldMoved) return@awaitEachGesture
                        }
                        // di luar mode select, geser biasa = scroll
                        if (!selection.active) return@awaitEachGesture

                        // mode select: geser kiri-kanan = seret-pilih
                        var started = false
                        var vertical = false
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                vertical = true
                                if (started) { started = false; selector.finish() }
                            }
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!started && !vertical) {
                                val d = c.position - down.position
                                if (d.getDistance() > slop) {
                                    if (abs(d.x) > abs(d.y)) {
                                        started = true
                                        selector.begin(
                                            DragSelectPrefs.style, down.position.x, down.position.y,
                                            size.height.toFloat(), edge, forceAdd = false
                                        )
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    } else {
                                        vertical = true
                                    }
                                }
                            }
                            if (started) {
                                selector.move(c.position.x, c.position.y)
                                c.consume()
                            }
                        } while (event.changes.any { it.pressed })
                        selector.finish()
                    }
                }
                // ketuk: pilih (mode select), langsung buka (sampai 12 kolom), atau kaca pembesar di foto yang diketuk (13+ kolom)
                .pointerInput(layout) {
                    detectTapGestures(
                        onTap = { p ->
                            if (selection.active) {
                                keyOf(layout.tileAt(p.x, p.y + scroll))?.let { selection.toggle(it) }
                            } else {
                                val lay = holder[0] ?: layout
                                val idx = lay.tileAt(p.x, p.y + scroll)
                                if (idx >= 0) {
                                    if (lay.cols <= DirectOpenCols) {
                                        // 7-12 kolom: tile cukup besar, langsung buka tanpa kaca pembesar
                                        (cells.getOrNull(idx) as? TileCell)?.m?.let { openMedia(it) }
                                    } else {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        openLens(idx, lay)
                                    }
                                }
                            }
                        }
                    )
                }
                .scrollable(scrollState, Orientation.Vertical)
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val sc = scroll.roundToInt().toFloat() // posisi bulat
                @Suppress("UNUSED_VARIABLE")
                val redraw = sheets.decodeVer + hiTick // berubah saat lembar / thumbnail tajam baru siap
                val sel = selected
                val mt = if (markOn && !lens.active) markT.value else -1f
                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    val l = layout
                    val ts = l.ts
                    val lod = ThumbSheets.lodFor(ts)
                    // tile lebih besar dari thumbnail lembar (96px): pakai thumbnail tajam dari ThumbCache jika sudah ada
                    val hiBucket = if (direct) ThumbCache.bucketFor(ts.roundToInt()) else 0
                    val firstRow = l.rowAt(sc)
                    // pusat dan jari-jari lingkaran yang sudah boleh digambar
                    val rv = CloseAnim.reveal
                    val from = closeCell?.second?.takeIf { rv < 1f && it < cells.size }
                    var fx = 0f
                    var fy = 0f
                    if (from != null) {
                        val fr = l.rowOfCell(from)
                        fx = l.left + (from - l.rowFirst[fr]) * l.pitch
                        fy = l.rowTop[fr] - sc
                    }
                    // selagi foto masih terbang (rv = 0) tidak ada yang digambar, lembarnya saja yang disiapkan
                    val waiting = from != null && rv <= 0f
                    val radius = if (waiting) -1f else rv * kotlin.math.hypot(size.width, size.height) + ts * 2f
                    // siapkan (dekode) lembar untuk baris di luar layar DULU, lalu gambar baris yang kelihatan.
                    // Urutan ini penting: lembar yang kelihatan jadi yang paling baru dipakai di cache,
                    // jadi tidak ikut terbuang saat lembar prefetch masuk (penyebab tile berkedip kosong).
                    fun prefetch(row: Int) {
                        if (row < 0 || row >= l.rows || l.rowCount[row] <= 0) return
                        val a = slots[l.rowFirst[row]]
                        val b = slots[l.rowFirst[row] + l.rowCount[row] - 1]
                        if (a >= 0) sheets.ensure(a / ThumbSheets.PER_SHEET, lod)
                        if (b >= 0) sheets.ensure(b / ThumbSheets.PER_SHEET, lod)
                    }
                    if (waiting && !(scattered && ts <= ThumbSheets.CELL)) {
                        for (pr in firstRow..l.rowAt(sc + size.height)) prefetch(pr)
                    }
                    if (from == null && !(scattered && ts <= ThumbSheets.CELL)) {
                        val lastVisible = l.rowAt(sc + size.height)
                        val ahead = l.rowAt(sc + size.height * 1.7f)
                        for (pr in lastVisible + 1..ahead) prefetch(pr)
                        val behind = l.rowAt((sc - size.height * 0.7f).coerceAtLeast(0f))
                        for (pr in behind until firstRow) prefetch(pr)
                    }
                    var r = firstRow
                    while (r < l.rows) {
                        val top = l.rowTop[r] - sc
                        if (top > size.height) break
                        val cnt = l.rowCount[r]
                        if (cnt < 0) {
                            val h = cells[l.rowFirst[r]] as? HeaderCell
                            if (h != null && (from == null || abs(top - fy) < radius)) {
                                nc.drawText(h.label, padX, top + l.headerH * 0.68f, textPaint)
                                if (selecting) {
                                    val di = days.dayOfCell.getOrElse(l.rowFirst[r]) { -1 }
                                    if (di >= 0) {
                                        val st = days.state(di, sel)
                                        val cx = size.width - checkInset
                                        val cy = top + l.headerH / 2f
                                        val half = boxPx / 2f
                                        tmpRect.set(cx - half, cy - half, cx + half, cy + half)
                                        if (st == 0) {
                                            nc.drawRoundRect(tmpRect, cornerPx, cornerPx, outlinePaint)
                                        } else {
                                            nc.drawRoundRect(tmpRect, cornerPx, cornerPx, fillPaint)
                                            if (st == 2) {
                                                nc.drawLine(cx - half * 0.5f, cy, cx - half * 0.1f, cy + half * 0.45f, markPaint)
                                                nc.drawLine(cx - half * 0.1f, cy + half * 0.45f, cx + half * 0.55f, cy - half * 0.4f, markPaint)
                                            } else {
                                                nc.drawLine(cx - half * 0.5f, cy, cx + half * 0.5f, cy, markPaint)
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            for (k in 0 until cnt) {
                                val idx = l.rowFirst[r] + k
                                val x = l.left + k * l.pitch
                                // di luar lingkaran: belum digambar (lembarnya juga belum diminta)
                                if (from != null && (waiting || (x - fx) * (x - fx) + (top - fy) * (top - fy) > radius * radius)) continue
                                val slot = slots[idx]
                                var drawn = false
                                if (hiBucket > 0) {
                                    val hk = (cells[idx] as? TileCell)?.m?.key
                                    val hi = if (hk != null) ThumbCache.exact(hk, hiBucket) ?: ThumbCache.near(hk, hiBucket) else null
                                    if (hi != null) {
                                        val sq = minOf(hi.width, hi.height)
                                        val hx = (hi.width - sq) / 2
                                        val hy = (hi.height - sq) / 2
                                        src.set(hx, hy, hx + sq, hy + sq)
                                        dst.set(x, top, x + ts, top + ts)
                                        nc.drawBitmap(hi, src, dst, bmpPaint)
                                        drawn = true
                                    }
                                }
                                if (!drawn && slot >= 0) {
                                    val bmp = sheets.sheet(slot / ThumbSheets.PER_SHEET, lod)
                                    if (bmp != null) {
                                        val cp = bmp.width / ThumbSheets.PER_ROW // ukuran satu thumbnail di bitmap ini
                                        val pos = slot % ThumbSheets.PER_SHEET
                                        val sx = (pos % ThumbSheets.PER_ROW) * cp
                                        val sy = (pos / ThumbSheets.PER_ROW) * cp
                                        src.set(sx, sy, sx + cp, sy + cp)
                                        dst.set(x, top, x + ts, top + ts)
                                        nc.drawBitmap(bmp, src, dst, bmpPaint)
                                    }
                                }
                                if (sel.isNotEmpty()) {
                                    val key = (cells[idx] as? TileCell)?.m?.key
                                    if (key != null && key in sel) nc.drawRect(x, top, x + ts, top + ts, selPaint)
                                }
                            }
                        }
                        r++
                    }
                    // tile tujuan dikosongkan selagi foto masih mengecil ke sana
                    val cc = closeCell
                    if (cc != null && CloseAnim.req?.key == cc.first && cc.second < cells.size) {
                        val cr = l.rowOfCell(cc.second)
                        val x = l.left + (cc.second - l.rowFirst[cr]) * l.pitch
                        val y = l.rowTop[cr] - sc
                        nc.drawRect(x, y, x + ts, y + ts, Paint().apply { color = 0xFF000000.toInt() })
                    }
                    // penanda foto terakhir dilihat (di atas semua tile)
                    if (mt >= 0f && markIdx >= 0) {
                        val mr = l.rowOfCell(markIdx)
                        val tx = l.left + (markIdx - l.rowFirst[mr]) * l.pitch
                        val ty = l.rowTop[mr] - sc
                        if (cols > MarkerXCols && !CloseAnim.fromAnim) drawMarkerX(nc, markPaints, tx, ty, ts, mt, size.width, size.height)
                        else drawMarkerBlink(nc, markPaints, tx, ty, ts, mt)
                    }
                }
            }
        }

        CoarseScroller(
            canScroll = layout.contentH > heightPx,
            frac = { val m = maxScroll(layout); if (m > 0f) (scroll / m).coerceIn(0f, 1f) else 0f },
            label = { f ->
                var i = layout.cellAtY(f * maxScroll(layout)).coerceIn(0, (cells.size - 1).coerceAtLeast(0))
                var m: Media? = null
                var j = i
                while (j < cells.size && m == null) { m = (cells[j] as? TileCell)?.m; j++ }
                j = i
                while (j >= 0 && m == null) { m = (cells[j] as? TileCell)?.m; j-- }
                m?.let { dateText(it.date) } ?: ""
            },
            scrolling = scrollState.isScrollInProgress,
            onSeek = { f -> scroll = (f * maxScroll(layout)).coerceIn(0f, maxScroll(layout)) },
            onSeekStart = { scope.launch { scrollState.scroll { } } }
        )

        if (sheets.progressDone < sheets.progressTotal) {
            Text(
                "Menyiapkan pratinjau ${sheets.label}${sheets.progressDone}/${sheets.progressTotal}",
                Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)
                    .background(Color(0xCC202020), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelSmall, color = Color.White
            )
        }

        if (lens.active) {
            BackHandler { lens.close() }
            Canvas(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    // kaca pembesar sudah terbuka (jari dilepas): sentuh = sorot, lepas di foto = buka, lepas di luar = tutup
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        var cur = down.position
                        lens.hover = lens.cellAt(cur.x, cur.y)
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            ch.consume()
                            cur = ch.position
                            val h = lens.cellAt(cur.x, cur.y)
                            if (h != lens.hover) {
                                lens.hover = h
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            if (!ch.pressed) break
                        }
                        val h = lens.cellAt(cur.x, cur.y)
                        if (h >= 0) openCell(h) else lens.close()
                    }
                }
            ) {
                @Suppress("UNUSED_VARIABLE")
                val redraw = sheets.decodeVer + lens.tick // gambar ulang saat lembar / thumbnail tajam siap
                val hov = lens.hover
                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    nc.drawRect(0f, 0f, size.width, size.height, dimPaint)
                    val n = lens.n
                    val cs = lens.cell
                    val pad = lens.pad
                    val cellsArr = lens.cells
                    tmpRect.set(lens.left, lens.top, lens.left + lens.size, lens.top + lens.size)
                    nc.drawRoundRect(tmpRect, lensRadius, lensRadius, lensBg)
                    val bucket = ThumbCache.bucketFor(cs.roundToInt())
                    for (i in 0 until n) {
                        for (j in 0 until n) {
                            val ci = cellsArr.getOrElse(i * n + j) { -1 }
                            val x = lens.left + pad + j * cs
                            val y = lens.top + pad + i * cs
                            dst.set(x + lensGap, y + lensGap, x + cs - lensGap, y + cs - lensGap)
                            if (ci < 0) {
                                nc.drawRect(dst, lensBlank)
                                continue
                            }
                            val key = (cells.getOrNull(ci) as? TileCell)?.m?.key
                            val hi = if (key != null) ThumbCache.exact(key, bucket) ?: ThumbCache.near(key, bucket) else null
                            if (hi != null) {
                                val sq = minOf(hi.width, hi.height)
                                val sx = (hi.width - sq) / 2
                                val sy = (hi.height - sq) / 2
                                src.set(sx, sy, sx + sq, sy + sq)
                                nc.drawBitmap(hi, src, dst, bmpPaint)
                            } else {
                                // cadangan: thumbnail mini dari lembar (buram) sampai yang tajam selesai dimuat
                                val slot = slots.getOrElse(ci) { -2 }
                                val sb = if (slot >= 0) sheets.sheet(slot / ThumbSheets.PER_SHEET, 0) else null
                                if (sb != null) {
                                    val cp = sb.width / ThumbSheets.PER_ROW
                                    val pos = slot % ThumbSheets.PER_SHEET
                                    val sx = (pos % ThumbSheets.PER_ROW) * cp
                                    val sy = (pos / ThumbSheets.PER_ROW) * cp
                                    src.set(sx, sy, sx + cp, sy + cp)
                                    nc.drawBitmap(sb, src, dst, bmpPaint)
                                } else {
                                    nc.drawRect(dst, lensBlank)
                                }
                            }
                        }
                    }
                    // garis tipis di batas hari (tidak ada pembatas tanggal di kaca pembesar)
                    fun rowDay(i: Int): Int {
                        for (j in 0 until n) {
                            val ci = cellsArr.getOrElse(i * n + j) { -1 }
                            if (ci >= 0) return days.dayOfCell.getOrElse(ci) { -1 }
                        }
                        return -1
                    }
                    for (i in 1 until n) {
                        val d1 = rowDay(i - 1)
                        val d2 = rowDay(i)
                        if (d1 >= 0 && d2 >= 0 && d1 != d2) {
                            val y = lens.top + pad + i * cs
                            nc.drawLine(lens.left + pad, y, lens.left + lens.size - pad, y, sepPaint)
                        }
                    }
                    nc.drawRoundRect(tmpRect, lensRadius, lensRadius, lensFrame)
                    // border foto yang akan terpilih
                    if (hov >= 0) {
                        val hx = lens.left + pad + (hov % n) * cs
                        val hy = lens.top + pad + (hov / n) * cs
                        nc.drawRect(hx + lensGap, hy + lensGap, hx + cs - lensGap, hy + cs - lensGap, hoverOuter)
                        nc.drawRect(hx + lensGap, hy + lensGap, hx + cs - lensGap, hy + cs - lensGap, hoverPaint)
                    }
                }
            }
            Column(
                Modifier.align(Alignment.TopCenter).padding(top = 16.dp)
                    .background(Color(0xCC202020), RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Pilih foto yang dituju", color = Color.White, style = MaterialTheme.typography.titleSmall)
                Text(
                    "Ketuk fotonya, atau sentuh lalu geser jempol dan lepas",
                    color = Color(0xFFBDBDBD), style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

/** Slider cepat di kanan untuk grid rapat (mirip FastScroller, tapi berbasis posisi scroll piksel). */
@Composable
private fun BoxScope.CoarseScroller(
    canScroll: Boolean,
    frac: () -> Float,
    label: (Float) -> String,
    scrolling: Boolean,
    onSeek: (Float) -> Unit,
    onSeekStart: () -> Unit
) {
    if (!canScroll) return
    // pointerInput(Unit) hidup lama: tanpa ini onSeek memegang tata letak (jumlah kolom) lama setelah cubit zoom
    val onSeekNow by rememberUpdatedState(onSeek)
    val onSeekStartNow by rememberUpdatedState(onSeekStart)
    var dragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableFloatStateOf(0f) }
    var showLabel by remember { mutableStateOf(false) }
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) showLabel = true else { delay(900); showLabel = false }
    }
    val f = if (dragging) dragFrac else frac()
    val text = if (showLabel) label(f) else ""
    val thumbH = 56.dp
    BoxWithConstraints(
        Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(26.dp)
            .pointerInput(Unit) {
                val thumbPx = thumbH.toPx()
                fun fracAt(y: Float) = ((y - thumbPx / 2) / (size.height - thumbPx).coerceAtLeast(1f)).coerceIn(0f, 1f)
                detectVerticalDragGestures(
                    onDragStart = { o ->
                        dragging = true
                        onSeekStartNow()
                        dragFrac = fracAt(o.y)
                        onSeekNow(dragFrac)
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        dragFrac = fracAt(change.position.y)
                        onSeekNow(dragFrac)
                    }
                )
            }
    ) {
        val y = (maxHeight - thumbH) * f
        if (showLabel && text.isNotEmpty()) {
            Text(
                text,
                Modifier.align(Alignment.TopEnd)
                    .wrapContentWidth(Alignment.End, unbounded = true)
                    .offset(x = (-30).dp, y = y + thumbH / 2 - 14.dp)
                    .background(Color(0xFF303030), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge, color = Color.White, maxLines = 1
            )
        }
        Box(
            Modifier.align(Alignment.TopEnd).offset(y = y).padding(end = 3.dp)
                .width(if (dragging) 10.dp else 6.dp).height(thumbH)
                .alpha(if (showLabel) 0.95f else 0.45f)
                .background(if (dragging) Color(0xFF2196F3) else Color(0xFFBDBDBD), RoundedCornerShape(5.dp))
        )
    }
}
