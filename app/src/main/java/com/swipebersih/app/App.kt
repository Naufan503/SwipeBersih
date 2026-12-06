package com.swipebersih.app

import android.app.Activity
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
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
    VIDEO("Video", Icons.Default.Videocam),
    PHOTO("Foto", Icons.Default.Photo),
    ALBUM("Album", Icons.Default.PhotoAlbum),
    ERASE("Erase", Icons.Default.Delete)
}

private data class ViewerReq(val list: List<Media>, val startKey: String)

/** kind: 0 semua, 1 foto, 2 video. folder null = semua folder. */
private data class SwipeReq(val kind: Int, val folder: String?)

@Composable
fun App() {
    val context = LocalContext.current
    val store = remember { Store(context) }
    val scope = rememberCoroutineScope()

    var all by remember { mutableStateOf<List<Media>?>(null) }
    var erased by remember { mutableStateOf(store.erased()) }
    var kept by remember { mutableStateOf(store.kept()) }
    var tab by remember { mutableStateOf(HomeTab.PHOTO) }
    var album by remember { mutableStateOf<String?>(null) }
    var viewer by remember { mutableStateOf<ViewerReq?>(null) }
    var swipe by remember { mutableStateOf<SwipeReq?>(null) }
    var clipboard by remember { mutableStateOf<Clip?>(null) }
    val colsF = remember { mutableFloatStateOf(3f) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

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
                val ok = withContext(Dispatchers.IO) { job.first.count { moveMedia(context, it, job.second) } }
                toast(if (ok == job.first.size) "Dipindah" else "Dipindah $ok dari ${job.first.size} file (folder tujuan mungkin tidak mendukung)")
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

    fun paste(folder: String) {
        val c = clipboard ?: return
        val dest = media.firstOrNull { it.folder == folder && it.relPath.isNotBlank() }?.relPath
        if (dest == null) { toast("Folder tujuan tidak dikenali"); return }
        if (c.items.all { it.relPath == dest }) { toast("File sudah ada di folder ini"); return }
        if (c.cut) {
            moving = c.items to dest
            val intent = MediaStore.createWriteRequest(context.contentResolver, c.items.map { it.uri })
            moveLauncher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
        } else {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { c.items.count { copyMedia(context, it, dest) } }
                toast(if (ok == c.items.size) "Disalin" else "Disalin $ok dari ${c.items.size} file (folder tujuan mungkin tidak mendukung)")
                clipboard = null
                reload()
            }
        }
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
            media = scoped, erased = erased, kept = kept, store = store,
            onMark = { e, k -> update(e, k) },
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
            onClose = { viewer = null },
            onErase = { m -> update(erased + m.key, kept - m.key) },
            onRestore = { k -> update(erased - k, kept) },
            onCopy = { m -> clipboard = Clip(listOf(m), false); toast("Disalin. Buka Album tujuan, ketuk ikon tempel") },
            onCut = { m -> clipboard = Clip(listOf(m), true); toast("Dipotong. Buka Album tujuan, ketuk ikon tempel") }
        )
        return
    }

    // Item yang ditandai erase disembunyikan dari galeri (ada di tab Erase)
    val visible = remember(media, erased) { media.filter { it.key !in erased } }
    val photos = remember(visible) { visible.filter { !it.isVideo }.sortedByDescending { it.date } }
    val videos = remember(visible) { visible.filter { it.isVideo }.sortedByDescending { it.date } }
    val albums = remember(visible) {
        visible.groupBy { it.folder }
            .map { (name, list) -> AlbumInfo(name, list.maxByOrNull { it.date }!!, list.size, list.sumOf { it.size }) }
            .sortedByDescending { it.cover.date }
    }

    BackHandler(enabled = tab == HomeTab.ALBUM && album != null) { album = null }

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                HomeTab.PHOTO -> MediaTab(
                    "Foto", photos, colsF,
                    onOpen = { m -> viewer = ViewerReq(photos, m.key) },
                    onSwipe = { swipe = SwipeReq(1, null) }
                )
                HomeTab.VIDEO -> MediaTab(
                    "Video", videos, colsF,
                    onOpen = { m -> viewer = ViewerReq(videos, m.key) },
                    onSwipe = { swipe = SwipeReq(2, null) }
                )
                HomeTab.ALBUM -> {
                    val name = album
                    val inAlbum = if (name == null) emptyList() else visible.filter { it.folder == name }
                    if (name == null) {
                        AlbumList(
                            albums, clipboard,
                            onOpen = { album = it },
                            onPaste = { paste(it) },
                            onCancelClip = { clipboard = null }
                        )
                    } else if (inAlbum.isEmpty()) {
                        LaunchedEffect(Unit) { album = null }
                    } else {
                        AlbumDetail(
                            name = name, items = inAlbum, store = store, colsF = colsF, clipboard = clipboard,
                            onBack = { album = null },
                            onOpen = { list, m -> viewer = ViewerReq(list, m.key) },
                            onSwipe = { swipe = SwipeReq(0, name) },
                            onPaste = { paste(name) }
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
        NavigationBar {
            HomeTab.entries.forEach { t ->
                NavigationBarItem(
                    selected = tab == t,
                    onClick = {
                        if (t == HomeTab.ALBUM && tab == HomeTab.ALBUM) album = null
                        tab = t
                    },
                    icon = {
                        if (t == HomeTab.ERASE && erased.isNotEmpty()) {
                            BadgedBox(badge = { Badge { Text("${erased.size}") } }) { Icon(t.icon, t.label) }
                        } else {
                            Icon(t.icon, t.label)
                        }
                    },
                    label = { Text(t.label) }
                )
            }
        }
    }
}
