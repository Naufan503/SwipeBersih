package com.swipebersih.app

import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.ui.unit.Dp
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import java.time.LocalDate
import kotlin.math.roundToInt

/** Batas zoom-out grid (jumlah kolom). Naikkan jika ingin lebih rapat. */
const val MaxCols = 60

/**
 * Sampai sebanyak ini kolom dipakai grid biasa (LazyVerticalGrid). Di atasnya (grid rapat, mulai OpenCols + 1 = 7
 * kolom) tile digambar ringan dari thumbnail mini di satu Canvas (CoarseGrid.kt).
 */
const val OpenCols = 6

/** Sampai sebanyak ini kolom, ketuk media = langsung buka (juga di grid rapat 7-12 kolom). */
const val DirectOpenCols = 12

/**
 * Di atas [DirectOpenCols] kolom (mulai 13) ketuk satu foto memunculkan kaca pembesar (lihat CoarseGrid.kt),
 * lalu pilih fotonya. Ukuran kaca: [LensMinN] x [LensMinN] di 13 kolom, naik sampai [LensMaxN] x [LensMaxN] di MaxCols.
 */
const val LensMinN = 4
const val LensMaxN = 7

/**
 * Di atas sebanyak ini kolom, penanda foto terakhir dilihat berupa huruf X + lingkaran yang mengecil.
 * Sampai sebanyak ini kolom cukup border foto yang berkedip.
 */
const val MarkerXCols = 12

/**
 * Penanda foto terakhir yang dilihat di viewer. Viewer mengisi, grid yang baru tampil mengambilnya sekali
 * (take) lalu memutar penandanya. Sisa yang tidak diambil dibersihkan App setelah layar utama tampil.
 */
internal object LastViewed {
    private var latest: String? = null
    private var pending: String? = null
    fun report(key: String) { latest = key }
    /** Dipanggil saat viewer ditutup: foto terakhir yang tampil jadi penanda untuk grid berikutnya. */
    fun commit() { pending = latest ?: pending; latest = null } // tidak menimpa penanda yang sudah diisi mark() (tombol Locate)
    fun take(): String? { val k = pending; pending = null; return k }
    /** Tandai langsung media yang akan dikedipkan di grid berikutnya (tombol "cari media" di viewer). */
    fun mark(key: String?) { pending = key; latest = null }
    fun clear() { pending = null; latest = null }
}

/** Dinaikkan tiap viewer ditutup: grid yang tetap tampil di belakang viewer mengambil penanda foto terakhir. */
internal object ViewerEvents {
    var closed by mutableIntStateOf(0)
    /** Dinaikkan tiap viewer dibuka. */
    var opened by mutableIntStateOf(0)
    /** Foto di viewer sedang di-zoom. */
    var zoomed by mutableStateOf(false)
    /** Media yang sedang tampil di viewer (null = viewer tertutup): grid di belakang viewer menyusul posisinya lebih dulu. */
    var viewing by mutableStateOf<String?>(null)
}

internal sealed interface Cell
internal data class HeaderCell(val label: String, val id: String) : Cell
internal data class TileCell(val m: Media) : Cell
/** Beberapa media erase yang berdekatan, dilipat jadi satu tile (ketuk untuk membuka, ketuk dua kali untuk melipat lagi). */
internal data class GroupCell(val id: String, val members: List<Media>, val burst: Boolean = false) : Cell

internal class Grouped(val cells: List<Cell>, val groupOf: Map<String, String>)

/**
 * Media erase yang berurutan (tanpa pembatas tanggal di antaranya) dilipat jadi satu [GroupCell]. Satu media erase
 * sendirian tetap tile biasa. Kelompok di [expanded] (id = key media pertama) tetap terbuka; [Grouped.groupOf]
 * mencatat kelompok tiap media yang terbuka supaya bisa dilipat lagi.
 */
internal fun groupErased(cells: List<Cell>, erased: Set<String>, expanded: Set<String>): Grouped {
    val out = ArrayList<Cell>(cells.size)
    val groupOf = HashMap<String, String>()
    var run = ArrayList<Media>()
    fun flush() {
        if (run.isEmpty()) return
        if (run.size == 1) out += TileCell(run[0])
        else {
            val id = run[0].key
            if (id in expanded) run.forEach { out += TileCell(it); groupOf[it.key] = id }
            else out += GroupCell(id, run.toList())
        }
        run = ArrayList()
    }
    for (c in cells) {
        if (c is TileCell && c.m.key in erased) run.add(c.m) else { flush(); out += c }
    }
    flush()
    return Grouped(out, groupOf)
}

/**
 * Foto hasil burst kamera yang berurutan (tanpa pembatas tanggal di antaranya, bukan media erase) dilipat jadi satu
 * [GroupCell] ber-flag burst. Anggota diurutkan menurut waktu pengambilan; yang terakhir jadi sampul dan yang dibuka dulu.
 */
internal fun groupBursts(
    cells: List<Cell>, erased: Set<String>, collapse: Boolean = false, covers: MutableMap<String, String>? = null
): List<Cell> {
    val out = ArrayList<Cell>(cells.size)
    var i = 0
    while (i < cells.size) {
        val c = cells[i]
        if (c !is TileCell || c.m.key in erased) { out += c; i++; continue }
        var j = i
        while (j < cells.size) {
            val x = cells[j]
            if (x is TileCell && x.m.key !in erased) j++ else break
        }
        val seg = (i until j).map { (cells[it] as TileCell).m }
        var at = 0
        for (run in burstRuns(seg)) {
            while (at < run.first) { out += TileCell(seg[at]); at++ }
            val members = burstOrder(seg, run).map { seg[it] }
            // collapse (grid rapat): hanya foto sampul yang tampil sebagai tile biasa, anggota lain disembunyikan
            if (collapse && covers != null) { val cv = members.last().key; for (x in members) covers[x.key] = cv }
            out += if (collapse) TileCell(members.last()) else GroupCell("b:" + members.first().key, members, burst = true)
            at = run.last + 1
        }
        while (at < seg.size) { out += TileCell(seg[at]); at++ }
        i = j
    }
    return out
}

/** Opsi di menu titik tiga: foto burst di grid rapat (7 kolom ke atas) dikelompokkan atau terpecah. */
@Composable
internal fun BurstMenuItem(colsF: MutableFloatState, onDone: () -> Unit = {}) {
    if (colsF.floatValue.roundToInt() <= OpenCols) return
    val ctx = LocalContext.current
    val grouped = BurstPrefs.coarseGrouped(ctx)
    DropdownMenuItem(
        text = { Text("Kelompokkan foto burst") },
        leadingIcon = { Checkbox(checked = grouped, onCheckedChange = null) },
        onClick = { BurstPrefs.setCoarseGrouped(ctx, !grouped); onDone() }
    )
}

private val DefaultDateOf: (Media) -> Long = { it.date }

