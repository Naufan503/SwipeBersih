package com.swipebersih.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.CoroutineScope
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import java.time.LocalDate
import kotlin.math.roundToInt

/** Batas zoom-out grid (jumlah kolom). Naikkan jika ingin lebih rapat. */
const val MaxCols = 40

/** Sampai sebanyak ini kolom, ketuk media = buka. Di atasnya ketukan dipakai untuk zoom bertahap. */
const val OpenCols = 8

/** Langkah double tap: makin sedikit kolom, makin kecil lompatannya (40, 35, 30, 26, 23, 20, 17, 15 ... 8). */
private fun nextCols(c: Int): Int = (c - maxOf(1, (c * 0.13f).roundToInt())).coerceAtLeast(OpenCols)

private sealed interface Cell
private data class HeaderCell(val label: String, val id: String) : Cell
private data class TileCell(val m: Media) : Cell

private fun buildCells(items: List<Media>, headers: Boolean, withFolder: Boolean = false): List<Cell> {
    if (!headers) return items.map { TileCell(it) }
    val out = ArrayList<Cell>(items.size + 64)
    var lastId: String? = null
    for (m in items) {
        val d = localDate(m.date)
        val id = if (withFolder) d.toString() + "|" + m.folder else d.toString()
        if (id != lastId) {
            out += HeaderCell(dayHeader(d) + if (withFolder) " • " + m.folder else "", id)
            lastId = id
        }
        out += TileCell(m)
    }
    return out
}

@Composable
private fun TileBadge(text: String, modifier: Modifier) {
    Text(
        text, modifier = modifier.padding(2.dp)
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp),
        style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1
    )
}

/** Status mode select satu layar galeri. */
class SelectionState {
    var active by mutableStateOf(false)
    var keys by mutableStateOf<Set<String>>(emptySet())
    fun exit() { active = false; keys = emptySet() }
    fun start(key: String? = null) { active = true; if (key != null) keys = keys + key }
    fun toggle(key: String) { keys = if (key in keys) keys - key else keys + key }
}

private val SelectBlue = Color(0xFF2196F3)

