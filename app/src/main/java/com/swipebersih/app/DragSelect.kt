package com.swipebersih.app

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Gaya seret-pilih di mode select:
 * - [BOX]: kotak seleksi seperti di Windows (semua media yang tersentuh kotak dari titik awal sampai jari).
 * - [RANGE]: urut index seperti galeri Android umumnya (semua media berurutan dari media awal sampai media di bawah jari).
 */
enum class DragSelectStyle { BOX, RANGE }

/** Pilihan gaya seret-pilih, disimpan di SharedPreferences "ui_prefs". */
internal object DragSelectPrefs {
    private const val FILE = "ui_prefs"
    private const val KEY = "drag_select_style"
    private var loaded = false

    var style by mutableStateOf(DragSelectStyle.BOX)
        private set

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val name = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
        style = runCatching { DragSelectStyle.valueOf(name ?: "") }.getOrDefault(DragSelectStyle.BOX)
    }

    fun set(ctx: Context, s: DragSelectStyle) {
        loaded = true
        style = s
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, s.name).apply()
    }
}

/** Dua pilihan gaya seret-pilih untuk menu titik tiga. Panggil di dalam DropdownMenu. */
@Composable
internal fun DragStyleMenuItems(onDone: () -> Unit = {}) {
    val ctx = LocalContext.current
    DragSelectPrefs.load(ctx)
    val cur = DragSelectPrefs.style
    Text(
        "Gaya seret-pilih",
        Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    DropdownMenuItem(
        text = { Text("Mode kotak (area)") },
        leadingIcon = { RadioButton(selected = cur == DragSelectStyle.BOX, onClick = null) },
        onClick = { DragSelectPrefs.set(ctx, DragSelectStyle.BOX); onDone() }
    )
    DropdownMenuItem(
        text = { Text("Mode urut tanggal (rentang)") },
        leadingIcon = { RadioButton(selected = cur == DragSelectStyle.RANGE, onClick = null) },
        onClick = { DragSelectPrefs.set(ctx, DragSelectStyle.RANGE); onDone() }
    )
}

// ---- tahan lalu geser ----

internal const val HoldLong = 0   // jari bertahan selama waktu tahan tanpa bergeser
internal const val HoldUp = 1     // jari diangkat sebelum waktu tahan habis (ketukan biasa)
internal const val HoldMoved = 2  // jari bergeser melewati slop sebelum waktu tahan habis (scroll / geser)
internal const val HoldMulti = 3  // jari kedua menyentuh (cubit zoom)

/** Tunggu sampai jari [down] ditahan, diangkat, bergeser, atau ada jari kedua. Tidak mengonsumsi event. */
internal suspend fun AwaitPointerEventScope.awaitHold(down: PointerInputChange, slop: Float, timeoutMs: Long): Int {
    var out = -1
    withTimeoutOrNull(timeoutMs) {
        while (out < 0) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            if (ev.changes.count { it.pressed } > 1) {
                out = HoldMulti
            } else {
                val c = ev.changes.firstOrNull { it.id == down.id }
                if (c == null) out = HoldMulti
                else if (!c.pressed) out = HoldUp
                else if ((c.position - down.position).getDistance() > slop) out = HoldMoved
            }
        }
    }
    return if (out < 0) HoldLong else out
}

// ---- mesin seret-pilih (dipakai grid biasa di Gallery.kt dan grid rapat di CoarseGrid.kt) ----

/** Cara grid menjawab pertanyaan mesin seret-pilih. Semua koordinat = koordinat layar di dalam grid. */
internal interface DragHost {
    /** Indeks sel yang bisa dipilih (tile / grup burst) di titik, atau -1 (celah, pembatas, kosong). */
    fun cellAt(x: Float, y: Float): Int

    /** Key media milik sel [i] (kosong kalau sel itu tidak bisa dipilih). */
    fun keysOfCell(i: Int): List<String>

    /** Mode kotak: [hit] = key yang tersentuh [rect], [visible] = semua key yang sedang tampil. */
    fun boxQuery(rect: Rect, hit: MutableSet<String>, visible: MutableSet<String>)

    /** Gulir maju [dy] piksel (negatif = mundur). Mengembalikan jarak yang benar-benar tergulir (positif = maju). */
    suspend fun scrollForward(dy: Float): Float
}