private fun buildCells(
    items: List<Media>, headers: Boolean, withFolder: Boolean = false, dateOf: (Media) -> Long = DefaultDateOf
): List<Cell> {
    if (!headers) return items.map { TileCell(it) }
    val out = ArrayList<Cell>(items.size + 64)
    var lastId: String? = null
    for (m in items) {
        val d = localDate(dateOf(m))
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

/**
 * Status mode select satu layar galeri. [limit] membatasi jumlah pilihan (mode pilih untuk app lain): limit 1 =
 * pilihan baru menggantikan yang lama; lebih dari itu = pilihan melebihi batas ditolak. [sticky] = mode select
 * tidak bisa dimatikan (exit() tidak berefek).
 */
class SelectionState {
    var active by mutableStateOf(false)
    private var stored by mutableStateOf<Set<String>>(emptySet())
    var limit: Int = Int.MAX_VALUE
    var sticky: Boolean = false
    var onOverLimit: (() -> Unit)? = null
    /** Media yang berstatus erase di layar ini (diisi grid). Dipakai aturan jenis pilihan di bawah. */
    var erasedKeys: Set<String> = emptySet()
    /**
     * Jenis pilihan ditentukan media pertama yang dipilih: true = media erase, false = media biasa, null = kosong.
     * Pilihan tidak bisa mencampur dua jenis itu.
     */
    val kindErased: Boolean? get() = stored.firstOrNull()?.let { it in erasedKeys }
    fun allows(key: String): Boolean = kindErased.let { it == null || (key in erasedKeys) == it }
    var keys: Set<String>
        get() = stored
        set(v) { stored = clamp(v) }

    private fun clamp(v: Set<String>): Set<String> {
        if (v.size <= limit) return v
        if (limit == 1) return setOf(v.lastOrNull { it !in stored } ?: v.last())
        onOverLimit?.invoke()
        return (v.filter { it in stored } + v.filter { it !in stored }).take(limit).toSet()
    }

    fun exit() { if (sticky) return; active = false; keys = emptySet() }
    fun start(key: String? = null) { active = true; if (key != null && allows(key)) keys = keys + key }
    fun toggle(key: String) { if (key in keys) keys = keys - key else if (allows(key)) keys = keys + key }
}

internal val SelectBlue = Color(0xFF2196F3)

/**
 * Pengelompokan per hari (pembatas tanggal): memilih satu hari penuh atau rentang hari di mode select.
 * Semua indeks mengacu ke daftar sel (pembatas + tile) yang sama dengan grid.
 */
internal class DayGroups(cells: List<Cell>, erasedKeys: Set<String> = emptySet()) {
    val isHeader = BooleanArray(cells.size)
    /** indeks hari (urutan tampil) untuk setiap sel; -1 jika tidak ada pembatas */
    val dayOfCell = IntArray(cells.size) { -1 }
    val ordById = HashMap<String, Int>()
    private val dayKeys = ArrayList<List<String>>()

    init {
        var cur: ArrayList<String>? = null
        var ord = -1
        for (i in cells.indices) {
            val c = cells[i]
            if (c is HeaderCell) {
                val g = ArrayList<String>()
                cur = g
                dayKeys.add(g)
                ord++
                ordById[c.id] = ord
                isHeader[i] = true
                dayOfCell[i] = ord
            } else if (c is TileCell) {
                if (c.m.key !in erasedKeys) cur?.add(c.m.key)
                dayOfCell[i] = if (cur != null) ord else -1
            } else if (c is GroupCell && c.burst) {
                c.members.forEach { cur?.add(it.key) }
                dayOfCell[i] = if (cur != null) ord else -1
            }
        }
    }

    fun keysOf(day: Int): List<String> = dayKeys.getOrNull(day) ?: emptyList()

    /** 0 = tidak ada yang dipilih, 1 = sebagian, 2 = semua */
    fun state(day: Int, sel: Set<String>): Int {
        val ks = dayKeys.getOrNull(day) ?: return 0
        if (ks.isEmpty() || sel.isEmpty()) return 0
        var n = 0
        for (k in ks) if (k in sel) n++
        return if (n == 0) 0 else if (n == ks.size) 2 else 1
    }

    /** Semua tile dari hari [a] sampai hari [b] (urutan bebas). */
    fun range(a: Int, b: Int): Set<String> {
        val out = HashSet<String>()
        for (d in minOf(a, b)..maxOf(a, b)) dayKeys.getOrNull(d)?.let { out.addAll(it) }
        return out
    }
}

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
    state: LazyGridState = rememberLazyGridState(),
    /** Batas zoom-out untuk layar ini (tab Erase dibatasi 6 kolom). */
    maxCols: Int = MaxCols,
    /**
     * Ceklis di tiap media (sampai 6 kolom): ketuk ceklis = pilih, ketuk media = buka preview tanpa mengubah pilihan.
     * Di 1 kolom ceklis menempel di layar. Muncul saat mode select aktif, atau selalu jika [checksAlways].
     */
    showChecks: Boolean = true,
    /** Ceklis selalu tampil, tanpa menunggu mode select (tab Erase). */
    checksAlways: Boolean = false,
    /** Tanggal yang dipakai untuk pembatas hari (tab Erase: tanggal masuk erase). */
    dateOf: (Media) -> Long = DefaultDateOf,
    /**
     * Daftar ini diurutkan menurut ukuran: grid rapat memakai set lembar thumbnail urut ukuran
     * ([ThumbSheets.size]) supaya tile bertetangga ada di lembar yang sama (urut tanggal memakai [ThumbSheets.date]).
     */
    bySize: Boolean = false,
    /**
     * Media di [items] yang berstatus erase (hanya terisi saat "tampilkan media erase" aktif): digambar gelap dengan
     * ikon erase, yang berdekatan dilipat jadi satu tile, dan pilihan tidak bisa mencampur media erase dengan biasa.
     */
    erasedKeys: Set<String> = emptySet()
) {
    // daftar video saja (tab Video, atau album / favorit berisi video semua) punya set lembar sendiri
    val videoOnly = remember(items) { items.isNotEmpty() && items.all { it.isVideo } }
    val sheets = ThumbSheets.of(bySize, videoOnly)
    val cols = colsF.floatValue.roundToInt().coerceIn(1, maxCols)
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    remember { DragSelectPrefs.load(context) }
    val coarse = cols > OpenCols
    // Grid rapat tidak menampilkan media erase; grid biasa menampilkannya gelap dan berkelompok
    val hasErased = erasedKeys.isNotEmpty()
    val gridItems = remember(items, erasedKeys, coarse) { if (coarse && hasErased) items.filter { it.key !in erasedKeys } else items }
    // Hasil disimpan di luar komposisi (CellMemo): grid dibuang saat viewer dibuka, jadi tanpa ini seluruh daftar
    // disusun ulang di main thread tiap viewer ditutup (makin banyak media makin lama).
    val baseCells = remember(gridItems, headers, headerFolder, dateOf) {
        CellMemo.get(0, arrayOf(gridItems, headers, headerFolder, dateOf)) { buildCells(gridItems, headers, headerFolder, dateOf) }
    }
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    // foto burst kamera dilipat jadi satu tile (+jumlah); grid rapat tidak melipat apa pun
    val coarseGrouped = BurstPrefs.coarseGrouped(context)
    // (daftar sel, peta anggota burst -> sampulnya; peta hanya terisi di grid rapat yang melipat burst)
    val burstMemo = remember(baseCells, erasedKeys, coarse, coarseGrouped) {
        CellMemo.get(1, arrayOf(baseCells, erasedKeys, coarse, coarseGrouped)) {
            if (!coarse) Pair(groupBursts(baseCells, erasedKeys), emptyMap<String, String>())
            else if (coarseGrouped) {
                val cv = HashMap<String, String>()
                Pair(groupBursts(baseCells, erasedKeys, collapse = true, covers = cv), cv as Map<String, String>)
            } else Pair(baseCells, emptyMap<String, String>())
        }
    }
    val burstCells = burstMemo.first
    val coverOf = burstMemo.second
    val grouped = remember(burstCells, erasedKeys, expanded, coarse) {
        if (coarse || !hasErased) Grouped(burstCells, emptyMap()) else groupErased(burstCells, erasedKeys, expanded)
    }
    val cells = grouped.cells
    val groupOf = grouped.groupOf
    val anchorCellsNow by rememberUpdatedState(cells)
    SideEffect { selection.erasedKeys = erasedKeys }
    // set lembar yang sedang dilihat dibuat lebih dulu kalau pembuatan di latar belakang belum selesai
    LaunchedEffect(sheets) { ThumbSheets.prefer(sheets) }
    // Kedipan border tepi grid: tanda ketuk sudah langsung membuka foto (tiba di DirectOpenCols kolom atau kurang)
    val flash = remember { Animatable(0f) }
    fun blink() {
        scope.launch { repeat(3) { flash.animateTo(1f, tween(120)); flash.animateTo(0f, tween(200)) } }
    }
    // penanda foto terakhir dilihat: diambil sekali per kemunculan grid (setelah viewer ditutup), diputar sekali:
    // setelah selesai / disentuh / kolom diubah, markKey jadi null supaya tidak berulang saat grid
    // berpindah antara grid rapat dan grid biasa. Harus dideklarasikan sebelum dipakai di bawah.
    var markKey by remember { mutableStateOf(LastViewed.take()) }
    // waktu animasi penanda (ms), -1 = tidak tampil. Pola kedipnya sama dengan grid rapat 7-12 kolom (markBlinkVisible)
    val markBlink = remember { Animatable(-1f) }
    // grid tidak lagi dibuang saat viewer terbuka: penanda diambil saat viewer ditutup
    // Ditimpa (termasuk jadi null) tiap viewer ditutup: penanda lama yang animasinya terpotong tidak boleh tersisa
    var seenClose by remember { mutableIntStateOf(ViewerEvents.closed) }
    var markEvent by remember { mutableIntStateOf(0) }
    // 2.2 kolom saat penanda diambil: ganti kolom karena tombol "Cari" tidak boleh menghapus penanda
    var markCols by remember { mutableIntStateOf(cols) }
    val colsNow by rememberUpdatedState(cols)
    // buka media lagi selagi penanda masih jalan: penanda lama langsung dibuang supaya tidak menumpuk
    var seenOpen by remember { mutableIntStateOf(ViewerEvents.opened) }
    LaunchedEffect(ViewerEvents.opened) {
        if (ViewerEvents.opened != seenOpen) { seenOpen = ViewerEvents.opened; markKey = null }
    }
    var touched by remember { mutableStateOf(false) }
    LaunchedEffect(ViewerEvents.closed) {
        if (ViewerEvents.closed != seenClose) {
            seenClose = ViewerEvents.closed
            markKey = LastViewed.take()
            markCols = colsNow
            markEvent++
            touched = false
        }
    }
    // grid rapat yang melipat burst hanya punya tile sampul: penanda untuk anggota burst lain diarahkan ke sampulnya
    // (lookup peta yang sudah jadi, tanpa menghitung ulang burst di main thread)
    // coverOf berasal dari memo yang sama dengan [cells] grid ini (tiap tab / album punya Gallery sendiri), jadi selalu cocok
    val coarseMarkKey = markKey?.let { if (coarse && coarseGrouped) coverOf[it] ?: it else it }
    val coarseViewKey = ViewerEvents.viewing?.let { if (coarse && coarseGrouped) coverOf[it] ?: it else it }
    var prevCols by remember { mutableIntStateOf(cols) }
    LaunchedEffect(cols) {
        // tiba di jumlah kolom tempat ketuk langsung membuka foto: border tepi berkedip
        if (prevCols > DirectOpenCols && cols <= DirectOpenCols) blink()
        if (cols != prevCols && cols != markCols) markKey = null
        if (cols != prevCols) markCols = -1
        prevCols = cols
    }
    val selecting = selection.active
    val selected = selection.keys
    val selectedNow by rememberUpdatedState(selected)
    var marquee by remember { mutableStateOf<Rect?>(null) }

    val days = remember(cells, erasedKeys) { DayGroups(cells, erasedKeys) }
    val daysNow by rememberUpdatedState(days)
    val erasedNow by rememberUpdatedState(erasedKeys)
    val cellsNow by rememberUpdatedState(cells)
    BoxWithConstraints(modifier) {
        val gap = if (cols > 12) 1.dp else 2.dp
        val tilePx = with(density) { ((maxWidth - gap * (cols - 1)) / cols).roundToPx() }.coerceAtLeast(1)
        if (coarse) {
            // Grid rapat: satu Canvas yang menggambar dari lembar thumbnail mini (lihat CoarseGrid.kt)
            CoarseGrid(
                cells = cells, sheets = sheets, cols = cols, colsF = colsF, gridState = state, selection = selection,
                widthPx = constraints.maxWidth.toFloat(), heightPx = constraints.maxHeight.toFloat(),
                onMarquee = { marquee = it }, blink = { blink() },
                days = days, onOpen = onOpen, markKey = coarseMarkKey, viewKey = coarseViewKey, onMarkDone = { markKey = null }
            )
        } else {
        // catat terus kunci sel di tengah layar (indeks grid biasa tidak bisa dipakai grid rapat: daftar selnya
        // berbeda karena lipatan burst/erase)
        LaunchedEffect(state) {
            snapshotFlow { gridCenterAnchor(state) }.collect { i ->
                anchorCellsNow.getOrNull(i)?.let { GridAnchors.putLazy(state, cellKeyOf(it)) }
            }
        }
        // selagi viewer terbuka: grid di belakangnya sudah digulir ke media yang sedang dilihat, jadi begitu viewer
        // ditutup penanda langsung berkedip tanpa mencari / bergeser lagi
        LaunchedEffect(ViewerEvents.viewing) {
            val vk = ViewerEvents.viewing ?: return@LaunchedEffect
            val mi = cells.indexOfFirst { (it is TileCell && it.m.key == vk) || (it is GroupCell && it.members.any { x -> x.key == vk }) }
            if (mi < 0) return@LaunchedEffect
            snapshotFlow { state.layoutInfo.visibleItemsInfo.size }.first { it > 0 }
            val li = state.layoutInfo
            val vis = li.visibleItemsInfo.firstOrNull { it.index == mi }
            // bar sistem muncul lagi saat viewer ditutup dan menggeser grid: beri jarak aman dari tepi
            val m = with(density) { 72.dp.roundToPx() }
            val inView = vis != null && vis.offset.y >= m && vis.offset.y + vis.size.height <= li.viewportSize.height - m
            if (!inView) state.scrollToItem(mi, -(li.viewportSize.height / 2 - (li.viewportSize.width / cols) / 2))
        }
        // Satu alur terurut tiap viewer ditutup (dan saat grid ini pertama muncul):
        // 1) ambil penanda (markKey, atau langsung dari LastViewed kalau efek pengisi markKey belum jalan) dan jangkar lama;
        // 2) penanda yang ketemu menang: jangkar lama TIDAK dipakai (tidak menarik posisi balik); tanpa penanda, jangkar dipakai
        //    (kembali dari grid rapat: lanjut dari sel di tengah layar terakhir);
        // 3) tunggu viewport stabil setelah bar sistem muncul, pastikan media berada di zona aman (jarak 72dp dari tepi
        //    atas/bawah), geser ke tengah kalau belum, baru kedipkan border-nya.
        // kunci efek memuat [cells]: kalau daftar disusun ulang selagi mencari, indeks lama tidak boleh dipakai
        LaunchedEffect(markEvent, cells) {
            val mk = markKey
            val anchorKey = GridAnchors.take(state)
            if (mk == null) {
                anchorKey?.let { key ->
                    val idx = if (key.isEmpty()) 0 else cellIndexOfKey(cells, key)
                    if (idx >= 0) state.scrollToItem(idx, -(constraints.maxHeight / 2 - constraints.maxWidth / cols / 2))
                }
                return@LaunchedEffect
            }
            val mi = cells.indexOfFirst {
                (it is TileCell && it.m.key == mk) || (it is GroupCell && it.members.any { x -> x.key == mk })
            }
            if (mi < 0) {
                // jangan dibuang: daftar bisa belum lengkap, efek diulang saat [cells] berubah
                if (cells.isNotEmpty()) trace(context, "Penanda: media tidak ada di daftar ini (${cells.size} sel, $cols kolom)")
                return@LaunchedEffect
            }
            // tunggu grid memakai daftar ini dan tingginya stabil (bar sistem kembali)
            snapshotFlow { state.layoutInfo.totalItemsCount }.first { it == cells.size }
            var height = -1
            var stable = 0
            var frames = 0
            while (stable < 3 && frames++ < 40) {
                withFrameNanos { }
                val now = state.layoutInfo.viewportSize.height
                if (now == height) stable++ else stable = 0
                height = now
            }
            val safe = with(density) { 72.dp.roundToPx() }
            fun visibleInfo() = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == mi }
            fun inSafeZone(): Boolean {
                val v = visibleInfo() ?: return false
                return v.offset.y >= safe && v.offset.y + v.size.height <= state.layoutInfo.viewportSize.height - safe
            }
            var tries = 0
            while (!touched && !inSafeZone() && tries++ < 3) {
                val li = state.layoutInfo
                state.scrollToItem(mi, -(li.viewportSize.height / 2 - li.viewportSize.width / cols / 2))
                withFrameNanos { }
                // di awal / akhir daftar item tidak bisa ditaruh di tengah: cukup terlihat
                if (visibleInfo() != null && (!state.canScrollBackward || !state.canScrollForward)) break
            }
            val name = when (val c = cells[mi]) {
                is TileCell -> c.m.name
                is GroupCell -> c.members.firstOrNull { it.key == mk }?.name + " (dalam burst)"
                else -> "?"
            }
            trace(context, "Penanda: $name | sel ${mi + 1}/${cells.size} | $cols kolom | " +
                if (visibleInfo() != null) "terlihat" else "TIDAK terlihat")
            // tunggu foto selesai mengecil, baru berkedip
            snapshotFlow { CloseAnim.req }.first { it == null }
            markBlink.snapTo(0f)
            markBlink.animateTo(MarkTotalMs, tween(MarkTotalMs.toInt(), easing = LinearEasing))
            markBlink.snapTo(-1f)
            markKey = null
        }
        val pos = remember(cells, cols) { GridPos(cells, cols) }
        val selKind = selection.kindErased
        fun cellSel(i: Int): Boolean = when (val x = cells.getOrNull(i)) {
            is TileCell -> x.m.key in selected
            is GroupCell -> x.members.all { it.key in selected }
            else -> false
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(cols),
            state = state,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            modifier = Modifier.fillMaxSize().background(Color.Black)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        touched = true // penanda tetap jalan, tapi grid tidak lagi digeser paksa
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                val zoom = event.calculateZoom()
                                if (zoom != 1f) {
                                    colsF.floatValue = (colsF.floatValue / zoom).coerceIn(1f, maxCols.toFloat())
                                }
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                // seret-pilih: (a) tahan satu media lalu langsung geser tanpa mengangkat jari, atau (b) di mode select,
                // geser kiri-kanan. Gayanya (kotak / urut tanggal) dari DragSelectPrefs.style. Kunci pointerInput tidak
                // memuat `selecting`: mode select menyala di tengah gerakan tahan dan gerakannya tidak boleh terputus.
                .pointerInput(Unit) {
                    val edge = 72.dp.toPx()

                    fun itemIndexAt(x: Float, y: Float): Int {
                        for (info in state.layoutInfo.visibleItemsInfo) {
                            val l = info.offset.x
                            val t = info.offset.y
                            if (x >= l && x < l + info.size.width && y >= t && y < t + info.size.height) return info.index
                        }
                        return -1
                    }

                    val host = object : DragHost {
                        override fun cellAt(x: Float, y: Float): Int {
                            val i = itemIndexAt(x, y)
                            if (i < 0) return -1
                            val c = cellsNow.getOrNull(i)
                            return if (c is TileCell || (c is GroupCell && c.burst)) i else -1
                        }

                        override fun keysOfCell(i: Int): List<String> = when (val c = cellsNow.getOrNull(i)) {
                            is TileCell -> listOf(c.m.key)
                            is GroupCell -> if (c.burst) c.members.map { it.key } else emptyList()
                            else -> emptyList()
                        }

                        override fun boxQuery(rect: Rect, hit: MutableSet<String>, visible: MutableSet<String>) {
                            for (info in state.layoutInfo.visibleItemsInfo) {
                                val k = info.key as? String ?: continue
                                if (!k.startsWith("content:")) continue
                                visible += k
                                val l = info.offset.x.toFloat()
                                val t = info.offset.y.toFloat()
                                if (l + info.size.width > rect.left && l < rect.right &&
                                    t + info.size.height > rect.top && t < rect.bottom
                                ) hit += k
                            }
                        }

                        override suspend fun scrollForward(dy: Float): Float = state.scrollBy(dy)
                    }
                    val selector = DragSelector(selection, host, scope) { marquee = it }

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val slop = viewConfiguration.touchSlop

                        // Pembatas tanggal: ketuk = pilih / lepas satu hari, tahan lalu seret ke tanggal lain = pilih rentang hari
                        val dnow = daysNow
                        val hi = itemIndexAt(down.position.x, down.position.y)
                        if (selection.active && hi >= 0 && dnow.isHeader.getOrElse(hi) { false }) {
                            val dayA = dnow.dayOfCell[hi]
                            var out = 0
                            val res = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                while (out == 0) {
                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                    if (ev.changes.count { it.pressed } > 1) {
                                        out = 3
                                    } else {
                                        val c = ev.changes.firstOrNull { it.id == down.id }
                                        if (c == null) out = 3
                                        else if (!c.pressed) out = 1
                                        else if ((c.position - down.position).getDistance() > slop) out = 2
                                    }
                                }
                                out
                            }
                            val allowDays = selection.kindErased != true
                            if (res == 1 && allowDays) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val now = selectedNow
                                val ks = dnow.keysOf(dayA)
                                selection.keys = if (dnow.state(dayA, now) == 2) now - ks.toSet() else now + ks
                            } else if (res == null && allowDays) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                val base = selectedNow
                                val addMode = dnow.state(dayA, base) != 2
                                var dayB = dayA
                                var curX = down.position.x
                                var curY = down.position.y
                                fun applyDays() {
                                    val rg = dnow.range(dayA, dayB)
                                    selection.keys = if (addMode) base + rg else base - rg
                                }
                                fun updateDayB() {
                                    val ix = itemIndexAt(curX, curY)
                                    val d = if (ix >= 0) dnow.dayOfCell.getOrElse(ix) { -1 } else -1
                                    if (d >= 0 && d != dayB) { dayB = d; applyDays() }
                                }
                                applyDays()
                                val edge2 = 72.dp.toPx()
                                val scroller = scope.launch {
                                    while (true) {
                                        delay(16)
                                        val h = size.height.toFloat()
                                        val dy = when {
                                            curY < edge2 -> -(edge2 - curY) / edge2 * 28f
                                            curY > h - edge2 -> (curY - (h - edge2)) / edge2 * 28f
                                            else -> 0f
                                        }
                                        if (dy != 0f) {
                                            state.scrollBy(dy)
                                            updateDayB()
                                        }
                                    }
                                }
                                try {
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                                        val c = ev.changes.firstOrNull { it.id == down.id }
                                        ev.changes.forEach { it.consume() }
                                        if (c == null || !c.pressed) break
                                        curX = c.position.x
                                        curY = c.position.y
                                        updateDayB()
                                    }
                                } finally {
                                    scroller.cancel()
                                }
                            }
                            return@awaitEachGesture
                        }

                        // tahan satu media lalu geser tanpa mengangkat jari: mulai mode select dan langsung seret-pilih
                        val heldCell = host.cellAt(down.position.x, down.position.y)
                        if (heldCell >= 0) {
                            val res = awaitHold(down, slop, viewConfiguration.longPressTimeoutMillis)
                            if (res == HoldLong) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                val heldKeys = host.keysOfCell(heldCell)
                                val fresh = !selection.active
                                val wasSelected = heldKeys.isNotEmpty() && heldKeys.all { it in selectedNow }
                                if (fresh) {
                                    selection.start(null)
                                    selection.keys = selection.keys + heldKeys.filter { selection.allows(it) }
                                }
                                selector.begin(
                                    DragSelectPrefs.style, down.position.x, down.position.y,
                                    size.height.toFloat(), edge, forceAdd = fresh || !wasSelected
                                )
                                try {
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                                        val ch = ev.changes.firstOrNull { it.id == down.id }
                                        ev.changes.forEach { it.consume() } // ketukan setelah tahan tidak boleh membuka media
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
                .pointerInput(coarse) {
                    if (!coarse) return@pointerInput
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
                                blink()
                                val now = System.currentTimeMillis()
                                if (now - lastHintAt > 2500L) {
                                    lastHintAt = now
                                    Toast.makeText(
                                        context,
                                        "Tahan sebentar pada foto untuk kaca pembesar",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    )
                }
        ) {
            itemsIndexed(
                cells,
                key = { _, c -> when (c) { is HeaderCell -> "h" + c.id; is GroupCell -> "g:" + c.id; else -> (c as TileCell).m.key } },
                span = { _, c -> if (c is HeaderCell) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { _, c -> when (c) { is HeaderCell -> 0; is GroupCell -> 2; else -> 1 } }
            ) { idx, c ->
                if (c is HeaderCell) {
                    val ord = days.ordById[c.id] ?: -1
                    val st = if (selecting && ord >= 0) days.state(ord, selected) else 0
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(start = 12.dp, end = if (selecting) 34.dp else 12.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            c.label, Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold
                        )
                        if (selecting && ord >= 0) {
                            Icon(
                                when (st) {
                                    2 -> Icons.Default.CheckBox
                                    1 -> Icons.Default.IndeterminateCheckBox
                                    else -> Icons.Default.CheckBoxOutlineBlank
                                },
                                "Pilih satu hari",
                                tint = if (st > 0) SelectBlue else Color.White.copy(alpha = 0.7f)
                            )
                        }
                    }
                } else if (c is TileCell) {
                    val m = c.m
                    val sel = m.key in selected
                    val isErased = m.key in erasedKeys
                    val frame = if (cols == 1) {
                        Modifier.fillMaxWidth().aspectRatio(if (m.ratio > 0f) m.ratio else 1.5f)
                    } else {
                        Modifier.aspectRatio(1f)
                    }
                    // Grid rapat: satu node per tile, digambar langsung (tanpa Box/Image/clickable per tile)
                    val tracked by remember(m.key) { derivedStateOf { CloseAnim.tracks(m.key) } }
                    if (coarse) ThumbLite(m, tilePx, frame, selected = sel, loadDelayMs = 140L) else Box(
                        frame.closeTarget(m.key.takeIf { tracked })
                            .graphicsLayer { alpha = if (CloseAnim.req?.key == m.key) 0f else 1f }
                            .combinedClickable(
                            onClick = { if (selection.active && !showChecks) selection.toggle(m.key) else onOpen(m) },
                            // media erase dalam kelompok yang terbuka: ketuk dua kali = lipat lagi
                            onDoubleClick = groupOf[m.key]?.let { gid -> { expanded = expanded - gid } }
                            // tahan = select: ditangani gesture tahan-lalu-geser di LazyVerticalGrid (bisa langsung seret-pilih)
                        )
                    ) {
                        if (cols == 1) {
                            val hPx = (tilePx / (if (m.ratio > 0f) m.ratio else 1.5f)).roundToInt().coerceAtLeast(1)
                            Thumb(m, tilePx, Modifier.fillMaxSize(), heightPx = hPx, sharp = true)
                        } else {
                            Thumb(m, tilePx, Modifier.fillMaxSize(), sharp = true)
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
                        if (isErased) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f)), Alignment.Center) {
                                Icon(
                                    Icons.Default.Delete, null,
                                    Modifier.size(if (cols > 8) 14.dp else if (cols > 5) 22.dp else 32.dp), tint = EraseColor
                                )
                            }
                        } else if (selKind == true) {
                            // sedang memilih media erase: media biasa tidak bisa dipilih
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
                        }
                        if (m.key == markKey) MarkBorder { markBlink.value }
                        if (sel) {
                            val bw = if (cols > 12) 1.5.dp else 3.dp
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)))
                            // outline terluar: sisi yang bersebelahan dengan media terpilih lain tidak digambar
                            val r = pos.row[idx]
                            val cc = pos.col[idx]
                            val upSel = cellSel(pos.index(r - 1, cc))
                            val downSel = cellSel(pos.index(r + 1, cc))
                            val leftSel = cellSel(pos.index(r, cc - 1))
                            val rightSel = cellSel(pos.index(r, cc + 1))
                            SelectOutline(
                                if (isErased) RestoreColor else SelectBlue,
                                !upSel, !downSel, !leftSel, !rightSel, rightSel, downSel, bw, gap
                            )
                            if (cols <= 12 && !showChecks) {
                                Icon(
                                    Icons.Default.CheckCircle, null,
                                    Modifier.align(Alignment.TopStart).padding(4.dp).size(if (cols > 6) 14.dp else 22.dp),
                                    tint = Color.White
                                )
                            }
                        }
                        // ceklis di tiap media; di 1 kolom digambar oleh StickyChecks supaya menempel di layar
                        if (showChecks && cols >= 2 && (checksAlways || selection.active)) {
                            CheckToggle(sel, Modifier.align(Alignment.TopStart), if (cols > 4) 18.dp else 22.dp) {
                                if (selection.active) selection.toggle(m.key) else selection.start(m.key)
                            }
                        }
                    }
                } else if (c is GroupCell) {
                    val first = if (c.burst) c.members.last() else c.members[0]
                    val groupSel = c.members.all { it.key in selected }
                    val gframe = if (cols == 1) {
                        Modifier.fillMaxWidth().aspectRatio(if (first.ratio > 0f) first.ratio else 1.5f)
                    } else {
                        Modifier.aspectRatio(1f)
                    }
                    fun toggleGroup() {
                        // grup erase tidak bisa dipilih saat memilih media biasa; grup burst tidak saat memilih media erase
                        if (selection.kindErased == c.burst) return
                        val ks = c.members.map { it.key }
                        selection.active = true
                        selection.keys = if (groupSel) selection.keys - ks.toSet() else selection.keys + ks
                    }
                    val tracked by remember(c.members) { derivedStateOf { c.members.firstOrNull { CloseAnim.tracks(it.key) }?.key } }
                    Box(
                        gframe.closeTarget(tracked)
                            .graphicsLayer { alpha = if (tracked != null && CloseAnim.req?.key == tracked) 0f else 1f }
                            .combinedClickable(
                            onClick = {
                                if (selection.active && !showChecks) toggleGroup()
                                else if (c.burst) onOpen(first)
                                else expanded = expanded + c.id
                            },
                            // grup burst: tahan ditangani gesture tahan-lalu-geser; grup erase tetap tahan = pilih grup
                            onLongClick = if (c.burst) null else ({
                                if (!selection.active) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    toggleGroup()
                                }
                            })
                        )
                    ) {
                        if (cols == 1) {
                            val gh = (tilePx / (if (first.ratio > 0f) first.ratio else 1.5f)).roundToInt().coerceAtLeast(1)
                            Thumb(first, tilePx, Modifier.fillMaxSize(), heightPx = gh, sharp = true)
                        } else {
                            Thumb(first, tilePx, Modifier.fillMaxSize(), sharp = true)
                        }
                        if (c.burst) {
                            // burst: foto tidak digelapkan dan tanpa ikon; hanya "+jumlah" dengan garis tepi
                            Box(Modifier.fillMaxSize(), Alignment.Center) {
                                OutlinedLabel(
                                    "+${c.members.size}",
                                    if (cols > 6) MaterialTheme.typography.titleSmall else MaterialTheme.typography.headlineSmall
                                )
                            }
                        } else Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.72f)), Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.Delete, null, Modifier.size(if (cols > 6) 12.dp else 18.dp), tint = EraseColor)
                                Text(
                                    "+${c.members.size}", color = Color.White, fontWeight = FontWeight.Bold,
                                    style = if (cols > 6) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                        if (markKey != null && c.members.any { it.key == markKey }) MarkBorder { markBlink.value }
                        if (selKind == c.burst) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.3f)))
                        if (groupSel) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)))
                            val r = pos.row[idx]
                            val cc = pos.col[idx]
                            SelectOutline(
                                if (c.burst) SelectBlue else RestoreColor,
                                !cellSel(pos.index(r - 1, cc)), !cellSel(pos.index(r + 1, cc)),
                                !cellSel(pos.index(r, cc - 1)), !cellSel(pos.index(r, cc + 1)),
                                cellSel(pos.index(r, cc + 1)), cellSel(pos.index(r + 1, cc)),
                                if (cols > 12) 1.5.dp else 3.dp, gap
                            )
                        }
                        if (showChecks && cols >= 2 && (checksAlways || selection.active)) {
                            CheckToggle(groupSel, Modifier.align(Alignment.TopStart), if (cols > 4) 18.dp else 22.dp) { toggleGroup() }
                        }
                    }
                }
            }
        }
        if (showChecks && cols == 1 && (checksAlways || selection.active)) StickyChecks(state, selection)
        FastScroller(state, cells, scope)
        }
        Canvas(Modifier.fillMaxSize()) {
            val a = flash.value
            if (a > 0f) drawRect(Color(0xFF64B5F6).copy(alpha = a), style = Stroke(6.dp.toPx()))
        }
        marquee?.let { r ->
            Canvas(Modifier.fillMaxSize()) {
                drawRect(SelectBlue.copy(alpha = 0.22f), r.topLeft, Size(r.width, r.height))
                drawRect(SelectBlue, r.topLeft, Size(r.width, r.height), style = Stroke(2.dp.toPx()))
            }
        }
    }
}

