package com.swipebersih.app

import android.app.Activity
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class HomeTab(val label: String, val icon: ImageVector) {
    MEDIA("Foto & Video", Icons.Default.Photo),
    FAV("Favorit", Icons.Default.Star),
    ALBUM("Album", Icons.Default.PhotoAlbum),
    ERASE("Erase", Icons.Default.Delete)
}

/** Isi tab media: semua (default), hanya foto, atau hanya video. */
private enum class MediaFilter(val title: String, val swipeKind: Int) {
    ALL("Foto & Video", 0), PHOTO("Foto", 1), VIDEO("Video", 2)
}

private data class ViewerReq(val list: List<Media>, val startKey: String)

/** kind: 0 semua, 1 foto, 2 video. folder null = semua folder. */
private data class SwipeReq(val kind: Int, val folder: String?, val initialFolder: String? = null)

@Composable
fun App() {
    val context = LocalContext.current
    val store = remember { Store(context) }
    val scope = rememberCoroutineScope()

    var all by remember { mutableStateOf<List<Media>?>(null) }
    var erased by remember { mutableStateOf(store.erased()) }
    var kept by remember { mutableStateOf(store.kept()) }
    var favs by remember { mutableStateOf(store.favs()) }
    var albumSort by remember { mutableStateOf(runCatching { AlbumSort.valueOf(store.albumListSort) }.getOrDefault(AlbumSort.NEWEST)) }
    val albumColsF = remember { mutableFloatStateOf(4f) }
    var tab by remember { mutableStateOf(HomeTab.MEDIA) }
    var filter by remember { mutableStateOf(MediaFilter.ALL) }
    var mediaSep by remember { mutableStateOf(store.mediaSeparators) }
    // Posisi scroll disimpan di sini supaya tidak hilang saat viewer / swipe dibuka lalu ditutup
    val gridStates = remember { mutableMapOf<String, LazyGridState>() }
    fun gridState(key: String): LazyGridState = gridStates.getOrPut(key) { LazyGridState(0, 0) }
    var album by remember { mutableStateOf<String?>(null) }
    var viewer by remember { mutableStateOf<ViewerReq?>(null) }
    var swipe by remember { mutableStateOf<SwipeReq?>(null) }
    var clipboard by remember { mutableStateOf<Clip?>(null) }
    val colsF = remember { mutableFloatStateOf(4f) }
    var mediaSort by remember { mutableStateOf(runCatching { Sort.valueOf(store.mediaSort) }.getOrDefault(Sort.NEWEST)) }
    var favSort by remember { mutableStateOf(runCatching { Sort.valueOf(store.favSort) }.getOrDefault(Sort.NEWEST)) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    fun reportOps(results: List<OpResult>, verb: String) {
        val ok = results.count { it.ok }
        val firstError = results.firstOrNull { it.error != null }?.error
        val text = when {
            ok == results.size && firstError == null -> verb
            ok == results.size -> "$verb. Catatan: $firstError"
            else -> "$verb $ok dari ${results.size} file. Gagal: $firstError"
        }
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }

    fun reload() {
        scope.launch { all = withContext(Dispatchers.IO) { loadMedia(context) } }
    }
    // Muat ulang saat app dibuka lagi (ada foto baru / terhapus di luar app)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reload() }

    fun update(newErased: Set<String>, newKept: Set<String>) {
        erased = newErased
        kept = newKept
        store.save(newErased, newKept)
    }

    // Hapus permanen, dikirim per 500 file ke dialog sistem
    var pending by remember { mutableStateOf<List<Media>>(emptyList()) }
    var request by remember { mutableStateOf<(List<Media>) -> Unit>({}) }
    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val done = pending.take(500).map { it.key }.toSet()
            update(erased - done, kept - done)
            all = all?.filterNot { it.key in done }
            val rest = pending.drop(500)
            if (rest.isEmpty()) pending = emptyList() else request(rest)
        } else {
            pending = emptyList()
        }
    }
    request = { list ->
        pending = list
        val intent = MediaStore.createDeleteRequest(context.contentResolver, list.take(500).map { it.uri })
        deleteLauncher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
    }

    // Pindah (cut): minta izin tulis ke sistem, lalu ubah folder tujuan
    var moving by remember { mutableStateOf<Pair<List<Media>, String>?>(null) }
    val moveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val job = moving
        moving = null
        if (result.resultCode == Activity.RESULT_OK && job != null) {
            scope.launch {
                val snapshot = all ?: emptyList()
                val results = withContext(Dispatchers.IO) {
                    job.first.map { m ->
                        val dest = destRelPath(m, job.second, snapshot)
                        if (dest == null) OpResult(false, "folder tujuan tidak dikenali") else moveMedia(context, m, dest)
                    }
                }
                reportOps(results, "Dipindah")
                clipboard = null
                reload()
            }
        }
    }

    val media = all
    if (media == null) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val existing = remember(media) { media.mapTo(HashSet()) { it.key } as Set<String> }
    // Thumbnail mini untuk grid rapat dibuat/dilanjutkan di latar belakang
    LaunchedEffect(media) { ThumbSheets.sync(context, media) }

    fun paste(folder: String) {
        val c = clipboard ?: return
        val dests = c.items.map { destRelPath(it, folder, media) }
        if (dests.any { it == null }) { toast("Folder tujuan tidak dikenali"); return }
        if (c.items.indices.all { c.items[it].relPath == dests[it] }) { toast("File sudah ada di folder ini"); return }
        if (c.cut) {
            moving = c.items to folder
            val intent = MediaStore.createWriteRequest(context.contentResolver, c.items.map { it.uri })
            moveLauncher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
        } else {
            scope.launch {
                val results = withContext(Dispatchers.IO) {
                    c.items.mapIndexed { i, m -> copyMedia(context, m, dests[i]!!) }
                }
                reportOps(results, "Disalin")
                clipboard = null
                reload()
            }
        }
    }

    fun eraseMany(list: List<Media>) {
        val ks = list.mapTo(HashSet()) { it.key }
        update(erased + ks, kept - ks)
        toast("${list.size} file ditandai Erase")
    }
    fun clipMany(list: List<Media>, cut: Boolean) {
        clipboard = Clip(list, cut)
        toast((if (cut) "Dipotong " else "Disalin ") + "${list.size} file. Buka Album tujuan, ketuk ikon tempel")
    }

    fun setFavs(f: Set<String>) { favs = f; store.saveFavs(f) }
    fun toggleFav(list: List<Media>) {
        val ks = list.mapTo(HashSet()) { it.key }
        if (ks.all { it in favs }) setFavs(favs - ks) else setFavs(favs + ks)
    }
    fun favCopyAll(unmark: Boolean) {
        val list = media.filter { it.key in favs && it.key !in erased }
        scope.launch {
            val results = withContext(Dispatchers.IO) {
                list.map { m -> copyMedia(context, m, destRelPath(m, "Favorite", media)!!) }
            }
            if (unmark) setFavs(favs - list.filterIndexed { i, _ -> results[i].ok }.mapTo(HashSet()) { it.key })
            reportOps(results, "Disalin ke Favorite")
            reload()
        }
    }
    fun favCutAll() {
        val list = media.filter { it.key in favs && it.key !in erased }
        if (list.isEmpty()) return
        moving = list to "Favorite"
        val intent = MediaStore.createWriteRequest(context.contentResolver, list.map { it.uri })
        moveLauncher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
    }

    // Mode swipe (keep / erase)
    val swipeReq = swipe
    if (swipeReq != null) {
        val scoped = remember(media, swipeReq) {
            media.filter {
                (swipeReq.folder == null || it.folder == swipeReq.folder) &&
                    when (swipeReq.kind) { 1 -> !it.isVideo; 2 -> it.isVideo; else -> true }
            }
        }
        SwipeScreen(
            media = scoped, erased = erased, kept = kept, favs = favs, store = store,
            initialFolder = swipeReq.initialFolder,
            onMark = { e, k -> update(e, k) },
            onFavs = { f -> setFavs(f) },
            onExit = { swipe = null },
            onOpenErase = { swipe = null; viewer = null; tab = HomeTab.ERASE }
        )
        return
    }

    // Viewer layar penuh
    val v = viewer
    if (v != null) {
        FullViewer(
            snapshot = v.list, startKey = v.startKey, existing = existing, erased = erased, store = store,
            onClose = { LastViewed.commit(); viewer = null },
            onPage = { LastViewed.report(it) },
            onErase = { m -> update(erased + m.key, kept - m.key) },
            onRestore = { k -> update(erased - k, kept) },
            favs = favs, onFav = { m -> toggleFav(listOf(m)) },
            onCopy = { m -> clipboard = Clip(listOf(m), false); toast("Disalin. Buka Album tujuan, ketuk ikon tempel") },
            onCut = { m -> clipboard = Clip(listOf(m), true); toast("Dipotong. Buka Album tujuan, ketuk ikon tempel") }
        )
        return
    }

    // Penanda foto terakhir dilihat hanya berlaku untuk grid yang tampil tepat setelah viewer ditutup
    LaunchedEffect(Unit) { LastViewed.clear() }

    // Item yang ditandai erase disembunyikan dari galeri (ada di tab Erase)
    val visible = remember(media, erased) { media.filter { it.key !in erased } }
    val sortedAll = remember(visible) { visible.sortedByDescending { it.date } }
    val photos = remember(sortedAll) { sortedAll.filter { !it.isVideo } }
    val videos = remember(sortedAll) { sortedAll.filter { it.isVideo } }
    val albums = remember(visible) {
        visible.groupBy { it.folder }
            .map { (name, list) -> AlbumInfo(name, list.maxByOrNull { it.date }!!, list.size, list.sumOf { it.size }) }
            .sortedByDescending { it.cover.date }
    }

    BackHandler(enabled = tab == HomeTab.ALBUM && album != null) { album = null }

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                HomeTab.MEDIA -> {
                    val list = when (filter) {
                        MediaFilter.ALL -> sortedAll
                        MediaFilter.PHOTO -> photos
                        MediaFilter.VIDEO -> videos
                    }
                    MediaTab(
                        filter.title, list, colsF,
                        onOpen = { l, m -> viewer = ViewerReq(l, m.key) },
                        onSwipe = { swipe = SwipeReq(filter.swipeKind, null) },
                        favs = favs, onFav = { l -> toggleFav(l) },
                        onErase = { l -> eraseMany(l) },
                        onClip = { l, cut -> clipMany(l, cut) },
                        sort = mediaSort,
                        onSort = { mediaSort = it; store.mediaSort = it.name },
                        separators = mediaSep,
                        onSeparators = { mediaSep = it; store.mediaSeparators = it },
                        gridState = gridState("media:" + filter.name)
                    )
                }
                HomeTab.FAV -> FavoriteScreen(
                    items = visible.filter { it.key in favs }.sortedByDescending { it.date },
                    favs = favs, store = store, colsF = colsF, albumColsF = albumColsF,
                    albumSort = albumSort, onAlbumSort = { albumSort = it; store.albumListSort = it.name },
                    sort = favSort, onSort = { favSort = it; store.favSort = it.name },
                    onOpen = { list, m -> viewer = ViewerReq(list, m.key) },
                    onSwipe = { swipe = SwipeReq(0, null) },
                    onErase = { list -> eraseMany(list) },
                    onClip = { list, cut -> clipMany(list, cut) },
                    onFav = { l -> toggleFav(l) },
                    onCopyAll = { u -> favCopyAll(u) },
                    onCutAll = { favCutAll() },
                    gridState = gridState("fav"),
                    albumGridState = gridState("favAlbums")
                )
                HomeTab.ALBUM -> {
                    val name = album
                    val inAlbum = if (name == null) emptyList() else visible.filter { it.folder == name }
                    if (name == null) {
                        AlbumList(
                            albums, clipboard, albumColsF, albumSort,
                            onSort = { albumSort = it; store.albumListSort = it.name },
                            onOpen = { album = it },
                            onPaste = { paste(it) },
                            onCancelClip = { clipboard = null },
                            gridState = gridState("albums")
                        )
                    } else if (inAlbum.isEmpty()) {
                        LaunchedEffect(Unit) { album = null }
                    } else {
                        AlbumDetail(
                            name = name, items = inAlbum, store = store, colsF = colsF, clipboard = clipboard,
                            onBack = { album = null },
                            onOpen = { list, m -> viewer = ViewerReq(list, m.key) },
                            onSwipe = { swipe = SwipeReq(0, null, name) },
                            favs = favs, onFav = { l -> toggleFav(l) },
                            onPaste = { paste(name) },
                            onErase = { list -> eraseMany(list) },
                            onClip = { list, cut -> clipMany(list, cut) },
                            gridState = gridState("album:" + name)
                        )
                    }
                }
                HomeTab.ERASE -> TrashScreen(
                    items = media.filter { it.key in erased },
                    onBack = null,
                    onRestore = { keys -> update(erased - keys, kept) },
                    onDelete = { list -> if (list.isNotEmpty()) request(list) }
                )
            }
        }
        HomeBar(
            tab = tab, filter = filter, erasedCount = erased.size,
            onVideo = {
                // di tampilan video saja: ketuk lagi = kembali ke semua
                filter = if (tab == HomeTab.MEDIA && filter == MediaFilter.VIDEO) MediaFilter.ALL else MediaFilter.VIDEO
                tab = HomeTab.MEDIA
            },
            onPhoto = {
                filter = if (tab == HomeTab.MEDIA && filter == MediaFilter.PHOTO) MediaFilter.ALL else MediaFilter.PHOTO
                tab = HomeTab.MEDIA
            },
            onTab = { t ->
                if (t == HomeTab.ALBUM && tab == HomeTab.ALBUM) album = null
                tab = t
            }
        )
    }
}