/**
 * Satu sesi seret-pilih. [begin] dipanggil saat gerakan dimulai (jari menahan media, atau mulai menggeser di mode
 * select), [move] tiap jari bergerak, [finish] saat selesai. Dekat tepi atas / bawah layar grid ikut menggulir.
 * Jenis pilihan (media erase vs biasa) tidak dicampur, sama seperti sebelumnya.
 */
internal class DragSelector(
    private val selection: SelectionState,
    private val host: DragHost,
    private val scope: CoroutineScope,
    private val onMarquee: (Rect?) -> Unit
) {
    private var style = DragSelectStyle.BOX
    private var base: Set<String> = emptySet()
    private var addMode = true
    private var dragKind: Boolean? = null

    // mode kotak
    private var anchorX = 0f
    private var startY = 0f
    private var scrolled = 0f
    private var rectSet: Set<String> = emptySet()

    // mode rentang
    private var anchorCell = -1
    private var curCell = -1
    private var lastA = -2
    private var lastC = -2

    private var curX = 0f
    private var curY = 0f
    private var viewH = 0f
    private var edge = 0f
    private var job: Job? = null

    /**
     * [x], [y] = titik awal. [forceAdd] = true: selalu memilih (media yang ditahan baru saja dipilih);
     * false: kalau titik awal ada di media yang sudah terpilih, gerakan ini melepas pilihan.
     */
    fun begin(style: DragSelectStyle, x: Float, y: Float, viewH: Float, edge: Float, forceAdd: Boolean) {
        job?.cancel()
        this.style = style
        this.viewH = viewH
        this.edge = edge
        base = selection.keys
        val cell = host.cellAt(x, y)
        val keys = if (cell >= 0) host.keysOfCell(cell) else emptyList()
        addMode = forceAdd || keys.isEmpty() || !keys.all { it in base }
        dragKind = selection.kindErased ?: keys.firstOrNull()?.let { it in selection.erasedKeys }
        anchorX = x
        startY = y
        scrolled = 0f
        rectSet = emptySet()
        anchorCell = cell
        curCell = cell
        lastA = -2
        lastC = -2
        curX = x
        curY = y
        val e = edge
        val h = viewH
        job = scope.launch {
            while (true) {
                delay(16)
                val dy = when {
                    curY < e -> -(e - curY) / e * 28f
                    curY > h - e -> (curY - (h - e)) / e * 28f
                    else -> 0f
                }
                if (dy != 0f) {
                    scrolled += host.scrollForward(dy)
                    update(force = true)
                }
            }
        }
        update(force = true)
    }

    fun move(x: Float, y: Float) {
        curX = x
        curY = y
        update(force = false)
    }

    fun finish() {
        job?.cancel()
        job = null
        onMarquee(null)
    }

    private fun update(force: Boolean) {
        if (style == DragSelectStyle.BOX) updateBox() else updateRange(force)
    }

    private fun kindFilter(keys: Collection<String>): Set<String> {
        val kind = dragKind ?: keys.firstOrNull()?.let { it in selection.erasedKeys }?.also { dragKind = it }
        return if (kind == null) keys.toSet() else keys.filterTo(HashSet()) { (it in selection.erasedKeys) == kind }
    }

    private fun updateBox() {
        val ay = startY - scrolled
        val rect = Rect(minOf(anchorX, curX), minOf(ay, curY), maxOf(anchorX, curX), maxOf(ay, curY))
        onMarquee(rect)
        val hit = HashSet<String>()
        val vis = HashSet<String>()
        host.boxQuery(rect, hit, vis)
        // item di luar layar tetap seperti sebelumnya
        rectSet = (rectSet - vis) + kindFilter(hit)
        selection.keys = if (addMode) base + rectSet else base - rectSet
    }

    private fun updateRange(force: Boolean) {
        onMarquee(null)
        val c = host.cellAt(curX, curY)
        if (c >= 0) {
            if (anchorCell < 0) {
                // mulai dari celah / pembatas: media pertama yang tersentuh jadi titik awal
                anchorCell = c
                val ks = host.keysOfCell(c)
                addMode = ks.isEmpty() || !ks.all { it in base }
            }
            curCell = c
        }
        if (anchorCell < 0 || curCell < 0) return
        if (!force && anchorCell == lastA && curCell == lastC) return
        lastA = anchorCell
        lastC = curCell
        val ks = ArrayList<String>()
        for (i in minOf(anchorCell, curCell)..maxOf(anchorCell, curCell)) ks += host.keysOfCell(i)
        val rg = kindFilter(ks)
        selection.keys = if (addMode) base + rg else base - rg
    }
}