/**
 * Grid galeri. Cubit dua jari untuk mengubah jumlah kolom (1..MaxCols).
 * Thumbnail selalu diminta sebesar kotaknya di layar. Mode select: ketuk = pilih, geser atas-bawah = scroll,
 * geser kiri-kanan = drag selection (mulai dari item belum terpilih = memilih, dari item terpilih = melepas).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaGrid(
    items: List<Media>,
    headers: Boolean,
    showSize: Boolean,
    colsF: MutableFloatState,
    onOpen: (Media) -> Unit,
    selection: SelectionState,
    modifier: Modifier = Modifier,
    favs: Set<String> = emptySet(),
    headerFolder: Boolean = false,
    state: LazyGridState = rememberLazyGridState()
) {
    val cells = remember(items, headers, headerFolder) { buildCells(items, headers, headerFolder) }
    val cols = colsF.floatValue.roundToInt().coerceIn(1, MaxCols)
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val coarse = cols > OpenCols
    val selecting = selection.active
    val selected = selection.keys
    val selectedNow by rememberUpdatedState(selected)
    var marquee by remember { mutableStateOf<Rect?>(null) }

    BoxWithConstraints(modifier) {
        val gap = if (cols > 12) 1.dp else 2.dp
        val tilePx = with(density) { ((maxWidth - gap * (cols - 1)) / cols).roundToPx() }.coerceAtLeast(1)
        LazyVerticalGrid(
            columns = GridCells.Fixed(cols),
            state = state,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            modifier = Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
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
                .pointerInput(selecting) {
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

                    fun tileAt(x: Float, y: Float): String? {
                        for (info in state.layoutInfo.visibleItemsInfo) {
                            val k = info.key as? String ?: continue
                            if (!k.startsWith("content:")) continue
                            val l = info.offset.x
                            val t = info.offset.y
                            if (x >= l && x < l + info.size.width && y >= t && y < t + info.size.height) return k
                        }
                        return null
                    }

                    fun recompute() {
                        val ay = startY - scrolled
                        val rect = Rect(minOf(anchorX, curX), minOf(ay, curY), maxOf(anchorX, curX), maxOf(ay, curY))
                        marquee = rect
                        val hit = HashSet<String>()
                        val visKeys = HashSet<String>()
                        for (info in state.layoutInfo.visibleItemsInfo) {
                            val k = info.key as? String ?: continue
                            if (!k.startsWith("content:")) continue
                            visKeys += k
                            val l = info.offset.x.toFloat()
                            val t = info.offset.y.toFloat()
                            if (l + info.size.width > rect.left && l < rect.right &&
                                t + info.size.height > rect.top && t < rect.bottom
                            ) hit += k
                        }
                        // item di luar layar tetap seperti sebelumnya
                        rectSet = (rectSet - visKeys) + hit
                        selection.keys = if (selectMode) base + rectSet else base - rectSet
                    }

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val slop = viewConfiguration.touchSlop
                        var started = false
                        var vertical = false
                        var job: Job? = null
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                vertical = true
                                if (started) { started = false; job?.cancel(); marquee = null }
                            }
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!started && !vertical) {
                                val d = c.position - down.position
                                if (d.getDistance() > slop) {
                                    if (abs(d.x) > abs(d.y)) {
                                        started = true
                                        anchorX = down.position.x
                                        startY = down.position.y
                                        scrolled = 0f
                                        base = selectedNow
                                        rectSet = emptySet()
                                        val first = tileAt(down.position.x, down.position.y)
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
                                                    scrolled += state.scrollBy(dy)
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
                        marquee = null
                    }
                }
                .pointerInput(coarse) {
                    if (!coarse) return@pointerInput
                    var lastTapAt = 0L
                    var burst = 0
                    var hintJob: Job? = null
                    var lastHintAt = 0L

                    fun keyAt(p: Offset): String? {
                        for (info in state.layoutInfo.visibleItemsInfo) {
                            val k = info.key as? String ?: continue
                            if (!k.startsWith("content:")) continue
                            val l = info.offset.x
                            val t = info.offset.y
                            if (p.x >= l && p.x < l + info.size.width && p.y >= t && p.y < t + info.size.height) return k
                        }
                        return null
                    }

                    // Kurangi kolom, lalu atur scroll supaya bagian yang tadi di bawah jari tetap di bawah jari
                    fun zoomTo(newCols: Int, at: Offset) {
                        val oldCols = colsF.floatValue.roundToInt()
                        if (newCols >= oldCols) return
                        var best: LazyGridItemInfo? = null
                        var bestD = Float.MAX_VALUE
                        for (info in state.layoutInfo.visibleItemsInfo) {
                            val l = info.offset.x.toFloat()
                            val t = info.offset.y.toFloat()
                            val dx = maxOf(l - at.x, 0f, at.x - (l + info.size.width))
                            val dy = maxOf(t - at.y, 0f, at.y - (t + info.size.height))
                            val d = dx * dx + dy * dy
                            if (d < bestD) { bestD = d; best = info }
                        }
                        colsF.floatValue = newCols.toFloat()
                        val a = best ?: return
                        val fy = ((at.y - a.offset.y) / a.size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                        val isTile = (a.key as? String)?.startsWith("content:") == true
                        val gapPx = (if (newCols > 12) 1.dp else 2.dp).toPx()
                        val newH = if (isTile) (size.width - gapPx * (newCols - 1)) / newCols else a.size.height.toFloat()
                        val top = at.y - fy * newH
                        state.requestScrollToItem(a.index, (-top).roundToInt())
                    }

                    detectTapGestures(
                        onLongPress = { p ->
                            if (!selection.active) {
                                keyAt(p)?.let {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selection.start(it)
                                }
                            }
                        },
                        onTap = { p ->
                            if (selection.active) {
                                keyAt(p)?.let { selection.toggle(it) }
                            } else {
                                val now = System.currentTimeMillis()
                                // ketukan beruntun (jeda < 350 ms) dihitung satu rangkaian
                                if (now - lastTapAt > 350L) burst = 0
                                lastTapAt = now
                                burst++
                                hintJob?.cancel()
                                if (burst == 2) {
                                    zoomTo(nextCols(colsF.floatValue.roundToInt()), p)
                                } else if (burst == 4) {
                                    zoomTo(OpenCols, p)
                                } else if (burst == 1) {
                                    // ketukan tunggal: beri petunjuk (dibatasi supaya tidak menumpuk)
                                    hintJob = scope.launch {
                                        delay(400)
                                        if (System.currentTimeMillis() - lastHintAt > 3000L) {
                                            lastHintAt = System.currentTimeMillis()
                                            Toast.makeText(
                                                context,
                                                "Ketuk dua kali untuk memperbesar. Ketuk 4x cepat = langsung $OpenCols kolom. Media bisa dibuka di $OpenCols kolom atau kurang.",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }
                                }
                            }
                        }
                    )
                }
        ) {
            items(
                cells,
                key = { c -> if (c is HeaderCell) "h" + c.id else (c as TileCell).m.key },
                span = { c -> if (c is HeaderCell) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { c -> if (c is HeaderCell) 0 else 1 }
            ) { c ->
                if (c is HeaderCell) {
                    Text(
                        c.label,
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold
                    )
                } else if (c is TileCell) {
                    val m = c.m
                    val sel = m.key in selected
                    val frame = if (cols == 1) {
                        Modifier.fillMaxWidth().aspectRatio(if (m.ratio > 0f) m.ratio else 1.5f)
                    } else {
                        Modifier.aspectRatio(1f)
                    }
                    Box(
                        // di atas OpenCols kolom: tidak ada penangkap ketukan per tile, diganti satu untuk seluruh grid
                        if (coarse) frame else frame.combinedClickable(
                            onClick = { if (selection.active) selection.toggle(m.key) else onOpen(m) },
                            onLongClick = {
                                if (!selection.active) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selection.start(m.key)
                                }
                            }
                        )
                    ) {
                        if (cols == 1) {
                            val hPx = (tilePx / (if (m.ratio > 0f) m.ratio else 1.5f)).roundToInt().coerceAtLeast(1)
                            Thumb(m, tilePx, Modifier.fillMaxSize(), heightPx = hPx)
                        } else {
                            Thumb(m, tilePx, Modifier.fillMaxSize(), loadDelayMs = if (cols > 12) 140L else 50L)
                        }
                        if (cols <= 10) {
                            if (m.isVideo) TileBadge(durationText(m.durationMs), Modifier.align(Alignment.BottomEnd))
                            if (showSize) TileBadge(sizeText(m.size), Modifier.align(Alignment.BottomStart))
                        }
                        if (m.key in favs && cols <= 12) {
                            Icon(
                                Icons.Default.Star, null,
                                Modifier.align(Alignment.TopEnd).padding(3.dp).size(if (cols > 6) 12.dp else 18.dp),
                                tint = Color(0xFFFFC107)
                            )
                        }
                        if (sel) {
                            val bw = if (cols > 12) 1.5.dp else 3.dp
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)).border(bw, Color.White))
                            if (cols <= 12) {
                                Icon(
                                    Icons.Default.CheckCircle, null,
                                    Modifier.align(Alignment.TopStart).padding(4.dp).size(if (cols > 6) 14.dp else 22.dp),
                                    tint = Color.White
                                )
                            }
                        }
                    }
                }
            }
        }
        FastScroller(state, cells, scope)
        marquee?.let { r ->
            Canvas(Modifier.fillMaxSize()) {
                drawRect(SelectBlue.copy(alpha = 0.22f), r.topLeft, Size(r.width, r.height))
                drawRect(SelectBlue, r.topLeft, Size(r.width, r.height), style = Stroke(2.dp.toPx()))
            }
        }
    }
}

/** Slider di kanan (seperti scrollbar Windows / Google Foto) dengan label tanggal saat bergulir. */
@Composable
private fun BoxScope.FastScroller(state: LazyGridState, cells: List<Cell>, scope: CoroutineScope) {
    val total = cells.size
    val canScroll = state.canScrollForward || state.canScrollBackward
    if (total < 2 || !canScroll) return
    var dragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableFloatStateOf(0f) }
    var showLabel by remember { mutableStateOf(false) }
    val scrolling = state.isScrollInProgress
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) showLabel = true else { delay(900); showLabel = false }
    }
    val frac = if (dragging) dragFrac else (state.firstVisibleItemIndex.toFloat() / (total - 1)).coerceIn(0f, 1f)
    val idx = if (dragging) (dragFrac * (total - 1)).roundToInt() else state.firstVisibleItemIndex
    val label = remember(idx, cells) {
        var i = idx.coerceIn(0, total - 1)
        var m: Media? = null
        while (i < total && m == null) { m = (cells[i] as? TileCell)?.m; i++ }
        if (m == null) { i = idx.coerceIn(0, total - 1); while (i >= 0 && m == null) { m = (cells[i] as? TileCell)?.m; i-- } }
        m?.let { dateText(it.date) } ?: ""
    }
    val thumbH = 56.dp
    BoxWithConstraints(
        Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(26.dp)
            .pointerInput(total) {
                val thumbPx = thumbH.toPx()
                fun fracAt(y: Float) = ((y - thumbPx / 2) / (size.height - thumbPx).coerceAtLeast(1f)).coerceIn(0f, 1f)
                detectVerticalDragGestures(
                    onDragStart = { o ->
                        dragging = true
                        dragFrac = fracAt(o.y)
                        scope.launch { state.scrollToItem((dragFrac * (total - 1)).roundToInt()) }
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        dragFrac = fracAt(change.position.y)
                        scope.launch { state.scrollToItem((dragFrac * (total - 1)).roundToInt()) }
                    }
                )
            }
    ) {
        val y = (maxHeight - thumbH) * frac
        if (showLabel && label.isNotEmpty()) {
            Text(
                label,
                Modifier.align(Alignment.TopEnd)
                    // lebar slider hanya 26dp: tanpa unbounded, teks tanggal terpotong
                    .wrapContentWidth(Alignment.End, unbounded = true)
                    .offset(x = (-30).dp, y = y + thumbH / 2 - 14.dp)
                    .background(Color(0xFF303030), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge, color = Color.White, maxLines = 1
            )
        }
        Box(
            Modifier.align(Alignment.TopEnd).offset(y = y).padding(end = 3.dp).width(if (dragging) 10.dp else 6.dp).height(thumbH)
                .alpha(if (showLabel) 0.95f else 0.45f)
                .background(if (dragging) SelectBlue else Color(0xFFBDBDBD), RoundedCornerShape(5.dp))
        )
    }
}