/** Posisi (baris, kolom) tiap sel di grid biasa: pembatas tanggal memakai satu baris penuh. */
internal class GridPos(cells: List<Cell>, cols: Int) {
    val row = IntArray(cells.size)
    val col = IntArray(cells.size)
    private val at = HashMap<Long, Int>()
    init {
        var r = 0
        var c = 0
        for (i in cells.indices) {
            if (cells[i] is HeaderCell) {
                if (c != 0) { r++; c = 0 }
                row[i] = r
                r++
            } else {
                row[i] = r
                col[i] = c
                at[r * 4096L + c] = i
                c++
                if (c == cols) { c = 0; r++ }
            }
        }
    }
    fun index(r: Int, c: Int): Int = at[r * 4096L + c] ?: -1
}

/**
 * Outline terluar media terpilih. Hanya sisi yang tidak bersebelahan dengan media terpilih lain yang digambar,
 * dan garisnya dipanjangkan melewati celah ke tetangga terpilih, jadi kumpulan media yang menyatu punya satu outline.
 */
@Composable
private fun SelectOutline(
    color: Color, top: Boolean, bottom: Boolean, left: Boolean, right: Boolean,
    extendRight: Boolean, extendDown: Boolean, width: Dp, gap: Dp
) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val t = width.toPx()
        val g = gap.toPx()
        val wx = w + if (extendRight) g else 0f
        val hx = h + if (extendDown) g else 0f
        if (top) drawRect(color, Offset(0f, 0f), Size(wx, t))
        if (bottom) drawRect(color, Offset(0f, h - t), Size(wx, t))
        if (left) drawRect(color, Offset(0f, 0f), Size(t, hx))
        if (right) drawRect(color, Offset(w - t, 0f), Size(t, hx))
    }
}

