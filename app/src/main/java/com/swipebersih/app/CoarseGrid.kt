package com.swipebersih.app

import android.graphics.Paint
import android.graphics.Rect as IRect
import android.graphics.RectF
import android.graphics.Typeface
import android.widget.Toast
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
import kotlinx.coroutines.Job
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
    private val map = WeakHashMap<LazyGridState, Int>()
    fun peek(s: LazyGridState): Int? = map[s]
    fun put(s: LazyGridState, i: Int) { map[s] = i }
    fun take(s: LazyGridState): Int? = map.remove(s)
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

    fun yOfCell(i: Int): Float {
        if (rows == 0) return 0f
        var lo = 0
        var hi = rows - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (rowFirst[mid] <= i) lo = mid else hi = mid - 1
        }
        return rowTop[lo]
    }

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

/**
 * Grid rapat (lebih dari OpenCols kolom): satu Canvas, tanpa node per tile. Thumbnail diambil langsung
 * dari lembar thumbnail mini ([ThumbSheets]). Scroll, fling, cubit zoom, ketuk, tahan dan seret-pilih
 * dihitung sendiri dari posisi sentuhan.
 */
@Composable
internal fun CoarseGrid(
    cells: List<Cell>,
    cols: Int,
    colsF: MutableFloatState,
    gridState: LazyGridState,
    selection: SelectionState,
    widthPx: Float,
    heightPx: Float,
    onMarquee: (Rect?) -> Unit,
    blink: () -> Unit,
    days: DayGroups,
    focus: FocusZoom,
    onFocusBegin: (Int, Float) -> Unit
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
        val fi = if (focus.active) focus.index else -1
        if (fi in cells.indices) {
            // fokus-zoom: tile yang ditahan tetap di layar dan pelan-pelan meluncur ke tengah
            val want = focus.fromY + ((heightPx - layout.ts) / 2f - focus.fromY) * focus.progress
            scroll = (layout.yOfCell(fi) - want).coerceIn(0f, maxScroll(layout))
        } else {
            val anchor = if (old == null) {
                GridAnchors.peek(gridState) ?: Snapshot.withoutReadObservation { gridState.firstVisibleItemIndex }
            } else {
                old.cellAtY(Snapshot.withoutReadObservation { scroll })
            }
            scroll = layout.yOfCell(anchor.coerceIn(0, (cells.size - 1).coerceAtLeast(0))).coerceIn(0f, maxScroll(layout))
        }
        holder[0] = layout
    }
    LaunchedEffect(layout) {
        snapshotFlow { layout.cellAtY(scroll) }.collect { GridAnchors.put(gridState, it) }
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

    val slots = remember(cells, ThumbSheets.indexVer) {
        IntArray(cells.size) { i -> (cells[i] as? TileCell)?.let { ThumbSheets.slotOf(it.m) } ?: -2 }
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
    val focusPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF64B5F6.toInt() } }
    val focusOuterPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xCCFFFFFF.toInt() } }
    val tmpRect = remember { RectF() }
    val minStroke = with(density) { 1.5.dp.toPx() }
    val maxStroke = with(density) { 4.dp.toPx() }
    val selPaint = remember { Paint().apply { color = 0x66FFFFFF } }
    val src = remember { IRect() }
    val dst = remember { RectF() }
    val padX = with(density) { 12.dp.toPx() }

    fun keyOf(idx: Int): String? = (cells.getOrNull(idx) as? TileCell)?.m?.key

    fun toggleDay(d: Int) {
        val now = selectedNow
        val ks = days.keysOf(d)
        selection.keys = if (days.state(d, now) == 2) now - ks.toSet() else now + ks
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier.fillMaxSize()
                // cubit dua jari: ubah jumlah kolom
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        focus.cancel()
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
                // tahan 1 detik (tidak sedang select): tandai tile itu, grid zoom sendiri ke OpenCols kolom
                .pointerInput(selecting) {
                    if (selecting) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val slop = viewConfiguration.touchSlop
                        // tata letak terbaru (kolom berubah saat fokus-zoom, handler ini tidak boleh ikut dimulai ulang)
                        val lay = holder[0] ?: layout
                        val idx = lay.tileAt(down.position.x, down.position.y + scroll)
                        var out = 0
                        val res = withTimeoutOrNull(1000L) {
                            while (out == 0) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                if (ev.changes.count { it.pressed } > 1) {
                                    out = 3
                                } else {
                                    val ch = ev.changes.firstOrNull { it.id == down.id }
                                    if (ch == null || !ch.pressed) out = 1
                                    else if ((ch.position - down.position).getDistance() > slop) out = 2
                                }
                            }
                            out
                        }
                        if (res == null && idx >= 0) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onFocusBegin(idx, lay.yOfCell(idx) - scroll)
                            // sisa sentuhan dihabiskan di sini supaya jari yang masih menempel tidak ikut menggulir
                            do {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                ev.changes.forEach { it.consume() }
                            } while (ev.changes.any { it.pressed })
                        }
                    }
                }
                // mode select: seret kiri-kanan = kotak seleksi
                .pointerInput(selecting, layout, days) {
                    if (!selecting) return@pointerInput
                    val edge = 72.dp.toPx()
                    var anchorX = 0f
                    var startY = 0f
                    var curX = 0f
                    var curY = 0f
                    var scrolled = 0f
                    var selectMode = true
                    var base: Set<String> = emptySet()
                    var rectSet: Set<String> = emptySet()

                    fun recompute() {
                        val ay = startY - scrolled
                        val rect = Rect(minOf(anchorX, curX), minOf(ay, curY), maxOf(anchorX, curX), maxOf(ay, curY))
                        onMarquee(rect)
                        val top = rect.top + scroll
                        val bottom = rect.bottom + scroll
                        val hit = HashSet<String>()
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
                        val visKeys = HashSet<String>()
                        var vr = layout.rowAt(scroll)
                        while (vr < layout.rows && layout.rowTop[vr] < scroll + heightPx) {
                            for (c in 0 until layout.rowCount[vr].coerceAtLeast(0)) keyOf(layout.rowFirst[vr] + c)?.let { visKeys += it }
                            vr++
                        }
                        // tile di luar layar tetap seperti sebelumnya
                        rectSet = (rectSet - visKeys) + hit
                        selection.keys = if (selectMode) base + rectSet else base - rectSet
                    }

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
                        val dayA = if (layout.rows > 0 && down.position.y + scroll >= 0f &&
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

                        var started = false
                        var vertical = false
                        var job: Job? = null
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                vertical = true
                                if (started) { started = false; job?.cancel(); onMarquee(null) }
                            }
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!started && !vertical) {
                                val d = c.position - down.position
                                if (d.getDistance() > slop) {
                                    if (abs(d.x) > abs(d.y)) {
                                        started = true
                                        anchorX = down.position.x
                                        startY = down.position.y
                                        curX = down.position.x
                                        curY = down.position.y
                                        scrolled = 0f
                                        base = selectedNow
                                        rectSet = emptySet()
                                        val first = keyOf(layout.tileAt(down.position.x, down.position.y + scroll))
                                        selectMode = first == null || first !in base
                                        job = scope.launch {
                                            while (true) {
                                                delay(16)
                                                val h = size.height.toFloat()
                                                val dy = when {
                                                    curY < edge -> -(edge - curY) / edge * 28f
                                                    curY > h - edge -> (curY - (h - edge)) / edge * 28f
                                                    else -> 0f
                                                }
                                                if (dy != 0f) {
                                                    // dy > 0 = maju; ScrollableState memakai tanda sebaliknya
                                                    scrolled += -scrollState.scrollBy(-dy)
                                                    recompute()
                                                }
                                            }
                                        }
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    } else {
                                        vertical = true
                                    }
                                }
                            }
                            if (started) {
                                curX = c.position.x
                                curY = c.position.y
                                recompute()
                                c.consume()
                            }
                        } while (event.changes.any { it.pressed })
                        job?.cancel()
                        onMarquee(null)
                    }
                }
                // ketuk (tahan 1 detik ditangani di atas: fokus-zoom)
                .pointerInput(layout) {
                    var lastHintAt = 0L
                    detectTapGestures(
                        onTap = { p ->
                            if (selection.active) {
                                keyOf(layout.tileAt(p.x, p.y + scroll))?.let { selection.toggle(it) }
                            } else {
                                blink()
                                val now = System.currentTimeMillis()
                                if (now - lastHintAt > 2500L) {
                                    lastHintAt = now
                                    Toast.makeText(
                                        context,
                                        "Tahan 1 detik pada foto untuk zoom otomatis, atau cubit sampai $OpenCols kolom",
                                        Toast.LENGTH_SHORT
                                    ).show()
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
                val redraw = ThumbSheets.decodeVer // berubah saat lembar baru siap didekode
                val sel = selected
                val fKey = focus.key
                val fIdx = focus.index
                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    val l = layout
                    val ts = l.ts
                    val lod = ThumbSheets.lodFor(ts)
                    val firstRow = l.rowAt(sc)
                    // siapkan (dekode) lembar untuk baris di luar layar DULU, lalu gambar baris yang kelihatan.
                    // Urutan ini penting: lembar yang kelihatan jadi yang paling baru dipakai di cache,
                    // jadi tidak ikut terbuang saat lembar prefetch masuk (penyebab tile berkedip kosong).
                    fun prefetch(row: Int) {
                        if (row < 0 || row >= l.rows || l.rowCount[row] <= 0) return
                        val a = slots[l.rowFirst[row]]
                        val b = slots[l.rowFirst[row] + l.rowCount[row] - 1]
                        if (a >= 0) ThumbSheets.ensure(a / ThumbSheets.PER_SHEET, lod)
                        if (b >= 0) ThumbSheets.ensure(b / ThumbSheets.PER_SHEET, lod)
                    }
                    val lastVisible = l.rowAt(sc + size.height)
                    val ahead = l.rowAt(sc + size.height * 1.7f)
                    for (pr in lastVisible + 1..ahead) prefetch(pr)
                    val behind = l.rowAt((sc - size.height * 0.7f).coerceAtLeast(0f))
                    for (pr in behind until firstRow) prefetch(pr)
                    var r = firstRow
                    while (r < l.rows) {
                        val top = l.rowTop[r] - sc
                        if (top > size.height) break
                        val cnt = l.rowCount[r]
                        if (cnt < 0) {
                            val h = cells[l.rowFirst[r]] as? HeaderCell
                            if (h != null) {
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
                                val slot = slots[idx]
                                if (slot >= 0) {
                                    val bmp = ThumbSheets.sheet(slot / ThumbSheets.PER_SHEET, lod)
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
                                if (fKey != null && idx == fIdx && (cells[idx] as? TileCell)?.m?.key == fKey) {
                                    val sw = (ts * 0.22f).coerceIn(minStroke, maxStroke)
                                    focusPaint.strokeWidth = sw
                                    focusOuterPaint.strokeWidth = minStroke * 0.8f
                                    val out = sw / 2f
                                    nc.drawRect(x - out, top - out, x + ts + out, top + ts + out, focusOuterPaint)
                                    nc.drawRect(x + out, top + out, x + ts - out, top + ts - out, focusPaint)
                                }
                            }
                        }
                        r++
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

        if (ThumbSheets.progressDone < ThumbSheets.progressTotal) {
            Text(
                "Menyiapkan pratinjau ${ThumbSheets.progressDone}/${ThumbSheets.progressTotal}",
                Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)
                    .background(Color(0xCC202020), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelSmall, color = Color.White
            )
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
                        onSeekStart()
                        dragFrac = fracAt(o.y)
                        onSeek(dragFrac)
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        dragFrac = fracAt(change.position.y)
                        onSeek(dragFrac)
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