@Composable
fun SwipeButton(onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(Icons.Default.SwapHoriz, null, Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text("Swipe")
    }
}

/** Tombol Select: ketuk = masuk / keluar mode select, tahan = pilih semua. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SelectButton(selection: SelectionState, items: List<Media>) {
    val haptic = LocalHapticFeedback.current
    Box(
        Modifier.size(48.dp).clip(CircleShape).combinedClickable(
            onClick = { if (selection.active) selection.exit() else selection.start() },
            onLongClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                selection.active = true
                selection.keys = items.mapTo(HashSet()) { it.key }
            }
        ),
        Alignment.Center
    ) {
        Icon(
            Icons.Default.Checklist, "Select",
            tint = if (selection.active) SelectBlue else LocalContentColor.current
        )
    }
}

/** Aksi untuk item terpilih: salin, potong, erase. */
@Composable
fun SelectionActions(
    selection: SelectionState,
    items: List<Media>,
    onErase: (List<Media>) -> Unit,
    onClip: (List<Media>, Boolean) -> Unit,
    favs: Set<String> = emptySet(),
    onFav: ((List<Media>) -> Unit)? = null
) {
    val chosen = remember(items, selection.keys) { items.filter { it.key in selection.keys } }
    val none = chosen.isEmpty()
    if (onFav != null) {
        val allFav = !none && chosen.all { it.key in favs }
        IconButton(onClick = { onFav(chosen); selection.exit() }, enabled = !none) {
            Icon(
                if (allFav) Icons.Default.Star else Icons.Default.StarBorder, "Favorit",
                tint = if (allFav) Color(0xFFFFC107) else LocalContentColor.current
            )
        }
    }
    IconButton(onClick = { onClip(chosen, false); selection.exit() }, enabled = !none) {
        Icon(Icons.Default.ContentCopy, "Salin")
    }
    IconButton(onClick = { onClip(chosen, true); selection.exit() }, enabled = !none) {
        Icon(Icons.Default.ContentCut, "Potong")
    }
    IconButton(onClick = { onErase(chosen); selection.exit() }, enabled = !none) {
        Icon(Icons.Default.Delete, "Erase", tint = if (none) LocalContentColor.current.copy(alpha = 0.38f) else EraseColor)
    }
}