/**
 * Border penanda media yang dituju / terakhir dilihat di grid biasa (6 kolom ke bawah). Sama dengan kedipan grid rapat
 * 7-12 kolom (drawMarkerBlink di CoarseGrid.kt): tiga kali nyala-mati 200 ms, garis putih tebal dengan tepi hitam
 * di luarnya. [t] = waktu animasi (ms), dibaca di fase gambar supaya tile tidak direkomposisi tiap frame.
 */
@Composable
private fun MarkBorder(t: () -> Float) {
    Canvas(Modifier.fillMaxSize()) {
        if (!markBlinkVisible(t())) return@Canvas
        val dp = density
        val shadowW = 6f * dp
        val lineW = 3.5f * dp
        val so = shadowW / 2f
        drawRect(
            Color.Black.copy(alpha = 0.67f), Offset(so, so), Size(size.width - shadowW, size.height - shadowW),
            style = Stroke(shadowW)
        )
        val lo = 2.5f * dp
        drawRect(Color.White, Offset(lo, lo), Size(size.width - 2f * lo, size.height - 2f * lo), style = Stroke(lineW))
    }
}

/** Ceklis bulat di pojok media. Area ketuknya lebih besar dari gambarnya ([iconSize] + 16dp). */
@Composable
private fun CheckToggle(on: Boolean, modifier: Modifier, iconSize: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    Box(modifier.size(iconSize + 16.dp).clickable(onClick = onClick), Alignment.Center) {
        Box(
            Modifier.size(iconSize)
                .background(if (on) SelectBlue else Color.Black.copy(alpha = 0.35f), CircleShape)
                .border(2.dp, Color.White, CircleShape),
            Alignment.Center
        ) {
            if (on) Icon(Icons.Default.Check, null, Modifier.fillMaxSize().padding(2.dp), tint = Color.White)
        }
    }
}

