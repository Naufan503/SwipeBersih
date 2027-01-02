@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.swipebersih.app

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.layout.layout
import android.content.res.Configuration
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animate
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlinx.coroutines.delay
import kotlin.math.abs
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
    ALL("Foto & Video", 0), PHOTO("Foto", 1), VIDEO("Video", 2);

    /** Apakah [m] lolos filter. Filter dari tombol Video / Foto ini dipakai juga oleh Favorit dan Album. */
    fun accepts(m: Media): Boolean = when (this) {
        ALL -> true
        PHOTO -> !m.isVideo
        VIDEO -> m.isVideo
    }

    /** Keterangan untuk judul layar, null saat semua. */
    val tag: String? get() = if (this == ALL) null else title
}

private data class ViewerReq(val list: List<Media>, val startKey: String, val restore: Boolean = false)

/** kind: 0 semua, 1 foto, 2 video. folder null = semua folder. */
private data class SwipeReq(val kind: Int, val folder: String?, val initialFolder: String? = null)

@Composable
fun App(header: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    val store = remember { Store(context) }
    val scope = rememberCoroutineScope()

    val pick = LocalPick.current
    // Mode Viewer (file di laptop): tidak membaca / menulis cache sesi galeri HP
    val remote = Remote.active
    // Sesi terakhir: kalau app ditutup saat berada di dalam sebuah folder album, buka lagi folder itu.
    // Selain itu (Foto & Video, Favorit, daftar Album, Erase) = tampilan default Foto & Video. Mode pilih selalu default.
    val restoreFolder = remember { if (pick == null && !remote) store.lastFolder else null }
    val restoreAlbumTab = remember { pick == null && !remote && (store.lastAlbumTab || store.lastFolder != null) }
    // Snapshot layar pertama dari sesi sebelumnya (file kecil di disk): layar tampil tanpa menunggu MediaStore
    val snapshot = remember { if (pick == null && !remote) StartSnapshot.load(context) else null }
    // Bagian layar pertama (per tampilan, sudah urut sesuai pilihan terakhir) selama daftar lengkap belum siap
    var partial by remember { mutableStateOf(snapshot) }
    var all by remember {
        startLog("App dikomposisi, snapshot=${snapshot != null}")
        mutableStateOf<List<Media>?>(snapshot?.initialList(restoreFolder))
    }
    // false = baru sebagian (cold start: media terbaru + favorit + folder terakhir); true = seluruh MediaStore sudah dimuat
    var fullLoaded by remember { mutableStateOf(false) }
    var erased by remember { mutableStateOf(store.erased()) }
    var kept by remember { mutableStateOf(store.kept()) }
    // kapan tiap media ditandai erase (pengurutan di tab Erase); entri lama sebelum fitur ini tidak punya waktu
    var erasedAt by remember { mutableStateOf(store.erasedAt()) }
    val eraseColsF = remember { mutableFloatStateOf(3f) }
    // Mode select tiap layar disimpan di sini: membuka preview (layar penuh) tidak menghapus ceklis yang sudah dipilih
    val selections = remember { HashMap<String, SelectionState>() }
    // Mode pilih untuk app lain: mode select selalu aktif dan satu pilihan dipakai bersama semua tab
    val pickSel = remember {
        SelectionState().also { st ->
            if (pick != null) {
                st.active = true; st.sticky = true; st.limit = pick.limit
                var lastWarn = 0L
                st.onOverLimit = {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastWarn > 1500L) {
                        lastWarn = now
                        Toast.makeText(context, "Maksimal ${pick.limit} file", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
    fun selFor(key: String): SelectionState =
        if (pick != null) pickSel else selections.getOrPut(key) { SelectionState() }
    var favs by remember { mutableStateOf(store.favs()) }
    var albumSort by remember { mutableStateOf(runCatching { AlbumSort.valueOf(store.albumListSort) }.getOrDefault(AlbumSort.NEWEST)) }
    val albumColsF = remember { mutableFloatStateOf(4f) }
    var tab by remember { mutableStateOf(if (restoreAlbumTab) HomeTab.ALBUM else HomeTab.MEDIA) }
    var filter by remember { mutableStateOf(MediaFilter.ALL) }
    var mediaSep by remember { mutableStateOf(store.mediaSeparators) }
    // Tampilkan media erase di galeri (gelap + ikon erase); diatur dari menu titik tiga
    var showErased by remember { mutableStateOf(store.showErased) }
    // Posisi scroll disimpan di sini supaya tidak hilang saat viewer / swipe dibuka lalu ditutup
    val gridStates = remember { mutableMapOf<String, LazyGridState>() }
    fun gridState(key: String): LazyGridState = gridStates.getOrPut(key) { LazyGridState(0, 0) }
    var album by remember { mutableStateOf<String?>(restoreFolder) }
    var viewer by remember { mutableStateOf<ViewerReq?>(null) }
    var swipe by remember { mutableStateOf<SwipeReq?>(null) }
    var clipboard by remember { mutableStateOf<Clip?>(null) }
    val colsF = remember { mutableFloatStateOf(4f) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    // Tombol Video / Foto: sama di semua tab. Ketuk = hanya jenis itu, ketuk lagi = semua.
    // Di luar tab Foto & Video: ketuk dua kali cepat = buka Foto & Video dengan filter jenis itu.
    // Yang jadi toggle tab: Favorit / Album / Erase (ketuk tab yang sedang aktif = kembali ke Foto & Video).
    var lastTapVideo by remember { mutableStateOf<Boolean?>(null) }
    var lastTapAt by remember { mutableStateOf(0L) }
    fun tapFilter(isVideo: Boolean) {
        val only = if (isVideo) MediaFilter.VIDEO else MediaFilter.PHOTO
        if (tab != HomeTab.MEDIA) {
            val now = android.os.SystemClock.uptimeMillis()
            if (lastTapVideo == isVideo && now - lastTapAt < 350L) {
                lastTapVideo = null
                filter = only
                tab = HomeTab.MEDIA
                return
            }
            lastTapVideo = isVideo
            lastTapAt = now
        }
        filter = if (filter == only) MediaFilter.ALL else only
    }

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
        scope.launch {
            val list = withContext(Dispatchers.IO) { runCatching { loadMedia(context) }.getOrNull() }
            if (list == null) { toast(if (remote) "Gagal memuat dari laptop. Cek server dan SD card." else "Gagal memuat media"); return@launch }
            all = list
            if (remote) { favs = store.favs(); erased = store.erased() }
            fullLoaded = true
        }
    }
    // Muat ulang saat app dibuka lagi (ada foto baru / terhapus di luar app).
    // Saat cold start dilewati: pemuatan bertahap di bawah yang mengurusnya.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (fullLoaded) reload() }

    // Cold start bertahap:
    // 1) query kecil (beberapa ratus baris) -> layar langsung tampil dengan thumbnail yang siap di-scroll
    // 2) setelah layar pertama tergambar, baru seluruh media dimuat di latar belakang dan menggantikan daftar sebagian
    LaunchedEffect(Unit) {
        // Tanpa snapshot (peluncuran pertama) atau snapshot bukan untuk folder yang dipulihkan: query kecil dulu
        val needQuick = !remote && (snapshot == null || (restoreFolder != null && snapshot.folder != restoreFolder))
        if (needQuick) {
            val quick = withContext(Dispatchers.IO) {
                loadMediaQuick(context, QuickCount, restoreFolder, store.favs(), store.mediaSortEnum, store.favSortEnum, store.albumSortEnum)
            }
            if (quick.recent.isNotEmpty()) {
                partial = quick
                all = quick.initialList(restoreFolder)
            }
            startLog("query kecil selesai: ${quick.recent.size}")
        }
        if (all != null) {
            // beri waktu layar pertama tergambar sebelum pekerjaan berat dimulai
            withFrameNanos { }
            withFrameNanos { }
            startLog("layar pertama tergambar")
            delay(250)
        }
        val full = withContext(Dispatchers.IO) { runCatching { loadMedia(context) }.getOrNull() }
            ?: Remote.items.values.toList()
        startLog("daftar lengkap dimuat: ${full.size}")
        // Folder terakhir sudah tidak ada / kosong: tampilkan daftar album
        if (restoreFolder != null && full.none { it.folder == restoreFolder && it.key !in erased }) {
            album = null
        }
        all = full
        if (remote) erased = store.erased()
        fullLoaded = true
    }

    // Catat posisi untuk sesi berikutnya: hanya folder album yang terbuka (null = default)
    LaunchedEffect(tab, album) {
        if (pick == null) {
            store.lastFolder = if (tab == HomeTab.ALBUM) album else null
            store.lastAlbumTab = tab == HomeTab.ALBUM
        }
    }

    LaunchedEffect(TrimEvents.saved) { if (TrimEvents.saved > 0) reload() }

    fun update(requested: Set<String>, newKept: Set<String>) {
        // Favorit tidak bisa ditandai Erase (berlaku untuk penampil, mode pilih, dan swipe)
        val locked = (requested - erased).filterTo(HashSet()) { it in favs }
        if (locked.isNotEmpty()) toast("${locked.size} favorit dilewati. Hapus dari Favorit dulu")
        val newErased = requested - locked
        // Mode Viewer: mengembalikan item yang sudah ada di .trash laptop
        val back = if (remote) (erased - newErased).filter { it in Remote.trashed } else emptyList()
        if (back.isNotEmpty()) scope.launch {
            withContext(Dispatchers.IO) { runCatching { Remote.restore(back) } }
                .onFailure { toast("Gagal mengembalikan, cek koneksi") }
            reload()
        }
        val now = System.currentTimeMillis()
        val at = HashMap<String, Long>()
        for (k in newErased) {
            val old = erasedAt[k]
            if (old != null) at[k] = old else if (k !in erased) at[k] = now
        }
        erasedAt = at
        erased = newErased
        kept = newKept
        store.save(newErased, newKept)
        store.saveErasedAt(at)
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
    // Mode Viewer: konfirmasi ada di tab Erase, file dipindah ke .trash di laptop
    request = fun(chosen: List<Media>) {
        val list = chosen.filter { it.key !in favs }
        if (list.size < chosen.size) toast("${chosen.size - list.size} favorit tidak dihapus")
        if (list.isEmpty()) return
        if (remote) {
            // Yang masih di folder asli dipindah ke .trash; hapus permanen hanya kalau semua pilihan sudah di .trash
            val live = list.map { it.key }.filter { it !in Remote.trashed }
            // Optimistis: langsung hilang dari layar; kalau gagal, reload() memunculkannya lagi
            val gone = if (live.isNotEmpty()) live.toSet() else list.mapTo(HashSet()) { it.key }
            all = all?.filterNot { it.key in gone }
            scope.launch {
                val n = withContext(Dispatchers.IO) {
                    runCatching { if (live.isNotEmpty()) Remote.trash(live) else Remote.delete(list.map { it.key }) }.getOrNull()
                }
                toast(if (n == null) "Gagal, cek koneksi ke laptop" else if (live.isNotEmpty()) "$n file dipindah ke trash" else "$n file dihapus permanen")
                reload()
            }
            return
        }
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

    // Mode pilih: hanya media yang sesuai jenis yang diminta app asal (foto saja, video saja, atau keduanya)
    val media = remember(all, pick) { if (pick == null) all else all?.filter { pick.accepts(it) } }
    if (media == null) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val existing = remember(media) { media.mapTo(HashSet()) { it.key } as Set<String> }
    // Thumbnail mini untuk grid rapat dibuat/dilanjutkan di latar belakang
    // Ditunda sampai daftar lengkap ada dan layar sudah tenang, supaya tidak bersaing dengan thumbnail layar pertama
    LaunchedEffect(media, fullLoaded) {
        if (!fullLoaded) return@LaunchedEffect
        delay(1000)
        ThumbSheets.sync(context, all ?: media)
    }

    fun paste(folder: String) {
        val c = clipboard ?: return
        if (remote) {
            val dir = media.firstOrNull { it.folder == folder && it.key !in Remote.trashed }?.relPath ?: folder
            scope.launch {
                val n = withContext(Dispatchers.IO) { runCatching { Remote.paste(c.items.map { it.key }, dir, c.cut) }.getOrNull() }
                toast(if (n == null) "Gagal, cek koneksi ke laptop" else "$n file ${if (c.cut) "dipindah" else "disalin"}")
                clipboard = null
                reload()
            }
            return
        }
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
        val ks = list.filter { it.key !in favs }.mapTo(HashSet()) { it.key }
        val skipped = list.size - ks.size
        update(erased + ks, kept - ks)
        toast("${ks.size} file ditandai Erase" + if (skipped > 0) ", $skipped favorit dilewati" else "")
    }
    fun clipMany(list: List<Media>, cut: Boolean) {
        clipboard = Clip(list, cut)
        toast((if (cut) "Dipotong " else "Disalin ") + "${list.size} file. Buka Album tujuan, ketuk ikon tempel")
    }

    fun setFavs(f: Set<String>) {
        val added = f - favs
        val removed = favs - f
        favs = f
        store.saveFavs(f)
        if (remote) scope.launch(Dispatchers.IO) {
            runCatching { Remote.setFav(added, true); Remote.setFav(removed, false) }
                .onFailure { withContext(Dispatchers.Main) { toast("Favorit belum tersimpan di laptop") } }
        }
    }
    fun toggleFav(list: List<Media>) {
        val ks = list.mapTo(HashSet()) { it.key }
        if (ks.all { it in favs }) setFavs(favs - ks) else setFavs(favs + ks)
    }
    fun favCopyAll(unmark: Boolean) {
        if (remote) { toast("Salin / pindah belum tersedia di mode Viewer"); return }
        // sama dengan yang tampil di layar Favorit (ikut filter Video / Foto)
        val list = media.filter { it.key in favs && it.key !in erased && filter.accepts(it) }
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
        if (remote) { toast("Salin / pindah belum tersedia di mode Viewer"); return }
        val list = media.filter { it.key in favs && it.key !in erased && filter.accepts(it) }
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
                it.key !in Remote.trashed && (swipeReq.folder == null || it.folder == swipeReq.folder) &&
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

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var gridLive by remember { mutableStateOf(true) }
    var gridAlpha by remember { mutableFloatStateOf(1f) }
    var activity by remember { mutableIntStateOf(0) }
    fun closeViewer() {
        val k = ViewerEvents.viewing
        val m = viewer?.list?.firstOrNull { it.key == k }
        // tanpa tile tujuan, media sudah di-erase, atau preview diputar: tutup instan seperti biasa
        val animate = m != null && CloseAnim.target?.first == m.key &&
            (viewer?.restore == true || showErased || m.key !in erased) && store.rotation(m.key) % 360 == 0
        CloseAnim.fromAnim = animate
        CloseAnim.req = if (animate && m != null) CloseAnim.Req(m.key, m.uri, m.ratio, CloseAnim.view.first, CloseAnim.view.second) else null
        // grid sudah dilepas: dahulukan animasi, grid menyusul dengan memudar masuk
        if (!gridLive) {
            gridAlpha = 0f
            scope.launch {
                snapshotFlow { CloseAnim.req }.first { it == null }
                animate(0f, 1f, animationSpec = tween(200)) { v, _ -> gridAlpha = v }
            }
        }
        LastViewed.commit(); viewer = null; ViewerEvents.closed++
    }
    // Grid tetap tampil di belakang viewer (viewer ditumpuk di atasnya, di akhir fungsi ini), jadi menutup viewer
    // tidak menyusun ulang daftar maupun memuat ulang thumbnail.

    // Penanda foto terakhir dilihat hanya berlaku untuk grid yang tampil tepat setelah viewer ditutup
    LaunchedEffect(Unit) { LastViewed.clear() }
    // Penanda yang tidak diambil grid mana pun (mis. viewer dibuka dari tab tanpa grid) dibersihkan
    LaunchedEffect(viewer) { if (viewer == null) { ViewerEvents.viewing = null; delay(3000); LastViewed.clear() } }
    // Panaskan ExoPlayer saat grid diam, supaya membuka viewer tidak menunggu pembuatannya
    LaunchedEffect(Unit) { delay(1500); ViewerPlayer.prewarm(context) }

    // Item yang ditandai erase disembunyikan dari galeri (ada di tab Erase)
    val visible = remember(media, erased) { media.filter { it.key !in erased } }
    val sortedAll = remember(visible) { visible.sortedByDescending { it.date } }
    // Semua media termasuk yang ditandai erase (hanya dihitung saat "tampilkan media erase" aktif)
    val withErased = remember(media, showErased) { if (showErased) media.sortedByDescending { it.date } else emptyList() }
    val photos = remember(sortedAll) { sortedAll.filter { !it.isVideo } }
    val videos = remember(sortedAll) { sortedAll.filter { it.isVideo } }
    // Favorit dan Album mengikuti tombol Video / Foto di bar bawah: Video saja = hanya video, Foto saja = hanya foto,
    // tidak aktif (semua) = tampil semua
    // Sebelum daftar lengkap siap, daftar album diambil dari cache sesi sebelumnya (jumlah media di daftar sebagian belum benar)
    val cachedAlbums = remember { if (pick == null && !remote) AlbumCache.load(context) else null }
    val albums = remember(visible, filter, fullLoaded) {
        if (!fullLoaded && filter == MediaFilter.ALL && cachedAlbums != null) cachedAlbums
        else visible.filter { filter.accepts(it) }.groupBy { it.folder }
            .map { (name, list) -> AlbumInfo(name, list.maxByOrNull { it.date }!!, list.size, list.sumOf { it.size }) }
            .sortedByDescending { it.cover.date }
    }
    LaunchedEffect(albums, fullLoaded, filter) {
        if (fullLoaded && filter == MediaFilter.ALL && pick == null && !remote) withContext(Dispatchers.IO) { AlbumCache.save(context, albums) }
    }
    // Simpan snapshot layar pertama untuk sesi berikutnya (setelah perubahan tenang 1,5 detik)
    LaunchedEffect(sortedAll, favs, tab, album, fullLoaded) {
        if (!fullLoaded || pick != null || remote) return@LaunchedEffect
        delay(1500)
        val folderName = if (tab == HomeTab.ALBUM) album else null
        withContext(Dispatchers.IO) {
            StartSnapshot.save(context, StartSnapshot.build(sortedAll, favs, folderName, store, QuickCount))
        }
    }
    // Urutan diganti lalu app langsung ditutup: simpan lagi saat app ke background supaya snapshot ikut urutan terbaru
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (fullLoaded && pick == null && !remote) {
            val folderName = if (tab == HomeTab.ALBUM) album else null
            val vis = sortedAll
            val fv = favs
            scope.launch(Dispatchers.IO) {
                StartSnapshot.save(context, StartSnapshot.build(vis, fv, folderName, store, QuickCount))
            }
        }
    }

    // Selama daftar lengkap belum siap, tiap tampilan memakai bagiannya sendiri dari snapshot (sudah urut)
    val usePartial = !fullLoaded && partial != null
    val pRecent = remember(partial, erased) { partial?.recent?.filter { it.key !in erased } ?: emptyList() }
    val pFavs = remember(partial, erased) { partial?.favs?.filter { it.key !in erased } ?: emptyList() }
    val pFolder = remember(partial, erased) { partial?.folderItems?.filter { it.key !in erased } ?: emptyList() }

    BackHandler(enabled = tab == HomeTab.ALBUM && album != null) { album = null }

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().background(Color.Black)
            // selama landscape grid tidak diukur, disusun, atau digambar sama sekali (posisinya tetap tersimpan)
            .layout { measurable, c ->
                if (landscape) layout(0, 0) {}
                else measurable.measure(c).let { p -> layout(p.width, p.height) { p.place(0, 0) } }
            }
            // inset tetap walau bar sistem disembunyikan viewer: grid di belakang tidak ikut naik / turun
            .windowInsetsPadding(
                WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            )
            // tertutup viewer penuh: tetap tersusun (supaya instan saat kembali) tapi tidak digambar ulang tiap frame
            // selagi di belakang viewer disimpan sebagai satu gambar jadi, supaya tidak membebani geser / zoom
            .graphicsLayer {
                alpha = gridAlpha
                compositingStrategy = if (viewer != null) CompositingStrategy.Offscreen else CompositingStrategy.Auto
            }
            .drawWithContent { if (viewer == null || gridLive) drawContent() }
    ) {
        header()
        if (remote) RemoteTransferRow(
            clipboard,
            folder = album?.takeIf { tab == HomeTab.ALBUM }
                ?.let { name -> media.firstOrNull { it.folder == name && it.key !in Remote.trashed }?.relPath }
                ?: "Dari HP",
            onDone = { clipboard = null; reload() }
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                HomeTab.MEDIA -> {
                    val list = if (showErased && !usePartial) {
                        if (filter == MediaFilter.ALL) withErased else withErased.filter { filter.accepts(it) }
                    } else when (filter) {
                        MediaFilter.ALL -> if (usePartial) pRecent else sortedAll
                        MediaFilter.PHOTO -> photos
                        MediaFilter.VIDEO -> videos
                    }
                    MediaTab(
                        filter.title, list, colsF, store,
                        onOpen = { l, m -> viewer = ViewerReq(l, m.key, restore = m.key in erased) },
                        onSwipe = { swipe = SwipeReq(filter.swipeKind, null) },
                        favs = favs, onFav = { l -> toggleFav(l) },
                        onErase = { l -> eraseMany(l) },
                        onClip = { l, cut -> clipMany(l, cut) },
                        erasedKeys = if (showErased && !usePartial) erased else emptySet(),
                        onRestore = { l -> update(erased - l.mapTo(HashSet()) { it.key }, kept) },
                        showErased = showErased,
                        onShowErased = { showErased = it; store.showErased = it },
                        separators = mediaSep,
                        onSeparators = { mediaSep = it; store.mediaSeparators = it },
                        gridState = gridState("media:" + filter.name),
                        selection = selFor("media")
                    )
                }
                HomeTab.FAV -> FavoriteScreen(
                    items = if (usePartial) pFavs.filter { filter.accepts(it) }
                    else visible.filter { it.key in favs && filter.accepts(it) }.sortedByDescending { it.date },
                    filterLabel = filter.tag,
                    favs = favs, store = store, colsF = colsF, albumColsF = albumColsF,
                    albumSort = albumSort, onAlbumSort = { albumSort = it; store.albumListSort = it.name },
                    onOpen = { list, m -> viewer = ViewerReq(list, m.key) },
                    onSwipe = { swipe = SwipeReq(filter.swipeKind, null) },
                    onErase = { list -> eraseMany(list) },
                    onClip = { list, cut -> clipMany(list, cut) },
                    onFav = { l -> toggleFav(l) },
                    onCopyAll = { u -> favCopyAll(u) },
                    onCutAll = { favCutAll() },
                    gridState = gridState("fav:" + filter.name),
                    albumGridState = gridState("favAlbums:" + filter.name),
                    selection = selFor("fav")
                )
                HomeTab.ALBUM -> {
                    val name = album
                    val inAlbum = if (name == null) emptyList()
                    else if (usePartial && partial?.folder == name) pFolder.filter { filter.accepts(it) }
                    else if (showErased) media.filter { it.folder == name && filter.accepts(it) }
                    else visible.filter { it.folder == name && filter.accepts(it) }
                    if (name == null) {
                        AlbumList(
                            albums, clipboard, albumColsF, albumSort,
                            onSort = { albumSort = it; store.albumListSort = it.name },
                            onOpen = { album = it },
                            onPaste = { paste(it) },
                            onCancelClip = { clipboard = null },
                            title = filter.tag?.let { "Album • $it" } ?: "Album",
                            gridState = gridState("albums:" + filter.name)
                        )
                    } else if (inAlbum.isEmpty()) {
                        if (fullLoaded) LaunchedEffect(Unit) { album = null }
                        else Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        AlbumDetail(
                            name = name, items = inAlbum, store = store, colsF = colsF, clipboard = clipboard,
                            onBack = { album = null },
                            onOpen = { list, m -> viewer = ViewerReq(list, m.key, restore = m.key in erased) },
                            onSwipe = { swipe = SwipeReq(filter.swipeKind, null, name) },
                            erasedKeys = if (showErased && !usePartial) erased else emptySet(),
                            onRestore = { l -> update(erased - l.mapTo(HashSet()) { it.key }, kept) },
                            showErased = showErased,
                            onShowErased = { showErased = it; store.showErased = it },
                            favs = favs, onFav = { l -> toggleFav(l) },
                            onPaste = { paste(name) },
                            onErase = { list -> eraseMany(list) },
                            onClip = { list, cut -> clipMany(list, cut) },
                            gridState = gridState("album:" + name + ":" + filter.name),
                            selection = selFor("album:" + name)
                        )
                    }
                }
                HomeTab.ERASE -> if (pick == null) EraseTab(
                    items = media.filter { it.key in erased && filter.accepts(it) },
                    filterLabel = filter.tag,
                    erasedAt = erasedAt,
                    colsF = eraseColsF,
                    store = store,
                    onOpen = { list, m -> viewer = ViewerReq(list, m.key, restore = true) },
                    onRestore = { list -> update(erased - list.mapTo(HashSet()) { it.key }, kept) },
                    onDelete = { list -> if (list.isNotEmpty()) request(list) },
                    gridState = gridState("erase:" + filter.name),
                    selection = selFor("erase")
                )
            }
            // Mode pilih untuk app lain: tombol bulat besar = selesai, kirim pilihan ke app asal
            if (pick != null) {
                val byKey = remember(media) { media.associateBy { it.key } }
                PickDoneButton(count = pickSel.keys.size, limit = pick.limit) {
                    pick.onDone(pickSel.keys.mapNotNull { byKey[it] })
                }
            }
        }
        HomeBar(
            tab = tab, filter = filter, erasedCount = erased.size, eraseEnabled = pick == null,
            onVideo = { tapFilter(true) },
            onPhoto = { tapFilter(false) },
            onTab = { t ->
                if (t == HomeTab.ALBUM && tab == HomeTab.ALBUM && album != null) {
                    album = null // di dalam album: ketuk Album = kembali ke daftar album
                } else {
                    selections.values.forEach { it.exit() } // pindah tab: keluar dari mode select
                    tab = if (t == tab) HomeTab.MEDIA else t // ketuk tab yang sedang aktif = toggle kembali ke Foto & Video
                }
            }
        )
    }
        // Viewer layar penuh, ditumpuk di atas grid. pointerInput kosong menahan sentuhan supaya tidak tembus ke grid.
        val vr = viewer
        if (vr == null) CloseAnimOverlay()
        if (vr != null) {
            // buka media baru selagi animasi tutup masih jalan: animasi lama langsung dibuang
            DisposableEffect(Unit) { CloseAnim.req = null; ViewerEvents.opened++; onDispose {} }
            // Grid di belakang tetap tergambar selama ada interaksi. 30 detik diam: dilepas dari memori.
            // Dihidupkan lagi oleh sentuhan / ganti foto / zoom kembali normal (tidak selagi masih di-zoom)
            LaunchedEffect(Unit) {
                snapshotFlow { activity to ViewerEvents.zoomed }.collectLatest { (_, zoomedNow) ->
                    if (!zoomedNow) gridLive = true
                    delay(30_000)
                    gridLive = false
                    ThumbSheets.date.trimCache()
                    ThumbSheets.size.trimCache()
                    ThumbCache.trimIdle()
                }
            }
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                // hanya mencatat sentuhan (tidak memakannya)
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        if (e.changes.any { it.pressed != it.previousPressed }) activity++
                    }
                }
            }) {
            FullViewer(
                snapshot = vr.list, startKey = vr.startKey, existing = existing, erased = erased, store = store,
                onClose = { closeViewer() },
                onPage = { LastViewed.report(it); ViewerEvents.viewing = it; activity++ },
                onLocate = { m, toFolder ->
                    // Media yang sedang di Erase disembunyikan dari galeri: yang dikedipkan media terdekat menurut tanggal
                    val hidden = m.key in erased && !showErased
                    val mark = if (!hidden) m.key else media
                        .filter { it.key !in erased && (!toFolder || it.folder == m.folder) }
                        .minByOrNull { abs(it.date - m.date) }?.key
                    CloseAnim.fromAnim = false
                    LastViewed.mark(mark)
                    trace(context, "Cari: ${m.name} → " + (if (toFolder) "album ${m.folder}" else "semua media") +
                        if (mark != m.key) " (posisi terdekat)" else "")
                    if (!filter.accepts(m)) filter = MediaFilter.ALL
                    colsF.floatValue = 4f
                    if (toFolder) { tab = HomeTab.ALBUM; album = m.folder } else { tab = HomeTab.MEDIA }
                    viewer = null
                    ViewerEvents.closed++
                    if (hidden) toast("Media ini ada di Erase, tidak tampil di galeri. Ditunjukkan posisi terdekat")
                },
                restoreMode = vr.restore,
                onErase = { m -> update(erased + m.key, kept - m.key) },
                onRestore = { k -> update(erased - k, kept) },
                favs = favs, onFav = { m -> toggleFav(listOf(m)) },
                onCopy = { m -> clipboard = Clip(listOf(m), false); toast("Disalin. Buka Album tujuan, ketuk ikon tempel") },
                onCut = { m -> clipboard = Clip(listOf(m), true); toast("Dipotong. Buka Album tujuan, ketuk ikon tempel") }
            )
            }
        }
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
    eraseEnabled: Boolean = true,
    onVideo: () -> Unit,
    onPhoto: () -> Unit,
    onTab: (HomeTab) -> Unit
) {
    // Video / Foto menyala sesuai filter di semua tab (keduanya menyala = semua), dan menyatu saat keduanya menyala
    val merged = filter == MediaFilter.ALL
    NavigationBar(windowInsets = WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Bottom)) {
        BarItem(
            Icons.Default.Videocam, "Video", Modifier.weight(1f),
            selected = filter != MediaFilter.PHOTO,
            side = -1, merged = merged, onClick = onVideo
        )
        BarItem(
            Icons.Default.Photo, "Foto", Modifier.weight(1f),
            selected = filter != MediaFilter.VIDEO,
            side = 1, merged = merged, onClick = onPhoto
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
            selected = tab == HomeTab.ERASE, badge = erasedCount, enabled = eraseEnabled, onClick = { onTab(HomeTab.ERASE) }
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
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val pillColor = cs.secondaryContainer
    val sel by animateFloatAsState(if (selected) 1f else 0f, label = "pillAlpha")
    val grow by animateFloatAsState(if (merged) 1f else 0f, label = "pillGrow")
    val dimAlpha = if (enabled) 1f else 0.38f // tidak aktif (mis. Erase di mode pilih) = abu-abu, tidak bisa diketuk
    val iconTint = (if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant).copy(alpha = dimAlpha)
    val labelTint = (if (selected) cs.onSurface else cs.onSurfaceVariant).copy(alpha = dimAlpha)

    Column(
        modifier.defaultMinSize(minHeight = 80.dp).selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick),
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