@Composable
fun ScreenBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(
        Modifier.fillMaxWidth().padding(start = if (onBack == null) 16.dp else 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Kembali") }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        actions()
    }
}

@Composable
fun SelectionPrune(selection: SelectionState, items: List<Media>) {
    LaunchedEffect(items) {
        if (selection.keys.isNotEmpty()) {
            val alive = items.mapTo(HashSet()) { it.key }
            val kept = selection.keys.filterTo(HashSet()) { it in alive }
            if (kept.size != selection.keys.size) selection.keys = kept
        }
    }
    BackHandler(enabled = selection.active) { selection.exit() }
}

/** Tab Foto dan Video: semua media satu jenis, dipisah per hari. */
@Composable
fun MediaTab(
    title: String,
    items: List<Media>,
    colsF: MutableFloatState,
    onOpen: (Media) -> Unit,
    onSwipe: () -> Unit,
    onErase: (List<Media>) -> Unit,
    onClip: (List<Media>, Boolean) -> Unit,
    favs: Set<String>,
    onFav: (List<Media>) -> Unit,
    gridState: LazyGridState = rememberLazyGridState()
) {
    val selection = remember { SelectionState() }
    SelectionPrune(selection, items)
    Column(Modifier.fillMaxSize()) {
        ScreenBar(
            if (selection.active) "${selection.keys.size} dipilih" else title,
            "${items.size} • ${sizeText(items.sumOf { it.size })}"
        ) {
            if (selection.active) SelectionActions(selection, items, onErase, onClip, favs, onFav) else SwipeButton(onSwipe)
            SelectButton(selection, items)
        }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) { Text("Tidak ada media") }
        } else {
            MediaGrid(items, headers = true, showSize = false, colsF = colsF, onOpen = onOpen, selection = selection,
                modifier = Modifier.weight(1f).fillMaxWidth(), favs = favs, state = gridState)
        }
    }
}