/**
 * Mode 1 kolom (tab Erase): ceklis tiap media menempel di pojok kiri atas layar dan tidak ikut bergeser selama
 * medianya masih memenuhi bagian atas layar. Saat tepi bawah media mendekat, ceklisnya terdorong ke atas bersama
 * medianya (tetap di dalam media itu) dan digantikan ceklis media berikutnya yang muncul di pojok medianya.
 */
@Composable
private fun BoxScope.StickyChecks(state: LazyGridState, selection: SelectionState) {
    // dipotong ke area grid: ceklis yang terdorong naik bersama medianya tidak boleh keluar menimpa panel atas
    Box(Modifier.matchParentSize().clipToBounds()) { StickyChecksInner(state, selection) }
}

@Composable
private fun BoxScope.StickyChecksInner(state: LazyGridState, selection: SelectionState) {
    val density = LocalDensity.current
    val boxPx = with(density) { (22.dp + 16.dp).roundToPx() }
    val marginPx = with(density) { 2.dp.roundToPx() }
    val selected = selection.keys
    for (info in state.layoutInfo.visibleItemsInfo) {
        val k = info.key as? String ?: continue
        if (!k.startsWith("content:")) continue
        val top = info.offset.y
        val bottom = top + info.size.height
        // posisi alami = pojok media; kalau media melewati tepi atas layar, tahan di tepi atas, tapi jangan melewati dasar media
        val y = minOf(maxOf(top + marginPx, marginPx), bottom - marginPx - boxPx)
        key(k) {
            CheckToggle(k in selected, Modifier.align(Alignment.TopStart).offset { IntOffset(0, y) }, 22.dp) {
                if (selection.active) selection.toggle(k) else selection.start(k)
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
    if (LocalPick.current != null) return // mode pilih untuk app lain: tidak ada mode swipe
    TextButton(onClick = onClick) {
        Icon(Icons.Default.SwapHoriz, null, Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text("Swipe")
    }
}

/** Tombol Select: ketuk = masuk / keluar mode select, tahan = pilih semua. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SelectButton(selection: SelectionState, items: List<Media>, erasedKeys: Set<String> = emptySet()) {
    val haptic = LocalHapticFeedback.current
    val pick = LocalPick.current
    Box(
        Modifier.size(48.dp).clip(CircleShape).combinedClickable(
            // mode pilih untuk app lain: Select (biru) = batal, tutup Pilah dan kembali ke app asal
            onClick = { if (pick != null) pick.onCancel() else if (selection.active) selection.exit() else selection.start() },
            onLongClick = {
                if (pick == null) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    selection.active = true
                    // pilih semua sejenis dengan pilihan yang ada (kosong = media biasa); media erase tidak ikut tercampur
                    val wantErased = selection.kindErased ?: false
                    selection.keys = items.filter { (it.key in erasedKeys) == wantErased }.mapTo(HashSet()) { it.key }
                }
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

/**
 * Aksi untuk item terpilih: salin, potong, erase. Di tab Erase ([restore] = true) tombol sampah menjadi tombol
 * restore hijau dengan panah melingkar ([onErase] dipakai sebagai aksi restore), dan [onDeleteForever] menambah
 * tombol hapus permanen.
 */
@Composable
fun SelectionActions(
    selection: SelectionState,
    items: List<Media>,
    onErase: (List<Media>) -> Unit,
    onClip: ((List<Media>, Boolean) -> Unit)?,
    favs: Set<String> = emptySet(),
    onFav: ((List<Media>) -> Unit)? = null,
    restore: Boolean = false,
    onDeleteForever: ((List<Media>) -> Unit)? = null,
    /** Aksi restore untuk pilihan media erase di galeri (tombol sampah berubah jadi restore hijau). */
    onRestore: ((List<Media>) -> Unit)? = null
) {
    if (LocalPick.current != null) return // mode pilih untuk app lain: tanpa erase / salin / potong / favorit
    val chosen = remember(items, selection.keys) { items.filter { it.key in selection.keys } }
    val none = chosen.isEmpty()
    // pilihan media erase di galeri: hanya restore
    if (selection.kindErased == true && onRestore != null) {
        IconButton(onClick = { onRestore(chosen); selection.exit() }, enabled = !none) {
            Icon(Icons.Default.Replay, "Restore", tint = if (none) LocalContentColor.current.copy(alpha = 0.38f) else RestoreColor)
        }
        return
    }
    if (onFav != null) {
        val allFav = !none && chosen.all { it.key in favs }
        IconButton(onClick = { onFav(chosen); selection.exit() }, enabled = !none) {
            Icon(
                if (allFav) Icons.Default.Star else Icons.Default.StarBorder, "Favorit",
                tint = if (allFav) Color(0xFFFFC107) else LocalContentColor.current
            )
        }
    }
    if (onClip != null) {
        IconButton(onClick = { onClip(chosen, false); selection.exit() }, enabled = !none) {
            Icon(Icons.Default.ContentCopy, "Salin")
        }
        IconButton(onClick = { onClip(chosen, true); selection.exit() }, enabled = !none) {
            Icon(Icons.Default.ContentCut, "Potong")
        }
    }
    IconButton(onClick = { onErase(chosen); selection.exit() }, enabled = !none) {
        val dim = LocalContentColor.current.copy(alpha = 0.38f)
        if (restore) Icon(Icons.Default.Replay, "Restore", tint = if (none) dim else RestoreColor)
        else Icon(Icons.Default.Delete, "Erase", tint = if (none) dim else EraseColor)
    }
    if (onDeleteForever != null) {
        IconButton(onClick = { onDeleteForever(chosen) }, enabled = !none) {
            Icon(
                Icons.Default.DeleteForever, "Hapus permanen",
                tint = if (none) LocalContentColor.current.copy(alpha = 0.38f) else EraseColor
            )
        }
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
    val pick = LocalPick.current
    LaunchedEffect(items) {
        // mode pilih: satu pilihan dipakai bersama semua tab, jadi tidak dipangkas menurut isi satu layar
        if (pick == null && selection.keys.isNotEmpty()) {
            val alive = items.mapTo(HashSet()) { it.key }
            val kept = selection.keys.filterTo(HashSet()) { it in alive }
            if (kept.size != selection.keys.size) selection.keys = kept
        }
    }
    BackHandler(enabled = selection.active && pick == null) { selection.exit() }
}

/** Tombol urutan sendiri (ikon Sort), terpisah dari menu titik tiga. */
@Composable
fun <T> SortMenuButton(options: List<T>, current: T, label: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.Sort, "Urutan") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { o ->
                DropdownMenuItem(
                    text = { Text(label(o)) },
                    leadingIcon = { if (o == current) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                    onClick = { onPick(o); open = false }
                )
            }
        }
    }
}

/** Urutan yang ditawarkan di tombol sort tab Foto/Video dan Favorit (Nama hanya di isi album). */
internal val GallerySorts = listOf(Sort.NEWEST, Sort.OLDEST, Sort.LARGEST, Sort.SMALLEST)

internal fun Sort.isBySize() = this == Sort.LARGEST || this == Sort.SMALLEST
internal fun Sort.isByDate() = this == Sort.NEWEST || this == Sort.OLDEST

/** Urutan diganti: daftar baru mulai dari atas (grid biasa dan grid rapat). */
internal fun resetGridTop(state: LazyGridState, scope: CoroutineScope) {
    GridAnchors.put(state, "")
    scope.launch { state.scrollToItem(0) }
}

/** Tab Foto dan Video: semua media satu jenis, dipisah per hari. */
@Composable
fun MediaTab(
    title: String,
    items: List<Media>,
    colsF: MutableFloatState,
    store: Store,
    onOpen: (List<Media>, Media) -> Unit,
    onSwipe: () -> Unit,
    onErase: (List<Media>) -> Unit,
    onClip: (List<Media>, Boolean) -> Unit,
    favs: Set<String>,
    onFav: (List<Media>) -> Unit,
    separators: Boolean = true,
    onSeparators: (Boolean) -> Unit = {},
    gridState: LazyGridState = rememberLazyGridState(),
    selection: SelectionState = remember { SelectionState() },
    /** Media erase yang ikut ada di [items] (kosong = disembunyikan). */
    erasedKeys: Set<String> = emptySet(),
    onRestore: ((List<Media>) -> Unit)? = null,
    showErased: Boolean = false,
    onShowErased: ((Boolean) -> Unit)? = null
) {
    SelectionPrune(selection, items)
    val scope = rememberCoroutineScope()
    var sort by remember {
        mutableStateOf(runCatching { Sort.valueOf(store.mediaSort) }.getOrDefault(Sort.NEWEST).takeIf { it in GallerySorts } ?: Sort.NEWEST)
    }
    val sorted = remember(items, sort) { items.sortedFor(sort) }
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        ScreenBar(
            if (selection.active) "${selection.keys.size} dipilih" else title,
            countText(items, erasedKeys)
        ) {
            if (selection.active) SelectionActions(selection, sorted, onErase, onClip, favs, onFav, onRestore = onRestore) else SwipeButton(onSwipe)
            SelectButton(selection, sorted, erasedKeys)
            SortMenuButton(GallerySorts, sort, { it.label }) {
                if (it != sort) { sort = it; store.mediaSort = it.name; resetGridTop(gridState, scope) }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Tampilan") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (sort.isByDate()) "Pembatas tanggal" else "Pembatas tanggal (urut tanggal saja)") },
                        enabled = sort.isByDate(),
                        leadingIcon = { Checkbox(checked = separators, onCheckedChange = null, enabled = sort.isByDate()) },
                        onClick = { onSeparators(!separators); menu = false }
                    )
                    BurstMenuItem(colsF) { menu = false }
                    DragStyleMenuItems { menu = false }
                    if (onShowErased != null) {
                        DropdownMenuItem(
                            text = { Text("Tampilkan media erase") },
                            leadingIcon = { Checkbox(checked = showErased, onCheckedChange = null) },
                            onClick = { onShowErased(!showErased); menu = false }
                        )
                    }
                }
            }
        }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) { Text("Tidak ada media") }
        } else {
            // key(sort): grid dibuat ulang saat urutan berganti (mulai dari atas, set lembar thumbnail sesuai urutan)
            key(sort) {
                MediaGrid(sorted, headers = separators && sort.isByDate(), showSize = sort.isBySize(), colsF = colsF,
                    onOpen = { m -> onOpen(sorted, m) }, selection = selection,
                    modifier = Modifier.weight(1f).fillMaxWidth(), favs = favs, state = gridState, bySize = sort.isBySize(),
                    erasedKeys = erasedKeys)
            }
        }
    }
}

