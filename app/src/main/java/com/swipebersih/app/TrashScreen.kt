package com.swipebersih.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Warna tombol restore (pengganti tombol sampah merah di tab Erase). */
val RestoreColor = Color(0xFF43A047)

/** Batas zoom-out tab Erase: 1 sampai 6 kolom (tidak memakai thumbnail mini grid rapat). */
const val EraseMaxCols = 6

/** Urutan tab Erase: berdasarkan kapan media ditandai erase, atau ukuran file. */
enum class EraseSort(val label: String, val byDate: Boolean) {
    ADDED_NEWEST("Masuk erase: terbaru", true),
    ADDED_OLDEST("Masuk erase: terlama", true),
    LARGEST("Ukuran: terbesar", false),
    SMALLEST("Ukuran: terkecil", false)
}

/**
 * Tab Erase: tampilan sama dengan tab Foto & Video (grid, cubit zoom 1-6 kolom, ketuk = preview, tahan = select,
 * tombol Select, pembatas tanggal), tapi tombol sampah menjadi restore hijau dengan panah melingkar. Tiap media
 * punya ceklis untuk memilih. Hapus permanen ada di tombol merah (semua, atau yang terpilih).
 * [items] sudah disaring filter Video / Foto dari bar bawah.
 */
@Composable
fun EraseTab(
    items: List<Media>,
    filterLabel: String?,
    erasedAt: Map<String, Long>,
    colsF: MutableFloatState,
    store: Store,
    onOpen: (List<Media>, Media) -> Unit,
    onRestore: (List<Media>) -> Unit,
    onDelete: (List<Media>) -> Unit,
    gridState: LazyGridState = rememberLazyGridState(),
    /** Dibuat di App supaya pilihan (ceklis) tidak hilang saat membuka preview lalu kembali. */
    selection: SelectionState = remember { SelectionState() }
) {
    SelectionPrune(selection, items)
    val scope = rememberCoroutineScope()
    var sort by remember {
        mutableStateOf(runCatching { EraseSort.valueOf(store.eraseSort) }.getOrDefault(EraseSort.ADDED_NEWEST))
    }
    var separators by remember { mutableStateOf(store.eraseSeparators) }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<List<Media>?>(null) }
    var confirmRestoreAll by remember { mutableStateOf(false) }

    // media lama (ditandai sebelum ada pencatatan waktu) memakai tanggal medianya
    val sorted = remember(items, sort, erasedAt) {
        when (sort) {
            EraseSort.ADDED_NEWEST -> items.sortedByDescending { erasedAt[it.key] ?: it.date }
            EraseSort.ADDED_OLDEST -> items.sortedBy { erasedAt[it.key] ?: it.date }
            EraseSort.LARGEST -> items.sortedByDescending { it.size }
            EraseSort.SMALLEST -> items.sortedBy { it.size }
        }
    }
    val dateOf = remember(erasedAt) { { m: Media -> erasedAt[m.key] ?: m.date } }
    val dim = LocalContentColor.current.copy(alpha = 0.38f)

    Column(Modifier.fillMaxSize()) {
        ScreenBar(
            if (selection.active) "${selection.keys.size} dipilih" else "Erase" + (filterLabel?.let { " • $it" } ?: ""),
            "${items.size} • ${sizeText(items.sumOf { it.size })}"
        ) {
            if (selection.active) {
                // di tab Erase tidak ada favorit / salin / potong; restore terpilih langsung tanpa konfirmasi
                SelectionActions(
                    selection, sorted, onErase = onRestore, onClip = null,
                    restore = true, onDeleteForever = { confirm = it }
                )
            } else {
                // tanpa pilihan, restore dan hapus berlaku untuk semua yang tampil
                // restore SEMUA minta konfirmasi (satuan / terpilih tidak)
                IconButton(onClick = { confirmRestoreAll = true }, enabled = sorted.isNotEmpty()) {
                    Icon(Icons.Default.Replay, "Restore semua", tint = if (sorted.isEmpty()) dim else RestoreColor)
                }
                IconButton(onClick = { confirm = sorted }, enabled = sorted.isNotEmpty()) {
                    Icon(Icons.Default.DeleteForever, "Hapus permanen semua", tint = if (sorted.isEmpty()) dim else EraseColor)
                }
            }
            SelectButton(selection, sorted)
            SortMenuButton(EraseSort.entries, sort, { it.label }) { s ->
                if (s != sort) {
                    sort = s
                    store.eraseSort = s.name
                    resetGridTop(gridState, scope)
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Tampilan") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (sort.byDate) "Pembatas tanggal" else "Pembatas tanggal (urut tanggal saja)") },
                        enabled = sort.byDate,
                        leadingIcon = { Checkbox(checked = separators, onCheckedChange = null, enabled = sort.byDate) },
                        onClick = { separators = !separators; store.eraseSeparators = separators; menu = false }
                    )
                }
            }
        }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(
                    if (filterLabel != null) "Tidak ada $filterLabel di Erase" else "Belum ada media yang ditandai erase",
                    Modifier.padding(24.dp)
                )
            }
        } else {
            key(sort) {
                MediaGrid(
                    sorted, headers = separators && sort.byDate, showSize = true, colsF = colsF,
                    onOpen = { m -> onOpen(sorted, m) }, selection = selection,
                    modifier = Modifier.weight(1f).fillMaxWidth(), state = gridState,
                    maxCols = EraseMaxCols, showChecks = true, checksAlways = true, dateOf = dateOf,
                    bySize = !sort.byDate
                )
            }
        }
    }

    if (confirmRestoreAll) {
        AlertDialog(
            onDismissRequest = { confirmRestoreAll = false },
            title = { Text("Restore semua?") },
            text = { Text("${sorted.size} file (${sizeText(sorted.sumOf { it.size })}) akan dikembalikan ke galeri.") },
            confirmButton = {
                TextButton(onClick = { confirmRestoreAll = false; onRestore(sorted); selection.exit() }) {
                    Text("Ya, restore", color = RestoreColor)
                }
            },
            dismissButton = { TextButton(onClick = { confirmRestoreAll = false }) { Text("Batal") } }
        )
    }

    confirm?.let { all ->
        // Mode Viewer: selama masih ada yang belum di .trash, hanya itu yang diproses
        val live = all.filter { it.key !in Remote.trashed }
        val target = if (Remote.active && live.isNotEmpty()) live else all
        val toBin = Remote.active && live.isNotEmpty()
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (toBin) "Pindahkan ke trash?" else "Hapus permanen?") },
            text = {
                Text("${target.size} file (${sizeText(target.sumOf { it.size })}) " +
                    if (toBin) "akan dipindah ke folder .trash di laptop." else "akan dihapus dan tidak bisa dikembalikan.")
            },
            confirmButton = {
                TextButton(onClick = { confirm = null; onDelete(target); selection.exit() }) {
                    Text(if (toBin) "Pindahkan" else "Ya, hapus", color = EraseColor)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Batal") } }
        )
    }
}