/**
 * Bar bawah. Foto dan Video berbagi satu latar bulat saat tampilannya "semua";
 * kalau salah satu dipilih, latar bulat hanya di tombol itu.
 */
@Composable
private fun HomeBar(
    tab: HomeTab,
    filter: MediaFilter,
    erasedCount: Int,
    onVideo: () -> Unit,
    onPhoto: () -> Unit,
    onTab: (HomeTab) -> Unit
) {
    val onMedia = tab == HomeTab.MEDIA
    val merged = onMedia && filter == MediaFilter.ALL
    NavigationBar {
        BarItem(
            Icons.Default.Videocam, "Video", Modifier.weight(1f),
            selected = onMedia && filter != MediaFilter.PHOTO, side = -1, merged = merged, onClick = onVideo
        )
        BarItem(
            Icons.Default.Photo, "Foto", Modifier.weight(1f),
            selected = onMedia && filter != MediaFilter.VIDEO, side = 1, merged = merged, onClick = onPhoto
        )
        BarItem(
            Icons.Default.Star, "Favorit", Modifier.weight(1f),
            selected = tab == HomeTab.FAV, onClick = { onTab(HomeTab.FAV) }
        )
        BarItem(
            Icons.Default.PhotoAlbum, "Album", Modifier.weight(1f),
            selected = tab == HomeTab.ALBUM, onClick = { onTab(HomeTab.ALBUM) }
        )
        BarItem(
            Icons.Default.Delete, "Erase", Modifier.weight(1f),
            selected = tab == HomeTab.ERASE, badge = erasedCount, onClick = { onTab(HomeTab.ERASE) }
        )
    }
}

