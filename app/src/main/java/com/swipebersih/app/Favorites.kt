package com.swipebersih.app

import androidx.activity.compose.BackHandler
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

private enum class FavConfirm { COPY_UNMARK, CUT }

/**
 * Tab Favorit: kumpulan media yang ditandai bintang (geser ke bawah di mode swipe).
 * Tampilan: pembatas "tanggal • folder" atau daftar album. Dari menu titik tiga, seluruh isi bisa
 * disalin / dipindah ke folder Favorite.
 */
@Composable
fun FavoriteScreen(
    items: List<Media>,
    /** Keterangan filter Video / Foto yang aktif (null = semua); hanya untuk judul dan pesan kosong. */
    filterLabel: String? = null,
    favs: Set<String>,
    store: Store,
    colsF: MutableFloatState,
    albumColsF: MutableFloatState,
    albumSort: AlbumSort,
    onAlbumSort: (AlbumSort) -> Unit,
    onOpen: (List<Media>, Media) -> Unit,
    onSwipe: () -> Unit,
    onErase: (List<Media>) -> Unit,
    onClip: (List<Media>, Boolean) -> Unit,
    onFav: (List<Media>) -> Unit,
    onCopyAll: (Boolean) -> Unit,
    onCutAll: () -> Unit,
    gridState: LazyGridState = rememberLazyGridState(),
    albumGridState: LazyGridState = rememberLazyGridState(),
    selection: SelectionState = remember { SelectionState() }
) {
    var albumView by remember { mutableStateOf(store.favAlbumView) }
    var openAlbum by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<FavConfirm?>(null) }
    SelectionPrune(selection, items)
    BackHandler(enabled = albumView && openAlbum != null && !selection.active) { openAlbum = null; gridState.requestScrollToItem(0) }

    val albums = remember(items) {
        items.groupBy { it.folder }
            .map { (n, l) -> AlbumInfo(n, l.maxByOrNull { it.date }!!, l.size, l.sumOf { it.size }) }
    }
    val scope = rememberCoroutineScope()
    var sort by remember {
        mutableStateOf(runCatching { Sort.valueOf(store.favSort) }.getOrDefault(Sort.NEWEST).takeIf { it in GallerySorts } ?: Sort.NEWEST)
    }
    val sortedItems = remember(items, sort) { items.sortedFor(sort) }
    val shown = if (albumView && openAlbum != null) sortedItems.filter { it.folder == openAlbum } else sortedItems
    val none = items.isEmpty()

    val menuContent: @Composable RowScope.() -> Unit = {
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Menu favorit") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text("Tampilan: pembatas") },
                    leadingIcon = { if (!albumView) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                    onClick = { albumView = false; openAlbum = null; gridState.requestScrollToItem(0); store.favAlbumView = false; menu = false }
                )
                DropdownMenuItem(
                    text = { Text("Tampilan: album") },
                    leadingIcon = { if (albumView) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                    onClick = { albumView = true; openAlbum = null; gridState.requestScrollToItem(0); store.favAlbumView = true; menu = false }
                )
                BurstMenuItem(colsF) { menu = false }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Salin semua ke folder Favorite") }, enabled = !none,
                    leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                    onClick = { menu = false; onCopyAll(false) }
                )
                DropdownMenuItem(
                    text = { Text("Salin semua & hapus tanda favorit") }, enabled = !none,
                    leadingIcon = { Icon(Icons.Default.StarBorder, null) },
                    onClick = { menu = false; confirm = FavConfirm.COPY_UNMARK }
                )
                DropdownMenuItem(
                    text = { Text("Pindah semua ke folder Favorite") }, enabled = !none,
                    leadingIcon = { Icon(Icons.Default.ContentCut, null) },
                    onClick = { menu = false; confirm = FavConfirm.CUT }
                )
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (albumView && openAlbum == null) {
            AlbumList(
                albums = albums, clipboard = null, colsF = albumColsF, sort = albumSort, onSort = onAlbumSort,
                onOpen = { openAlbum = it; gridState.requestScrollToItem(0) }, onPaste = {}, onCancelClip = {},
                title = filterLabel?.let { "Favorit • $it" } ?: "Favorit", barActions = menuContent, gridState = albumGridState
            )
        } else {
            ScreenBar(
                if (selection.active) "${selection.keys.size} dipilih"
                else (openAlbum ?: filterLabel?.let { "Favorit • $it" } ?: "Favorit"),
                "${shown.size} • ${sizeText(shown.sumOf { it.size })}",
                onBack = if (albumView && openAlbum != null) ({ openAlbum = null; gridState.requestScrollToItem(0) }) else null
            ) {
                if (selection.active) SelectionActions(selection, shown, onErase, onClip, favs, onFav)
                else SwipeButton(onSwipe)
                SelectButton(selection, shown)
                SortMenuButton(GallerySorts, sort, { it.label }) {
                    if (it != sort) { sort = it; store.favSort = it.name; resetGridTop(gridState, scope) }
                }
                menuContent()
            }
            if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Text(
                        if (filterLabel != null) "Tidak ada favorit untuk filter $filterLabel. Ketuk tombol di bar bawah untuk mengubah."
                        else "Belum ada favorit. Di mode Swipe, geser foto ke bawah.",
                        Modifier.padding(24.dp)
                    )
                }
            } else {
                key(sort) {
                    MediaGrid(
                        shown, headers = sort.isByDate(), showSize = sort.isBySize(), colsF = colsF,
                        onOpen = { m -> onOpen(shown, m) }, selection = selection,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        favs = favs, headerFolder = !albumView, state = gridState, bySize = sort.isBySize()
                    )
                }
            }
        }
    }

    confirm?.let { c ->
        val copy = c == FavConfirm.COPY_UNMARK
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (copy) "Salin dan hapus tanda favorit?" else "Pindahkan semua favorit?") },
            text = {
                Text(
                    if (copy) "${items.size} file disalin ke folder Favorite (Pictures/Favorite untuk foto, Movies/Favorite untuk video), lalu tanda favoritnya dihapus."
                    else "${items.size} file dipindahkan ke folder Favorite (Pictures/Favorite untuk foto, Movies/Favorite untuk video). File asli tidak tertinggal di folder lama."
                )
            },
            confirmButton = {
                TextButton(onClick = { confirm = null; if (copy) onCopyAll(true) else onCutAll() }) {
                    Text(if (copy) "Salin" else "Pindahkan", color = Color(0xFFFFC107))
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Batal") } }
        )
    }
}
