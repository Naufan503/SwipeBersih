package com.swipebersih.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.time.LocalDate
import kotlin.math.roundToInt

/** Batas zoom-out grid (jumlah kolom). Naikkan jika ingin lebih rapat. */
const val MaxCols = 40

private sealed interface Cell
private data class HeaderCell(val label: String, val id: String) : Cell
private data class TileCell(val m: Media) : Cell

private fun buildCells(items: List<Media>, headers: Boolean): List<Cell> {
    if (!headers) return items.map { TileCell(it) }
    val out = ArrayList<Cell>(items.size + 64)
    var last: LocalDate? = null
    for (m in items) {
        val d = localDate(m.date)
        if (d != last) {
            out += HeaderCell(dayHeader(d), d.toString())
            last = d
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

/**
 * Grid galeri. Cubit dua jari untuk mengubah jumlah kolom (1..MaxCols).
 * Kolom > 1: kotak, thumbnail kecil dari cache sistem. Kolom = 1: satu foto per baris, rasio asli.
 */
@Composable
fun MediaGrid(
    items: List<Media>,
    headers: Boolean,
    showSize: Boolean,
    colsF: MutableFloatState,
    onOpen: (Media) -> Unit,
    modifier: Modifier = Modifier
) {
    val cells = remember(items, headers) { buildCells(items, headers) }
    val cols = colsF.floatValue.roundToInt().coerceIn(1, MaxCols)
    val state = rememberLazyGridState()
    val density = LocalDensity.current

    BoxWithConstraints(modifier) {
        val gap = if (cols > 12) 1.dp else 2.dp
        val tilePx = with(density) { ((maxWidth - gap * (cols - 1)) / cols).roundToPx() }.coerceAtLeast(1)
        LazyVerticalGrid(
            columns = GridCells.Fixed(cols),
            state = state,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            modifier = Modifier.fillMaxSize().pointerInput(Unit) {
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
                    if (cols == 1) {
                        val r = if (m.ratio > 0f) m.ratio else 1.5f
                        Box(Modifier.fillMaxWidth().aspectRatio(r).clickable { onOpen(m) }) {
                            AsyncImage(m.uri, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            if (m.isVideo) TileBadge(durationText(m.durationMs), Modifier.align(Alignment.BottomEnd))
                            if (showSize) TileBadge(sizeText(m.size), Modifier.align(Alignment.BottomStart))
                        }
                    } else {
                        Box(Modifier.aspectRatio(1f).clickable { onOpen(m) }) {
                            Thumb(m, tilePx, Modifier.fillMaxSize())
                            if (cols <= 10) {
                                if (m.isVideo) TileBadge(durationText(m.durationMs), Modifier.align(Alignment.BottomEnd))
                                if (showSize) TileBadge(sizeText(m.size), Modifier.align(Alignment.BottomStart))
                            }
                        }
                    }
                }
            }
        }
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

/** Tab Foto dan Video: semua media satu jenis, dipisah per hari. */
@Composable
fun MediaTab(
    title: String,
    items: List<Media>,
    colsF: MutableFloatState,
    onOpen: (Media) -> Unit,
    onSwipe: () -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        ScreenBar(title, "${items.size} • ${sizeText(items.sumOf { it.size })}") { SwipeButton(onSwipe) }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) { Text("Tidak ada media") }
        } else {
            MediaGrid(items, headers = true, showSize = false, colsF = colsF, onOpen = onOpen,
                modifier = Modifier.weight(1f).fillMaxWidth())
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

@Composable
fun AlbumList(
    albums: List<AlbumInfo>,
    clipboard: Clip?,
    onOpen: (String) -> Unit,
    onPaste: (String) -> Unit,
    onCancelClip: () -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        ScreenBar("Album", "${albums.size} album")
        if (clipboard != null) ClipBanner(clipboard, onCancelClip)
        LazyVerticalGrid(
            GridCells.Fixed(2), Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(albums, key = { it.name }) { a ->
                Column(Modifier.clickable { onOpen(a.name) }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))) {
                        Thumb(a.cover, 384, Modifier.fillMaxSize())
                        if (clipboard != null) {
                            IconButton(
                                onClick = { onPaste(a.name) },
                                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                                    .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                            ) { Icon(Icons.Default.ContentPaste, "Tempel di sini") }
                        }
                    }
                    Text(a.name, Modifier.padding(top = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall)
                    Text("${a.count} • ${sizeText(a.size)}", style = MaterialTheme.typography.bodySmall)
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
    onPaste: () -> Unit
) {
    var sort by remember { mutableStateOf(runCatching { Sort.valueOf(store.albumSort) }.getOrDefault(Sort.NEWEST)) }
    var separators by remember { mutableStateOf(store.albumSeparators) }
    var menu by remember { mutableStateOf(false) }
    val sorted = remember(items, sort) { items.sortedFor(sort) }
    val dateSort = sort == Sort.NEWEST || sort == Sort.OLDEST
    val bySize = sort == Sort.LARGEST || sort == Sort.SMALLEST

    Column(Modifier.fillMaxSize()) {
        ScreenBar(name, "${items.size} • ${sizeText(items.sumOf { it.size })}", onBack) {
            if (clipboard != null) {
                IconButton(onClick = onPaste) { Icon(Icons.Default.ContentPaste, "Tempel di sini") }
            }
            SwipeButton(onSwipe)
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
            modifier = Modifier.weight(1f).fillMaxWidth()
        )
    }
}