/** Jumlah dan ukuran media biasa (media erase yang ikut tampil tidak dihitung). */
private fun countText(items: List<Media>, erasedKeys: Set<String>): String {
    val live = if (erasedKeys.isEmpty()) items else items.filter { it.key !in erasedKeys }
    return "${live.size} • ${sizeText(live.sumOf { it.size })}"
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
        Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyVerticalGrid(
            GridCells.Fixed(cols),
            Modifier.fillMaxSize().pointerInput(Unit) {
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
        AlbumSlider(sorted.map { it.name }, gridState, onOpen)
        }
    }
}

/** Pelacak sementara untuk masalah penanda: tampil di layar dan di logcat (tag PilahMark). */
internal fun trace(context: android.content.Context, text: String) {
    android.util.Log.d("PilahMark", text)
}

/** Slider nama album di tepi kanan: geser naik / turun untuk memilih, geser ke kiri ke namanya lalu lepas = buka. */
@Composable
private fun BoxScope.AlbumSlider(names: List<String>, gridState: LazyGridState, onOpen: (String) -> Unit) {
    if (names.size < 2) return
    val scope = rememberCoroutineScope()
    val list by rememberUpdatedState(names)
    val open by rememberUpdatedState(onOpen)
    var index by remember { mutableIntStateOf(0) }
    var y by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var armed by remember { mutableStateOf(false) }
    Box(
        Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(32.dp).pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                fun pick(py: Float) {
                    y = py.coerceIn(0f, size.height.toFloat())
                    val i = (y / size.height * list.size).toInt().coerceIn(0, list.size - 1)
                    if (i != index || !dragging) {
                        index = i
                        scope.launch { gridState.scrollToItem(i) }
                    }
                }
                armed = false
                pick(down.position.y)
                dragging = true
                var released = false
                try {
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        c.consume()
                        if (!c.pressed) { released = true; break }
                        // jari sudah ke arah nama: pilihan dikunci
                        armed = down.position.x - c.position.x > 48.dp.toPx()
                        if (!armed) pick(c.position.y)
                    }
                    if (released && armed) list.getOrNull(index)?.let { open(it) }
                } finally {
                    dragging = false
                    armed = false
                }
            }
        }
    ) {
        Box(
            Modifier.align(Alignment.Center).width(4.dp).fillMaxHeight(0.95f)
                .background(Color.White.copy(alpha = 0.25f), CircleShape)
        )
    }
    if (dragging) {
        val top = with(LocalDensity.current) { (y - 24.dp.toPx()).coerceAtLeast(0f).toDp() }
        Text(
            (names.getOrNull(index) ?: "") + if (armed) "  •  lepas untuk buka" else "",
            Modifier.align(Alignment.TopEnd).offset(y = top).padding(end = 56.dp)
                .background(if (armed) SelectBlue else Color(0xEE303030), CircleShape)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            color = Color.White, maxLines = 1, style = MaterialTheme.typography.titleMedium
        )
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
    gridState: LazyGridState = rememberLazyGridState(),
    selection: SelectionState = remember { SelectionState() },
    erasedKeys: Set<String> = emptySet(),
    onRestore: ((List<Media>) -> Unit)? = null,
    showErased: Boolean = false,
    onShowErased: ((Boolean) -> Unit)? = null
) {
    SelectionPrune(selection, items)
    val scope = rememberCoroutineScope()
    var sort by remember { mutableStateOf(runCatching { Sort.valueOf(store.albumSort) }.getOrDefault(Sort.NEWEST)) }
    var separators by remember { mutableStateOf(store.albumSeparators) }
    var menu by remember { mutableStateOf(false) }
    val sorted = remember(items, sort) { items.sortedFor(sort) }
    val dateSort = sort == Sort.NEWEST || sort == Sort.OLDEST
    val bySize = sort == Sort.LARGEST || sort == Sort.SMALLEST

    Column(Modifier.fillMaxSize()) {
        ScreenBar(
            if (selection.active) "${selection.keys.size} dipilih" else name,
            countText(items, erasedKeys), onBack
        ) {
            if (selection.active) {
                SelectionActions(selection, items, onErase, onClip, favs, onFav, onRestore = onRestore)
            } else {
                if (clipboard != null) {
                    IconButton(onClick = onPaste) { Icon(Icons.Default.ContentPaste, "Tempel di sini") }
                }
                SwipeButton(onSwipe)
            }
            SelectButton(selection, sorted, erasedKeys)
            SortMenuButton(Sort.entries, sort, { it.label }) {
                if (it != sort) { sort = it; store.albumSort = it.name; resetGridTop(gridState, scope) }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Tampilan") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (dateSort) "Pembatas tanggal" else "Pembatas tanggal (urut tanggal saja)") },
                        enabled = dateSort,
                        leadingIcon = { Checkbox(checked = separators, onCheckedChange = null, enabled = dateSort) },
                        onClick = { separators = !separators; store.albumSeparators = separators }
                    )
                    BurstMenuItem(colsF) { menu = false }
                    DragStyleMenuItems { menu = false }
                    if (onShowErased != null) {
                        DropdownMenuItem(
                            text = { Text("Tampilkan media erase") },
                            leadingIcon = { Checkbox(checked = showErased, onCheckedChange = null) },
                            onClick = { onShowErased(!showErased); menu = false }
                        )
                    }
                }
            }
        }
        key(sort) {
            MediaGrid(
                sorted, headers = separators && dateSort, showSize = bySize, colsF = colsF,
                onOpen = { m -> onOpen(sorted, m) },
                selection = selection,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                favs = favs,
                state = gridState,
                bySize = bySize,
                erasedKeys = erasedKeys
            )
        }
    }
}


/**
 * Ingatan hasil hitungan grid yang berumur lebih panjang dari komposisinya. [get] mengembalikan hasil lama kalau
 * semua kunci sama (objek dibandingkan dengan identitas, angka/boolean dengan nilai), kalau tidak menghitung ulang.
 * Menyimpan 4 entri terakhir per slot supaya perpindahan antar tab tidak saling menimpa.
 */
private object CellMemo {
    private class Entry(val keys: Array<Any?>, val value: Any?)
    private val slots = HashMap<Int, ArrayList<Entry>>()

    private fun same(a: Any?, b: Any?) = a === b || ((a is Boolean || a is Int || a is Long) && a == b)

    @Suppress("UNCHECKED_CAST")
    fun <T> get(slot: Int, keys: Array<Any?>, compute: () -> T): T {
        val list = slots.getOrPut(slot) { ArrayList() }
        val hit = list.firstOrNull { e -> e.keys.size == keys.size && e.keys.indices.all { same(e.keys[it], keys[it]) } }
        if (hit != null) return hit.value as T
        val v = compute()
        list.add(0, Entry(keys, v))
        while (list.size > 4) list.removeAt(list.size - 1)
        return v
    }
}
