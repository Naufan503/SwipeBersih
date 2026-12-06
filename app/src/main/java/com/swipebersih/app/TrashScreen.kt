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
import kotlinx.coroutines.launch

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
    favs: Set<String>,
    onOpen: (List<Media>, Media) -> Unit,
    onRestore: (List<Media>) -> Unit,
    onDelete: (List<Media>) -> Unit,
    onClip: (List<Media>, Boolean) -> Unit,
    onFav: (List<Media>) -> Unit,
    gridState: LazyGridState = rememberLazyGridState()
) {
    val selection = remember { SelectionState() }
    SelectionPrune(selection, items)
    val scope = rememberCoroutineScope()
    var sort by remember {
        mutableStateOf(runCatching { EraseSort.valueOf(store.eraseSort) }.getOrDefault(EraseSort.ADDED_NEWEST))
    }
    var separators by remember { mutableStateOf(store.eraseSeparators) }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<List<Media>?>(null) }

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
                SelectionActions(
                    selection, sorted, onRestore, onClip, favs, onFav,
                    restore = true, onDeleteForever = { confirm = it }
                )
            } else {
                // tanpa pilihan, restore dan hapus berlaku untuk semua yang tampil
                IconButton(onClick = { onRestore(sorted) }, enabled = sorted.isNotEmpty()) {
                    Icon(Icons.Default.Replay, "Restore semua", tint = if (sorted.isEmpty()) dim else RestoreColor)
                }
                IconButton(onClick = { confirm = sorted }, enabled = sorted.isNotEmpty()) {
                    Icon(Icons.Default.DeleteForever, "Hapus permanen semua", tint = if (sorted.isEmpty()) dim else EraseColor)
                }
            }
            SelectButton(selection, sorted)
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Tampilan") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    EraseSort.entries.forEach { s ->
                        DropdownMenuItem(
                            text = { Text(s.label) },
                            leadingIcon = { if (s == sort) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                            onClick = {
                                sort = s
                                store.eraseSort = s.name
                                menu = false
                                scope.launch { gridState.scrollToItem(0) }
                            }
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Pembatas tanggal") },
                        enabled = sort.byDate,
                        leadingIcon = { Checkbox(checked = separators, onCheckedChange = null) },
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
            MediaGrid(
                sorted, headers = separators && sort.byDate, showSize = true, colsF = colsF,
                onOpen = { m -> onOpen(sorted, m) }, selection = selection,
                modifier = Modifier.weight(1f).fillMaxWidth(), favs = favs, state = gridState,
                maxCols = EraseMaxCols, showChecks = true, dateOf = dateOf
            )
        }
    }

    confirm?.let { target ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Hapus permanen?") },
            text = {
                Text("${target.size} file (${sizeText(target.sumOf { it.size })}) akan dihapus dan tidak bisa dikembalikan.")
            },
            confirmButton = {
                TextButton(onClick = { confirm = null; onDelete(target); selection.exit() }) {
                    Text("Ya, hapus", color = EraseColor)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Batal") } }
        )
    }
}