data class AlbumInfo(val name: String, val cover: Media, val count: Int, val size: Long)

@Composable
private fun ClipBanner(clipboard: Clip, onCancel: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Color(0xFF263238)).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val what = if (clipboard.cut) "Pindah" else "Salin"
        Text("$what ${clipboard.items.size} file. Ketuk ikon tempel di album tujuan.",
            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onCancel) { Text("Batal") }
    }
}

enum class AlbumSort(val label: String) {
    NEWEST("Terbaru"), NAME("Nama"), LARGEST("Ukuran: terbesar"), SMALLEST("Ukuran: terkecil")
}

const val MaxAlbumCols = 8

@Composable
fun AlbumList(
    albums: List<AlbumInfo>,
    clipboard: Clip?,
    colsF: MutableFloatState,
    sort: AlbumSort,
    onSort: (AlbumSort) -> Unit,
    onOpen: (String) -> Unit,
    onPaste: (String) -> Unit,
    onCancelClip: () -> Unit,
    title: String = "Album",
    barActions: @Composable RowScope.() -> Unit = {},
    gridState: LazyGridState = rememberLazyGridState()
) {
    val cols = colsF.floatValue.roundToInt().coerceIn(1, MaxAlbumCols)
    var menu by remember { mutableStateOf(false) }
    val sorted = remember(albums, sort) {
        when (sort) {
            AlbumSort.NEWEST -> albums.sortedByDescending { it.cover.date }
            AlbumSort.NAME -> albums.sortedBy { it.name.lowercase() }
            AlbumSort.LARGEST -> albums.sortedByDescending { it.size }
            AlbumSort.SMALLEST -> albums.sortedBy { it.size }
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenBar(title, "${albums.size} album") {
            barActions()
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.Sort, "Urutan album") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    AlbumSort.entries.forEach { s ->
                        DropdownMenuItem(
                            text = { Text(s.label) },
                            leadingIcon = { if (s == sort) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                            onClick = { onSort(s); menu = false }
                        )
                    }
                }
            }
        }
        if (clipboard != null) ClipBanner(clipboard, onCancelClip)
        LazyVerticalGrid(
            GridCells.Fixed(cols),
            Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } >= 2) {
                            val zoom = event.calculateZoom()
                            if (zoom != 1f) colsF.floatValue = (colsF.floatValue / zoom).coerceIn(1f, MaxAlbumCols.toFloat())
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
            state = gridState,
            contentPadding = PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(sorted, key = { it.name }) { a ->
                Column(Modifier.clickable { onOpen(a.name) }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(if (cols > 4) 6.dp else 12.dp))) {
                        val px = with(LocalDensity.current) { (LocalConfiguration.current.screenWidthDp.dp / cols).roundToPx() }
                        Thumb(a.cover, px, Modifier.fillMaxSize())
                        if (clipboard != null && cols <= 4) {
                            IconButton(
                                onClick = { onPaste(a.name) },
                                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                                    .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                            ) { Icon(Icons.Default.ContentPaste, "Tempel di sini") }
                        }
                    }
                    if (cols <= 5) {
                        Text(a.name, Modifier.padding(top = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall)
                        Text("${a.count} • ${sizeText(a.size)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

/** Isi satu album: tanpa pembatas tanggal kecuali dinyalakan; urutan dan pembatas di menu kanan atas. */
@Composable
fun AlbumDetail(
    name: String,
    items: List<Media>,
    store: Store,
    colsF: MutableFloatState,
    clipboard: Clip?,
    onBack: () -> Unit,
    onOpen: (List<Media>, Media) -> Unit,
    onSwipe: () -> Unit,
    onPaste: () -> Unit,
    onErase: (List<Media>) -> Unit,
    onClip: (List<Media>, Boolean) -> Unit,
    favs: Set<String>,
    onFav: (List<Media>) -> Unit,
    gridState: LazyGridState = rememberLazyGridState()
) {
    val selection = remember { SelectionState() }
    SelectionPrune(selection, items)
    var sort by remember { mutableStateOf(runCatching { Sort.valueOf(store.albumSort) }.getOrDefault(Sort.NEWEST)) }
    var separators by remember { mutableStateOf(store.albumSeparators) }
    var menu by remember { mutableStateOf(false) }
    val sorted = remember(items, sort) { items.sortedFor(sort) }
    val dateSort = sort == Sort.NEWEST || sort == Sort.OLDEST
    val bySize = sort == Sort.LARGEST || sort == Sort.SMALLEST

    Column(Modifier.fillMaxSize()) {
        ScreenBar(
            if (selection.active) "${selection.keys.size} dipilih" else name,
            "${items.size} • ${sizeText(items.sumOf { it.size })}", onBack
        ) {
            if (selection.active) {
                SelectionActions(selection, items, onErase, onClip, favs, onFav)
            } else {
                if (clipboard != null) {
                    IconButton(onClick = onPaste) { Icon(Icons.Default.ContentPaste, "Tempel di sini") }
                }
                SwipeButton(onSwipe)
            }
            SelectButton(selection, items)
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Urutan dan tampilan") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    Sort.entries.forEach { s ->
                        DropdownMenuItem(
                            text = { Text(s.label) },
                            leadingIcon = {
                                if (s == sort) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp))
                            },
                            onClick = { sort = s; store.albumSort = s.name; menu = false }
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(if (dateSort) "Pembatas tanggal" else "Pembatas tanggal (urut tanggal saja)") },
                        enabled = dateSort,
                        leadingIcon = { Checkbox(checked = separators, onCheckedChange = null, enabled = dateSort) },
                        onClick = { separators = !separators; store.albumSeparators = separators }
                    )
                }
            }
        }
        MediaGrid(
            sorted, headers = separators && dateSort, showSize = bySize, colsF = colsF,
            onOpen = { m -> onOpen(sorted, m) },
            selection = selection,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            favs = favs,
            state = gridState
        )
    }
}