/**
 * Satu tombol bar bawah. [side] -1 / 1 = bagian kiri / kanan dari pasangan Video-Foto: saat [merged],
 * latar bulatnya diperpanjang ke tombol sebelahnya sehingga tampak menyatu jadi satu.
 */
@Composable
private fun BarItem(
    icon: ImageVector,
    label: String,
    modifier: Modifier,
    selected: Boolean,
    side: Int = 0,
    merged: Boolean = false,
    badge: Int = 0,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val pillColor = cs.secondaryContainer
    val sel by animateFloatAsState(if (selected) 1f else 0f, label = "pillAlpha")
    val grow by animateFloatAsState(if (merged) 1f else 0f, label = "pillGrow")
    val iconTint = if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant
    val labelTint = if (selected) cs.onSurface else cs.onSurfaceVariant

    Column(
        modifier.defaultMinSize(minHeight = 80.dp).selectable(selected = selected, role = Role.Tab, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier.fillMaxWidth().height(32.dp).drawBehind {
                if (sel > 0.01f) {
                    val cx = size.width / 2f
                    val half = 32.dp.toPx()
                    val over = 16.dp.toPx()
                    var l = cx - half
                    var r = cx + half
                    if (side < 0) r += (size.width + over - r) * grow
                    if (side > 0) l += (-over - l) * grow
                    drawRoundRect(
                        pillColor.copy(alpha = sel), Offset(l, 0f), Size(r - l, size.height),
                        CornerRadius(size.height / 2f)
                    )
                }
            },
            contentAlignment = Alignment.Center
        ) {
            if (badge > 0) {
                BadgedBox(badge = { Badge { Text("$badge") } }) { Icon(icon, label, tint = iconTint) }
            } else {
                Icon(icon, label, tint = iconTint)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = labelTint, maxLines = 1, overflow = TextOverflow.Clip)
    }
}
