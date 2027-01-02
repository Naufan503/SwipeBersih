package com.swipebersih.app

import androidx.compose.ui.graphics.StrokeCap
import android.content.pm.ActivityInfo
import kotlinx.coroutines.runInterruptible
import androidx.compose.ui.draw.clipToBounds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.geometry.Size
import android.widget.Toast
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class RepeatKind(val label: String) { ONE("Video"), FOLDER("Folder"), OFF("Off") }

/** Jeda setelah frame pertama viewer sebelum dekode tajam dimulai. Pendek: tidak ada animasi buka, blur harus cepat hilang. */
private const val ViewerSettleMs = 0L

/** Setelah viewer ditutup: dekode tajam grid ditahan sebentar supaya grid sempat tampil dulu dari thumbnail. */
private const val ViewerExitHoldMs = 150L

/** Release player ditunda setelah viewer ditutup (release cukup berat, jangan bersaing dengan grid yang baru tampil). */

private val FavColor = Color(0xFFFFC107)
private val AlphaBgNames = listOf("Papan catur", "Putih", "Hitam")

private val Speeds = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)

private fun speedText(s: Float) = if (s == s.toInt().toFloat()) "${s.toInt()}x" else "${s}x"

private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Memutar seluruh isi viewer 90/270 derajat (tampilan saja, HP tetap potret). */
private fun Modifier.rotated(deg: Int): Modifier = if (deg == 0) this else this.layout { measurable, c ->
    val p = measurable.measure(Constraints.fixed(c.maxHeight, c.maxWidth))
    layout(c.maxWidth, c.maxHeight) {
        p.placeWithLayer((c.maxWidth - p.width) / 2, (c.maxHeight - p.height) / 2) { rotationZ = deg.toFloat() }
    }
}

/** Hasil kerja berat pembukaan viewer (saring daftar + lipat burst) yang dihitung di thread latar. */
private class ViewerPrep(
    val snapshot: List<Media>, val existing: Set<String>, val erased: Set<String>, val restore: Boolean,
    val visible: List<Media>, val pages: List<VPage>
)

/**
 * [fold] = false: tiap media satu halaman (murah, O(n) sederhana). true: foto burst dilipat jadi satu halaman
 * (deteksi burst + pengurutan, berat untuk ribuan media).
 */
private fun makePrep(
    list: List<Media>, existing: Set<String>, erased: Set<String>, restore: Boolean, fold: Boolean, startKey: String = ""
): ViewerPrep {
    val vis = list.filter { it.key in existing && (it.key in erased) == restore }
    val pages = when {
        vis.isEmpty() -> emptyList()
        fold -> buildPages(vis, restore)
        // Tahap 1: burst di sekitar media yang dibuka sudah dilipat sejak frame pertama (murah: hanya satu jendela kecil),
        // jadi strip burst langsung ada dan tidak menunggu daftar penuh.
        else -> buildPagesAround(vis, startKey, restore)
    }
    return ViewerPrep(list, existing, erased, restore, vis, pages)
}

/**
 * Pintu masuk viewer, dua tahap supaya langsung bisa disentuh walau galeri berisi ribuan media:
 * 1) seluruh daftar tanpa lipatan burst (tiap media satu halaman) dihitung seketika di thread latar, tanpa batas
 *    jarak geser; viewer langsung hidup dengan daftar ini;
 * 2) daftar dengan lipatan burst dihitung diam-diam di thread latar, lalu ditukar masuk saat tidak ada geseran
 *    (lihat FullViewerBody), hanya kalau memang ada burst. Menyaring daftar dan melipat burst di seluruh galeri itu berat, jadi tidak pernah
 *    dikerjakan di main thread.
 */
@Composable
fun FullViewer(
    snapshot: List<Media>,
    startKey: String,
    existing: Set<String>,
    erased: Set<String>,
    store: Store,
    onClose: () -> Unit,
    onErase: (Media) -> Unit,
    onRestore: (String) -> Unit,
    favs: Set<String>,
    onFav: (Media) -> Unit,
    onCopy: (Media) -> Unit,
    onCut: (Media) -> Unit,
    onPage: (String) -> Unit = {},
    onLocate: (Media, Boolean) -> Unit = { _, _ -> },
    restoreMode: Boolean = false
) {
    val first by produceState<ViewerPrep?>(null) {
        value = withContext(Dispatchers.Default) {
            makePrep(snapshot, existing, erased, restoreMode, fold = false, startKey = startKey)
        }
    }
    val p = first
    if (p == null) {
        val preview = remember(startKey) { ThumbCache.best(startKey)?.asImageBitmap() }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (preview != null) Image(preview, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
        return
    }
    // Tahap 2: daftar penuh. Dihitung ulang kalau existing/erased berubah selama menunggu.
    val wantFull = remember { mutableStateOf(false) }
    val full by produceState<ViewerPrep?>(null, p, existing, erased, wantFull.value) {
        if (restoreMode || !wantFull.value) return@produceState // mode pulihkan tidak melipat burst
        value = withContext(Dispatchers.Default) {
            delay(400) // beri jalan dulu untuk dekode foto yang sedang dibuka
            makePrep(snapshot, existing, erased, restoreMode, fold = true)
        }
    }
    FullViewerBody(
        p, full, wantFull, startKey, existing, erased, store, onClose, onErase, onRestore, favs, onFav, onCopy, onCut,
        onPage, onLocate, restoreMode
    )
}

/**
 * Viewer layar penuh ala galeri. [snapshot] = daftar saat dibuka; item yang sudah ditandai erase
 * disembunyikan, dan kembali muncul jika di-undo.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FullViewerBody(
    prep0: ViewerPrep,
    fullPrep: ViewerPrep?,
    wantFull: MutableState<Boolean>,
    startKey: String,
    existing: Set<String>,
    erased: Set<String>,
    store: Store,
    onClose: () -> Unit,
    onErase: (Media) -> Unit,
    onRestore: (String) -> Unit,
    favs: Set<String>,
    onFav: (Media) -> Unit,
    onCopy: (Media) -> Unit,
    onCut: (Media) -> Unit,
    /** Dipanggil tiap halaman berhenti di satu media (termasuk halaman awal): dipakai penanda foto terakhir dilihat. */
    onPage: (String) -> Unit = {},
    /**
     * Tombol "cari media" di bar atas: tutup viewer lalu arahkan grid ke media ini (4 kolom, border berkedip).
     * Argumen kedua: false = tetap di Semua media, true = pindah ke folder tempat media berada.
     */
    onLocate: (Media, Boolean) -> Unit = { _, _ -> },
    /**
     * Dibuka dari tab Erase: yang tampil justru media yang sudah ditandai erase, tombol sampah menjadi tombol
     * restore hijau (media hilang dari daftar ini saat direstore), dan Undo menandai erase lagi.
     */
    restoreMode: Boolean = false
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    // Daftar yang sedang dipakai: mulai dari daftar pendek, ditukar ke daftar penuh saat sudah siap dan tidak ada geseran
    var active by remember { mutableStateOf(prep0) }
    // Penukaran daftar membuat PagerState baru (dengan halaman awal yang sudah benar) di komposisi yang sama dengan
    // daftar barunya, jadi tidak pernah ada frame yang menampilkan foto lain atau kedip hitam.
    var swapGen by remember { mutableIntStateOf(0) }
    var swapStart by remember { mutableIntStateOf(0) }
    val snapshot = active.snapshot
    val visible = remember(active, snapshot, existing, erased, restoreMode) {
        active.takeIf { it.snapshot === snapshot && it.existing === existing && it.erased === erased && it.restore == restoreMode }
            ?.visible
            ?: snapshot.filter { it.key in existing && (it.key in erased) == restoreMode }
    }
    if (visible.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }

    // foto burst dilipat jadi satu halaman; picks = foto yang sedang dipilih di tiap halaman burst
    val pages = remember(visible, restoreMode) {
        active.takeIf { it.visible === visible }?.pages ?: buildPages(visible, restoreMode)
    }
    val picks = remember { mutableStateMapOf<String, String>() }
    val start = remember {
        val i = pages.indexOfFirst { p -> p.members.any { it.key == startKey } }.coerceAtLeast(0)
        if (pages[i].isBurst) picks[pages[i].key] = startKey
        i
    }
    val pagesNow by rememberUpdatedState(pages)
    // Sengaja BUKAN rememberPagerState: state yang bisa dipulihkan membuat pager tetap di nomor halaman lama setelah
    // daftar ditukar, padahal burst yang terlipat sudah menggeser nomor semua halaman (viewer loncat ke foto lain)
    var swapKey by remember { mutableStateOf<String?>(null) }
    // Satu PagerState selama viewer terbuka: saat daftar ditukar posisinya ikut kunci halaman, jadi foto yang
    // tampil tidak disusun ulang (tidak berkedip)
    val pagerState = remember { PagerState(currentPage = start) { pagesNow.size } }
    // Pengaman: sesudah penukaran, halaman yang tampil harus berisi foto yang tadi dilihat
    LaunchedEffect(swapGen) {
        val k = swapKey ?: return@LaunchedEffect
        withFrameNanos { }
        val at = pagesNow.indexOfFirst { p -> p.members.any { it.key == k } }
        if (at >= 0 && pagerState.currentPage != at) pagerState.scrollToPage(at)
        swapKey = null
    }
    fun pageVideo(i: Int): Boolean = pages.getOrNull(i)?.members?.first()?.isVideo == true

    // Tukar ke daftar penuh: hanya kalau hasilnya cocok dengan existing/erased sekarang dan pager sedang diam.
    // Posisi dijaga lewat kunci foto yang sedang dilihat; halaman awal PagerState baru dihitung dari daftar penuh.
    LaunchedEffect(fullPrep, existing, erased) {
        val fp = fullPrep ?: return@LaunchedEffect
        if (fp.existing !== existing || fp.erased !== erased || fp.restore != restoreMode || fp === active) return@LaunchedEffect
        // tidak ada burst yang terlipat: daftar sama persis, tidak perlu ditukar
        if (fp.pages.size == active.pages.size) return@LaunchedEffect
        // Tunggu pager diam. Kalau halaman sekarang video, tunggu sampai pindah ke non-video supaya video tidak
        // terulang (item halaman dibuat ulang saat penukaran).
        snapshotFlow {
            if (pagerState.isScrollInProgress) false
            else {
                val c = pagerState.currentPage
                val list = pagesNow
                val vid = list.getOrNull(c)?.members?.firstOrNull()?.isVideo == true
                !vid
            }
        }.first { it }
        // foto yang SEDANG tampil (bukan anggota pertama halamannya): kalau halaman ini burst baru yang tadinya
        // terpisah-pisah, foto inilah yang harus tetap terpilih setelah penukaran
        val k = pagesNow.getOrNull(pagerState.currentPage)?.selected(picks)?.key
        val at = if (k == null) -1 else fp.pages.indexOfFirst { p -> p.members.any { it.key == k } }
        if (at < 0) return@LaunchedEffect // posisi tidak ketemu: jangan menukar (jangan pernah loncat ke awal)
        if (fp.pages[at].isBurst) picks[fp.pages[at].key] = k!!
        swapKey = k
        swapStart = at
        swapGen++
        active = fp
    }

    // Tahap 1 -> tahap 2: false selama transisi buka berjalan (frame pertama hanya preview dari cache);
    // true setelah frame pertama tergambar + ViewerSettleMs, baru dekode tajam / TiledImage dimulai
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        delay(ViewerSettleMs)
        entered = true
    }
    // Selama viewer terbuka dan sebentar setelah ditutup, grid menahan dekode tajamnya (lihat ThumbCache.awaitSharpWindow)
    DisposableEffect(Unit) {
        ThumbCache.viewerOpen = true
        onDispose {
            ThumbCache.viewerOpen = false
            ThumbCache.holdSharp(ViewerExitHoldMs)
        }
    }

    var uiVisible by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var orient by remember { mutableIntStateOf(0) }
    LaunchedEffect(zoomed) { ViewerEvents.zoomed = zoomed }
    DisposableEffect(Unit) { onDispose { ViewerEvents.zoomed = false } }
    var touch by remember { mutableIntStateOf(0) }
    var infoMedia by remember { mutableStateOf<Media?>(null) }
    var speed by remember { mutableFloatStateOf(1f) }
    // null = belum dipilih sendiri: ikut panjang video
    var repeatChoice by remember { mutableStateOf<RepeatKind?>(null) }
    var muted by remember { mutableStateOf(false) }
    var goto by remember { mutableStateOf<String?>(null) }
    var alignCenter by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    // key media yang dituju lewat tap tepi; held = video itu belum pernah diputar
    // tahan layar video: arah (-1 mundur, 1 maju, 0 tidak ditahan) dan kecepatannya
    var holdDir by remember { mutableIntStateOf(0) }
    var holdSpeed by remember { mutableFloatStateOf(2f) }
    var tapKey by remember { mutableStateOf<String?>(null) }
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(isPlaying) { if (isPlaying) held = false }
    var alphaBg by remember { mutableIntStateOf(store.alphaBg) }
    val undoStack = remember { mutableStateListOf<String>() }
    val rotations = remember { mutableStateMapOf<String, Int>() }

    // tepat saat daftar ditukar nomor halaman lama belum disesuaikan: pegang fotonya lewat kunci
    val curPage = swapKey?.let { k -> pages.firstOrNull { p -> p.members.any { it.key == k } } }
        ?: pages.getOrNull(pagerState.currentPage)
    val current = curPage?.selected(picks)
    // video di atas 10 menit berhenti di akhir, selain itu diulang; pilihan sendiri selalu menang
    val repeat = repeatChoice ?: if ((current?.durationMs ?: 0L) > 10 * 60_000L) RepeatKind.OFF else RepeatKind.ONE
    val burstItems = curPage?.members?.takeIf { it.size > 1 }
    val burstSel = burstItems?.indexOfFirst { it.key == current?.key } ?: -1
    // semua foto burst dirender di muka (cache gambar sebesar layar) supaya berpindah tidak menunggu pemuatan
    // (ditunda sampai transisi buka selesai supaya tidak berebut dengan animasi)
    LaunchedEffect(burstItems, entered) {
        if (!entered) return@LaunchedEffect
        val items = burstItems ?: return@LaunchedEffect
        if (Remote.active) return@LaunchedEffect // preview disiapkan oleh pengambilan sekitar di bawah
        val dm = context.resources.displayMetrics
        for (m in items) {
            context.imageLoader.enqueue(
                ImageRequest.Builder(context).data(m.uri)
                    .size(dm.widthPixels, dm.heightPixels).scale(Scale.FIT).dispatcher(Dispatchers.IO).build()
            )
        }
    }
    val settledKey = pages.getOrNull(pagerState.settledPage)?.selected(picks)?.key
    // Laporan "media yang sedang tampil" untuk penanda grid. Dipantau reaktif lewat snapshotFlow (halaman pager DAN
    // pilihan di strip burst), dan dimulai ulang tiap pagerState diganti (penukaran ke daftar penuh), jadi key yang
    // dilaporkan selalu foto yang benar-benar ada di layar, termasuk sebelum Back / Locate ditekan.
    val onPageNow by rememberUpdatedState(onPage)
    LaunchedEffect(pagerState) {
        snapshotFlow {
            pagesNow.getOrNull(pagerState.currentPage)?.selected(picks)?.key
        }.distinctUntilChanged().collect { k -> if (k != null) onPageNow(k) }
    }

    if (Remote.active) {
        LaunchedEffect(settledKey) {
            Remote.setFocus(pages.getOrNull(pagerState.settledPage)?.selected(picks)?.uri)
        }
        DisposableEffect(Unit) { onDispose { Remote.setFocus(null) } }
    }

    // Mode Viewer: ambil preview foto sekitar lebih dulu, satu per satu (yang dilihat, 5 ke depan, 2 ke belakang)
    if (Remote.active) LaunchedEffect(pagerState, pagerState.settledPage) {
        val c = pagerState.settledPage
        for (d in intArrayOf(0, 1, 2, -1, -2, 3, 4, -3, 5)) {
            val items = pagesNow.getOrNull(c + d)?.members ?: continue
            for (m in items.take(8)) {
                currentCoroutineContext().ensureActive()
                runInterruptible(Dispatchers.IO) { Remote.preview(context, m.uri) }
            }
        }
    }

    // Siapkan thumbnail kecil di sekitar halaman yang sedang dilihat, supaya grid yang muncul saat viewer
    // ditutup (bisa terscroll jauh dari posisi awal) langsung penuh dan tidak abu-abu menunggu pemuatan.
    LaunchedEffect(pagerState, pagerState.settledPage, entered) {
        if (!entered) return@LaunchedEffect
        delay(300)
        val c = pagerState.settledPage
        if (pages.getOrNull(c)?.members?.firstOrNull()?.isVideo == true) return@LaunchedEffect
        val near = ArrayList<Media>()
        for (d in 0..8) {
            for (i in if (d == 0) intArrayOf(c) else intArrayOf(c + d, c - d)) {
                pages.getOrNull(i)?.members?.firstOrNull()?.takeIf { !it.isVideo }?.let { near.add(it) }
            }
        }
        ThumbCache.warm(context, near)
    }

    // Daftar penuh hanya dihitung selagi halaman sekarang bukan video: menghitungnya bersamaan dengan pemutaran
    // video membuat video tersendat.
    LaunchedEffect(pagerState) {
        snapshotFlow { entered && pagesNow.getOrNull(pagerState.settledPage)?.members?.firstOrNull()?.isVideo != true }
            .collect { wantFull.value = it }
    }

    // ExoPlayer.Builder.build() berat di main thread: ambil yang sudah dipanaskan (ViewerPlayer) supaya buka viewer tidak tertahan
    val player = remember { ViewerPlayer.take(context) }

    // Layar penuh: sembunyikan status bar dan navigation bar selama viewer terbuka
    DisposableEffect(Unit) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    // Pemutar mengikuti halaman yang sudah berhenti
    LaunchedEffect(settledKey) {
        val m = visible.firstOrNull { it.key == settledKey }
        if (m != null && m.isVideo) {
            player.setMediaItem(MediaItem.fromUri(m.uri))
            player.prepare()
            held = orient == 0 && settledKey == tapKey
            player.playWhenReady = !held
        } else {
            held = false
            player.pause()
            player.clearMediaItems()
        }
        if (settledKey != tapKey) tapKey = null
    }
    LaunchedEffect(holdDir) {
        if (holdDir == 0) return@LaunchedEffect
        val wasPlaying = player.playWhenReady
        try {
            if (holdDir > 0) {
                snapshotFlow { holdSpeed }.collect { v ->
                    if (v > 0f) player.setPlaybackSpeed(v)
                    player.playWhenReady = v > 0f
                }
            } else {
                // ExoPlayer tidak bisa memutar terbalik: ditiru dengan lompat mundur berulang
                player.playWhenReady = false
                var pos = player.currentPosition
                var last = System.nanoTime()
                while (true) {
                    delay(100)
                    if (player.playbackState == Player.STATE_BUFFERING) continue
                    val now = System.nanoTime()
                    pos = (pos - ((now - last) / 1_000_000 * holdSpeed).toLong()).coerceAtLeast(0L)
                    last = now
                    player.seekTo(pos)
                }
            }
        } finally {
            player.playbackParameters = PlaybackParameters(speed, 1f)
            player.playWhenReady = wasPlaying
        }
    }
    // Kecepatan diubah, pitch audio tetap (pitch = 1f)
    LaunchedEffect(speed) { player.playbackParameters = PlaybackParameters(speed, 1f) }
    LaunchedEffect(muted) { player.volume = if (muted) 0f else 1f }
    LaunchedEffect(repeat) {
        player.repeatMode = if (repeat == RepeatKind.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    // Repeat folder: setelah video selesai, lanjut ke video berikutnya di daftar (berputar)
    val onEnded = rememberUpdatedState {
        if (repeat == RepeatKind.FOLDER) {
            val cur = pagerState.currentPage
            val n = pages.size
            var next = -1
            for (i in 1..n) {
                val idx = (cur + i) % n
                if (pageVideo(idx)) { next = idx; break }
            }
            if (next < 0 || next == cur) {
                player.seekTo(0)
                player.play()
            } else {
                scope.launch { pagerState.scrollToPage(next) }
            }
        }
        Unit
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying2: Boolean) { isPlaying = isPlaying2 }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) onEnded.value()
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            // Init / release ExoPlayer membekukan main thread: satu instance dipakai ulang.
            // stop() melepas decoder video, jadi tidak ada codec yang tertahan.
            player.pause()
            player.stop()
            player.clearMediaItems()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }

    // Landscape: UI hilang sendiri jika tidak ada interaksi
    LaunchedEffect(uiVisible, orient, touch) {
        if (uiVisible && orient != 0) {
            delay(3000)
            uiVisible = false
        }
    }
    // Landscape hanya untuk video: geser ke media berikutnya melompati foto
    var lastVideoPage by remember { mutableIntStateOf(start) }
    // indeks halaman bergeser setelah daftar ditukar ke daftar penuh
    LaunchedEffect(swapGen) { if (swapGen > 0) lastVideoPage = swapStart }
    LaunchedEffect(pagerState, pagerState.settledPage, pages.size) {
        val p = pagerState.settledPage
        if (pageVideo(p)) {
            lastVideoPage = p
        } else if (orient != 0) {
            val dir = if (p >= lastVideoPage) 1 else -1
            var i = p
            while (i in pages.indices && !pageVideo(i)) i += dir
            if (i in pages.indices) {
                pagerState.scrollToPage(i)
            } else if (pageVideo(lastVideoPage)) {
                pagerState.scrollToPage(lastVideoPage)
            } else {
                orient = 0
            }
        }
    }

    // Setelah undo, kembali ke media yang dipulihkan
    // goto baru dikosongkan SETELAH scroll selesai: mengosongkannya dulu mengganti key efek ini dan membatalkan
    // scroll yang sedang jalan (penyebab preview tetap di media saat itu setelah Undo)
    LaunchedEffect(goto, pages) {
        val k = goto ?: return@LaunchedEffect
        val idx = pages.indexOfFirst { p -> p.members.any { it.key == k } }
        if (idx >= 0) {
            if (pages[idx].isBurst) picks[pages[idx].key] = k
            pagerState.scrollToPage(idx)
            goto = null
        }
    }

    BackHandler { if (orient != 0) orient = 0 else onClose() }
    // landscape beneran: Android yang memutar layar (notifikasi dan gestur ikut arah)
    val activity = view.context.findActivity()
    LaunchedEffect(orient) {
        activity?.requestedOrientation = when (orient) {
            90 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            270 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }
    DisposableEffect(Unit) { onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT } }

    // restoreMode: tombol utama = restore, Undo = tandai erase lagi
    fun erase() {
        val m = current ?: return
        if (!restoreMode && m.key in favs) return
        undoStack.add(m.key)
        if (restoreMode) onRestore(m.key) else onErase(m)
        touch++
    }
    fun undo() {
        if (undoStack.isEmpty()) return
        val k = undoStack.removeAt(undoStack.lastIndex)
        if (restoreMode) snapshot.firstOrNull { it.key == k }?.let { onErase(it) } else onRestore(k)
        goto = k
        touch++
    }

    fun togglePlay() {
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0)
            player.play()
        } else {
            player.playWhenReady = !player.playWhenReady
        }
    }

    // Zoom dan posisi foto yang sedang tampil, diteruskan ke foto berikutnya / sebelumnya
    var linked by remember { mutableStateOf(1f to Offset.Zero) }

    /** Tap tepi layar: pindah langsung tanpa animasi; di dalam burst maju satu foto dulu. */
    fun step(dir: Int) {
        val vp = pages.getOrNull(pagerState.currentPage) ?: return
        if (vp.isBurst) {
            val j = vp.members.indexOfFirst { it.key == vp.selected(picks).key } + dir
            if (j in vp.members.indices) { picks[vp.key] = vp.members[j].key; return }
        }
        val i = pagerState.currentPage + dir
        val next = pages.getOrNull(i) ?: return
        if (next.isBurst) picks[next.key] = (if (dir > 0) next.members.first() else next.members.last()).key
        tapKey = next.selected(picks).key
        scope.launch { pagerState.scrollToPage(i) }
    }

    fun videoIndex(dir: Int): Int {
        var i = pagerState.currentPage + dir
        while (i in pages.indices) {
            if (pageVideo(i)) return i
            i += dir
        }
        return -1
    }

    // Area aman (poni kamera, status bar, navigasi) walau bar sistem disembunyikan, dipetakan ke arah layout
    val density = LocalDensity.current
    val ins = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val pl = with(density) { ins.getLeft(density, LayoutDirection.Ltr).toDp() }
    val pt = with(density) { ins.getTop(density).toDp() }
    val pr = with(density) { ins.getRight(density, LayoutDirection.Ltr).toDp() }
    val pb = with(density) { ins.getBottom(density).toDp() }
    val extra = 6.dp
    val pad = SafePad(pl, pt, pr, pb).plus(extra)
    val land = orient != 0
    val isVideo = current?.isVideo == true
    val sideW = 52.dp
    // layar tetap menyala selagi video diputar di landscape; di-pause boleh mati lagi
    // jaga-jaga ketiduran: 3 jam tanpa sentuhan, layar dibiarkan mati
    var sleepy by remember { mutableStateOf(false) }
    LaunchedEffect(touch, uiVisible, orient) {
        sleepy = false
        delay(3 * 60 * 60_000L)
        sleepy = true
    }
    DisposableEffect(land && isPlaying && !sleepy) {
        view.keepScreenOn = land && isPlaying && !sleepy
        onDispose { view.keepScreenOn = false }
    }

    CompositionLocalProvider(LocalViewerSettled provides entered) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize()) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                pageSpacing = 8.dp,
                // video hanya bisa digeser saat UI tampil (potret dan landscape sama)
                userScrollEnabled = !zoomed && (uiVisible || !isVideo),
                // foto depan dan belakang sudah termuat tajam, jadi tap kiri / kanan langsung tampil (saat zoom 1 saja: hemat memori)
                // nonton di landscape (UI hilang): halaman sebelah tidak perlu disiapkan
                beyondViewportPageCount = if (!entered || (land && isVideo && !uiVisible)) 0 else if (zoomed) 1 else 2,
                key = { pages.getOrNull(it)?.key ?: it }
            ) { page ->
                val vp = pages.getOrNull(page)
                val m = vp?.selected(picks)
                if (vp != null && m != null) {
                    // foto burst: foto terpilih + tetangganya di dalam burst ikut dirender (disembunyikan) supaya
                    // berganti lewat strip, termasuk saat di-zoom, tidak menunggu pemuatan
                    val stack = if (vp.isBurst) vp.members else listOf(m)
                    MediaPage(
                        m = m,
                        stack = stack,
                        active = pagerState.settledPage == page,
                        near = abs(pagerState.settledPage - page) <= 1,
                        player = player,
                        alignCenter = alignCenter,
                        alphaBg = alphaBg,
                        savedRot = rotations[m.key] ?: store.rotation(m.key),
                        onRotated = { deg -> rotations[m.key] = deg; store.setRotation(m.key, deg) },
                        onTap = { uiVisible = !uiVisible; touch++ },
                        onSide = { dir -> step(dir) },
                        linked = linked,
                        onView = { s, o -> linked = s to o },
                        onZoomed = { zoomed = it },
                        sideSteps = held && orient == 0 && pagerState.settledPage == page,
                        onHold = { dir, v -> holdSpeed = v; holdDir = dir }
                    )
                }
            }

            if (holdDir != 0) {
                Text(
                    (if (holdDir > 0) "▶▶ " else "◀◀ ") + "${holdSpeed}x",
                    Modifier.align(if (holdDir > 0) Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(horizontal = 32.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    color = Color.White, style = MaterialTheme.typography.titleMedium
                )
            }

            // Atas: kembali (tetap di tempat) + nama file di kiri
            AnimatedVisibility(
                visible = uiVisible, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.5f))
                        .padding(
                            start = pad.l + 4.dp, end = pad.r + 4.dp,
                            top = pad.t, bottom = 4.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    var trimFor by remember { mutableStateOf<Pair<Media, Long>?>(null) }
                    trimFor?.let { (video, ms) -> TrimDialog(video, ms) { trimFor = null } }
                    IconButton(onClick = { if (orient != 0) orient = 0 else onClose() }) {
                        Icon(Icons.Default.ArrowBack, "Kembali", tint = Color.White)
                    }
                    Column(Modifier.padding(start = 4.dp).weight(1f)) {
                        Text(
                            current?.name?.ifBlank { null } ?: current?.let { dateTimeText(it.date) } ?: "",
                            color = Color.White, style = MaterialTheme.typography.titleSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        if (current != null) {
                            Text(dateTimeText(current.date), color = Color.White.copy(alpha = 0.7f),
                                style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                    if (isVideo) TextButton(onClick = {
                        val video = current ?: return@TextButton
                        val ms = if (video.durationMs > 0) video.durationMs else player.duration
                        if (ms > 500) { player.pause(); trimFor = video to ms }
                    }) { Text("Potong", color = Color.White) }
                    IconButton(onClick = { current?.let { onLocate(it, false) } }, enabled = current != null) {
                        Icon(LocateAllIcon, "Cari di Semua media", tint = Color.White)
                    }
                    IconButton(onClick = { current?.let { onLocate(it, true) } }, enabled = current != null) {
                        Icon(LocateFolderIcon, "Cari di folder", tint = Color.White)
                    }
                    if (current?.mayHaveAlpha == true) {
                        IconButton(onClick = {
                            alphaBg = (alphaBg + 1) % 3
                            store.alphaBg = alphaBg
                            Toast.makeText(context, "Latar: " + AlphaBgNames[alphaBg], Toast.LENGTH_SHORT).show()
                            touch++
                        }) {
                            Icon(
                                when (alphaBg) { 0 -> Icons.Default.GridOn; 1 -> Icons.Default.LightMode; else -> Icons.Default.DarkMode },
                                "Latar transparan", tint = Color.White
                            )
                        }
                    }
                }
            }

            // Landscape: kiri = info, share, copy, cut, awal/sebelumnya, akhir/berikutnya
            //            kanan = erase, undo, center, rotate, speed, mute (+ repeat)
            if (land) {
                val sideMod = Modifier
                    .padding(top = 56.dp + pad.t, bottom = 56.dp + pad.b)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    .verticalScroll(rememberScrollState())
                AnimatedVisibility(
                    visible = uiVisible, enter = fadeIn(), exit = fadeOut(),
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = pad.l)
                ) {
                    Column(sideMod, horizontalAlignment = Alignment.CenterHorizontally) {
                        val en = current != null
                        OptButton(true, if (alignCenter) Icons.Default.CenterFocusStrong else Icons.Default.CenterFocusWeak,
                            "Tengah", "Zoom tetap di tengah", tint = if (alignCenter) Color(0xFF64B5F6) else Color.White) { alignCenter = !alignCenter; touch++ }
                        ActionIcon(Icons.Default.Info, "Info detail", enabled = en, compact = true) { infoMedia = current; touch++ }
                        if (!restoreMode) {
                            ActionIcon(Icons.Default.Share, "Bagikan", enabled = en, compact = true) { current?.let { shareMedia(context, it) } }
                            ActionIcon(Icons.Default.ContentCopy, "Salin", enabled = en, compact = true) { current?.let { onCopy(it) } }
                            ActionIcon(Icons.Default.ContentCut, "Potong", enabled = en, compact = true) { current?.let { onCut(it) } }
                        }
                        DoubleTapIcon(
                            Icons.Default.SkipPrevious, "Awal / video sebelumnya",
                            onSingle = { player.seekTo(0); touch++ },
                            onDouble = { val i = videoIndex(-1); if (i >= 0) scope.launch { pagerState.animateScrollToPage(i) }; touch++ }
                        )
                        ActionIcon(
                            Icons.Default.SkipNext, "Video berikutnya",
                            enabled = videoIndex(1) >= 0, compact = true
                        ) {
                            val i = videoIndex(1)
                            if (i >= 0) scope.launch { pagerState.animateScrollToPage(i) }
                            touch++
                        }
                    }
                }
                AnimatedVisibility(
                    visible = uiVisible, enter = fadeIn(), exit = fadeOut(),
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = pad.r)
                ) {
                    Column(sideMod, horizontalAlignment = Alignment.CenterHorizontally) {
                        ActionIcon(
                            if (restoreMode) Icons.Default.Replay else Icons.Default.Delete,
                            if (restoreMode) "Restore" else "Erase",
                            tint = if (restoreMode) RestoreColor else EraseColor,
                            enabled = current != null && (restoreMode || current?.key !in favs), compact = true
                        ) { erase() }
                        ActionIcon(Icons.Default.Undo, "Undo", enabled = undoStack.isNotEmpty(), compact = true) { undo() }
                        if (!restoreMode) {
                            val isFav = current?.key in favs
                            ActionIcon(
                                if (isFav) Icons.Default.Star else Icons.Default.StarBorder, "Favorit",
                                tint = if (isFav) FavColor else Color.White, enabled = current != null, compact = true
                            ) { current?.let { onFav(it) }; touch++ }
                        }
                        OptButton(true, Icons.Default.ScreenRotation, "Potret", "Putar layar") { orient = nextOrient(orient); uiVisible = true; touch++ }
                        SpeedButton(true, speed, { speed = it; touch++ }) { touch++ }
                        OptButton(true, if (muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                            if (muted) "Mute" else "Suara", "Mute") { muted = !muted; touch++ }
                        OptButton(true, if (repeat == RepeatKind.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                            repeat.label, "Repeat: ${repeat.label}",
                            tint = if (repeat == RepeatKind.OFF) Color.White.copy(alpha = 0.45f) else Color.White) { repeatChoice = nextRepeat(repeat); touch++ }
                    }
                }
            }

            // Bawah: potret = opsi + aksi + slider paling bawah; landscape = hanya slider
            AnimatedVisibility(
                visible = uiVisible, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Column(
                    Modifier.fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.5f))
                        .padding(
                            start = pad.l, end = pad.r, bottom = pad.b
                        )
                ) {
                    if (!land) {
                        if (burstItems != null && curPage != null) {
                            key(curPage.key) {
                                BurstStrip(
                                    items = burstItems, selected = burstSel,
                                    onPick = { i ->
                                        burstItems.getOrNull(i)?.let { picks[curPage.key] = it.key }
                                        touch++
                                    },
                                    modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
                                )
                            }
                        }
                        if (isVideo) VideoOptions(
                            vertical = false, player = player,
                            muted = muted, onMute = { muted = !muted; touch++ },
                            speed = speed, onSpeed = { speed = it; touch++ },
                            repeat = repeat,
                            onRepeat = { repeatChoice = nextRepeat(repeat); touch++ },
                            alignCenter = alignCenter, onAlign = { alignCenter = !alignCenter; touch++ },
                            land = land,
                            onOrient = { orient = nextOrient(orient); uiVisible = true; touch++ },
                            onTouch = { touch++ }
                        )
                        MediaActions(
                            vertical = false, enabled = current != null, canUndo = undoStack.isNotEmpty(),
                            restoreMode = restoreMode,
                            onInfo = { infoMedia = current; touch++ },
                            onShare = { current?.let { shareMedia(context, it) } },
                            onCopy = { current?.let { onCopy(it) } },
                            onCut = { current?.let { onCut(it) } },
                            isFav = current?.key in favs,
                            onFav = { current?.let { onFav(it) } },
                            onUndo = { undo() },
                            onErase = { erase() }
                        )
                    }
                    if (isVideo) SeekBar(player = player, large = land, onToggle = { togglePlay(); touch++ }, onTouch = { touch++ })
                }
            }
        }
        infoMedia?.let { InfoDialog(it) { infoMedia = null } }
    }
    }
}

/**
 * Satu halaman penampil. Media biasa = 1 anggota. Foto burst kamera yang berurutan dilipat jadi SATU halaman
 * ([members] urut menurut waktu ambil): geser foto besar pindah ke media lain, sedangkan pergantian foto di dalam
 * burst hanya lewat strip di bawah.
 */
private class VPage(val members: List<Media>) {
    val key: String = "p:" + members.first().key
    val isBurst: Boolean get() = members.size > 1
    fun selected(picks: Map<String, String>): Media = members.firstOrNull { it.key == picks[key] } ?: members.last()
}

private fun buildPages(list: List<Media>, noBurst: Boolean): List<VPage> {
    val runs = if (noBurst) emptyList() else burstRuns(list)
    val out = ArrayList<VPage>(list.size)
    var i = 0
    var r = 0
    while (i < list.size) {
        val run = runs.getOrNull(r)
        if (run != null && run.first == i) {
            out += VPage(burstOrder(list, run).map { list[it] })
            i = run.last + 1
            r++
        } else {
            out += VPage(listOf(list[i]))
            i++
        }
    }
    return out
}

/**
 * Lipat burst hanya di jendela kecil di sekitar [startKey]; sisanya satu media satu halaman. Burst yang terpotong di tepi
 * jendela dibiarkan terpisah (daftar penuh yang melipatnya nanti), supaya anggotanya tidak pernah terlipat sebagian.
 */
private fun buildPagesAround(list: List<Media>, startKey: String, noBurst: Boolean): List<VPage> {
    val at = if (noBurst) -1 else list.indexOfFirst { it.key == startKey }
    if (at < 0) return list.map { VPage(listOf(it)) }
    val lo = (at - 48).coerceAtLeast(0)
    val hi = (at + 49).coerceAtMost(list.size)
    val out = ArrayList<VPage>(list.size)
    for (i in 0 until lo) out += VPage(listOf(list[i]))
    val win = buildPages(list.subList(lo, hi), false)
    for ((idx, pg) in win.withIndex()) {
        val cutEdge = pg.isBurst && ((idx == 0 && lo > 0) || (idx == win.lastIndex && hi < list.size))
        if (cutEdge) pg.members.forEach { out += VPage(listOf(it)) } else out += pg
    }
    for (i in hi until list.size) out += VPage(listOf(list[i]))
    return out
}

private data class SafePad(val l: Dp, val t: Dp, val r: Dp, val b: Dp) {
    fun plus(d: Dp) = SafePad(l + d, t + d, r + d, b + d)
}

private fun nextRepeat(r: RepeatKind) = when (r) {
    RepeatKind.ONE -> RepeatKind.FOLDER
    RepeatKind.FOLDER -> RepeatKind.OFF
    RepeatKind.OFF -> RepeatKind.ONE
}

private fun nextOrient(o: Int) = when (o) { 0 -> 90; 90 -> 270; else -> 0 }

@Composable
private fun MediaActions(
    vertical: Boolean, enabled: Boolean, canUndo: Boolean,
    restoreMode: Boolean = false,
    onInfo: () -> Unit, onShare: () -> Unit, onCopy: () -> Unit, onCut: () -> Unit,
    isFav: Boolean, onFav: () -> Unit,
    onUndo: () -> Unit, onErase: () -> Unit
) {
    val items: @Composable () -> Unit = {
        ActionIcon(Icons.Default.Info, "Info detail", enabled = enabled, compact = vertical, onClick = onInfo)
        // di tab Erase (restoreMode) tidak ada bagikan, salin, potong, favorit
        if (!restoreMode) {
            ActionIcon(Icons.Default.Share, "Bagikan", enabled = enabled, compact = vertical, onClick = onShare)
            ActionIcon(Icons.Default.ContentCopy, "Salin", enabled = enabled, compact = vertical, onClick = onCopy)
            ActionIcon(Icons.Default.ContentCut, "Potong", enabled = enabled, compact = vertical, onClick = onCut)
            ActionIcon(
                if (isFav) Icons.Default.Star else Icons.Default.StarBorder, "Favorit",
                tint = if (isFav) FavColor else Color.White, enabled = enabled, compact = vertical, onClick = onFav
            )
        }
        ActionIcon(Icons.Default.Undo, "Undo", enabled = canUndo, compact = vertical, onClick = onUndo)
        ActionIcon(
            if (restoreMode) Icons.Default.Replay else Icons.Default.Delete,
            if (restoreMode) "Restore" else "Erase",
            tint = if (restoreMode) RestoreColor else EraseColor,
            enabled = enabled && (restoreMode || !isFav), compact = vertical, onClick = onErase
        )
    }
    if (vertical) Column(horizontalAlignment = Alignment.CenterHorizontally) { items() }
    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) { items() }
}

@Composable
private fun ActionIcon(
    icon: ImageVector,
    desc: String,
    tint: Color = Color.White,
    enabled: Boolean = true,
    compact: Boolean = false,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = if (compact) Modifier.size(40.dp) else Modifier) {
        Icon(icon, desc, tint = if (enabled) tint else tint.copy(alpha = 0.35f))
    }
}

/** Satu halaman: foto (zoom + rotate) atau video (zoom). Rotate foto disimpan di preview saja. */
@Composable
private fun MediaPage(
    m: Media,
    /** Foto yang dirender bersama (foto burst terpilih + tetangganya); hanya [m] yang terlihat. */
    stack: List<Media>,
    active: Boolean,
    player: ExoPlayer,
    alignCenter: Boolean,
    alphaBg: Int,
    savedRot: Int,
    onRotated: (Int) -> Unit,
    onTap: () -> Unit,
    onSide: (Int) -> Unit,
    linked: Pair<Float, Offset>,
    onView: (Float, Offset) -> Unit,
    near: Boolean,
    onZoomed: (Boolean) -> Unit,
    /** Video yang belum diputar: tap tepi kiri / kanan pindah media seperti foto. */
    sideSteps: Boolean,
    onHold: (Int, Float) -> Unit
) {
    val scope = rememberCoroutineScope()
    // zoom dan posisi milik halaman: tetap saat foto burst diganti lewat strip, dan hanya berlaku untuk halaman ini
    var scale by remember { mutableFloatStateOf(if (m.isVideo) 1f else linked.first) }
    var offset by remember { mutableStateOf(if (m.isVideo) Offset.Zero else linked.second) }
    var rotDeg by remember(m.key) { mutableFloatStateOf(savedRot.toFloat()) }
    // Pergantian foto burst tanpa kedip: foto yang tampil sekarang ([shownKey]) tetap terlihat sampai foto tujuan
    // selesai dimuat ([ready]); hanya foto di sekitar yang dirender, dan wilayah resolusi penuh hanya untuk yang dekat.
    val ready = remember { mutableStateMapOf<String, Boolean>() }
    var shownKey by remember { mutableStateOf(m.key) }
    val showKey = if (ready[m.key] == true) m.key else shownKey
    LaunchedEffect(showKey) { shownKey = showKey }
    val allowRotate = !m.isVideo
    val tapCb by rememberUpdatedState(onTap)
    val zoomCb by rememberUpdatedState(onZoomed)
    val rotCb by rememberUpdatedState(onRotated)
    val alignCb by rememberUpdatedState(alignCenter)
    val isZoomed = scale > 1.01f

    // Double tap seek ala YouTube: 1 dtk per ketukan, tiap 2 ketukan langkahnya x2 (1,1,2,2,4,4,8,8,...)
    var seekSide by remember { mutableIntStateOf(0) }
    var seekCount by remember { mutableIntStateOf(0) }
    var seekTotal by remember { mutableIntStateOf(0) }
    var seekTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(seekTick) {
        if (seekTick > 0) {
            delay(700)
            seekSide = 0; seekCount = 0; seekTotal = 0
        }
    }
    val doSeek: (Int) -> Unit = { dir ->
        if (dir != seekSide) { seekSide = dir; seekCount = 0; seekTotal = 0 }
        seekCount++
        val step = minOf(1 shl ((seekCount - 1) / 2), 64)
        seekTotal += step
        val d = player.duration
        val target = player.currentPosition + dir * step * 1000L
        player.seekTo(if (d > 0) target.coerceIn(0L, d) else target.coerceAtLeast(0L))
        seekTick++
    }
    val doZoom: (Offset, Offset) -> Unit = { p, c ->
        if (scale > 1.01f) {
            scale = 1f
            offset = Offset.Zero
        } else {
            val focus = p - c
            offset = if (alignCb) Offset.Zero else focus - focus * 2.5f
            scale = 2.5f
        }
    }
    val doZoomCb by rememberUpdatedState(doZoom)
    val doSeekCb by rememberUpdatedState(doSeek)
    val seekActive by rememberUpdatedState(seekSide != 0)
    LaunchedEffect(alignCenter) { if (alignCenter && m.isVideo) offset = Offset.Zero }

    LaunchedEffect(isZoomed, active) { if (active) zoomCb(isZoomed) }
    // saat zoom, 1 foto di depan dan belakang ikut disiapkan tajam (tidak memuat ulang saat tap)
    val nearNow by rememberUpdatedState(near)
    val viewCb by rememberUpdatedState(onView)
    val sideCb by rememberUpdatedState(onSide)
    LaunchedEffect(active, scale, offset) {
        if (active) CloseAnim.view = scale to offset
        if (active) viewCb(if (m.isVideo) 1f else scale, if (m.isVideo) Offset.Zero else offset)
    }
    LaunchedEffect(active, linked) {
        if (!active) {
            scale = if (m.isVideo) 1f else linked.first
            offset = if (m.isVideo) Offset.Zero else linked.second
        }
    }

    val sideStepsNow by rememberUpdatedState(sideSteps)
    val holdCb by rememberUpdatedState(onHold)
    val tapModifier = if (m.isVideo) {
        Modifier.pointerInput(Unit) {
            var lastTap = 0L
            var pending: Job? = null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var tap = true
                val ok = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.changes.size > 1 || e.changes.any { it.isConsumed }) { tap = false; break }
                        val c = e.changes[0]
                        if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) { tap = false; break }
                        if (c.changedToUp()) break
                    }
                    true
                }
                if (ok == null && tap) {
                    // ditahan: kanan maju, kiri mundur; geser atas / bawah mengubah kecepatan (0x sampai 4x)
                    val dirHold = if (down.position.x < size.width / 2f) -1 else 1
                    pending?.cancel()
                    pending = null
                    lastTap = 0L
                    holdCb(dirHold, 2f)
                    try {
                        var startY: Float? = null
                        while (true) {
                            val e = awaitPointerEvent()
                            val c = e.changes.firstOrNull { it.id == down.id } ?: break
                            val y0 = startY ?: c.position.y.also { startY = it }
                            val v = (2f + (y0 - c.position.y) / (size.height / 8f)).coerceIn(0f, 4f)
                            e.changes.forEach { it.consume() }
                            if (!c.pressed) break
                            holdCb(dirHold, (v * 4f).roundToInt() / 4f)
                        }
                    } finally {
                        holdCb(0, 2f)
                    }
                    return@awaitEachGesture
                }
                if (!tap) return@awaitEachGesture
                val edge = if (down.position.x < size.width / 4f) -1 else if (down.position.x > size.width * 3f / 4f) 1 else 0
                if (sideStepsNow && edge != 0) {
                    pending?.cancel()
                    pending = null
                    lastTap = 0L
                    sideCb(edge)
                    return@awaitEachGesture
                }
                val now = System.currentTimeMillis()
                val dir = if (down.position.x < size.width / 2f) -1 else 1
                val inCenter = down.position.x > size.width / 3f && down.position.x < size.width * 2f / 3f
                if (seekActive || (pending != null && now - lastTap < 300L)) {
                    pending?.cancel()
                    pending = null
                    lastTap = 0L
                    if (inCenter && !seekActive) {
                        // double tap di tengah: zoom in / kembali ke skala awal
                        doZoomCb(down.position, Offset(size.width / 2f, size.height / 2f))
                    } else {
                        doSeekCb(dir)
                    }
                } else {
                    lastTap = now
                    pending = scope.launch {
                        delay(300)
                        pending = null
                        tapCb()
                    }
                }
            }
        }
    } else {
        // Foto: seperempat kiri / kanan langsung pindah foto; bagian tengah: tap = UI, double tap = zoom
        Modifier.pointerInput(Unit) {
            var lastTap = 0L
            var pending: Job? = null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true)
                var tap = true
                var upAt = down.position
                val ok = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.changes.size > 1 || e.changes.any { it.isConsumed }) { tap = false; break }
                        val c = e.changes[0]
                        upAt = c.position
                        if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) { tap = false; break }
                        if (c.changedToUp()) break
                    }
                    true
                }
                if (ok == null || !tap) return@awaitEachGesture
                val side = if (upAt.x < size.width / 4f) -1 else if (upAt.x > size.width * 3f / 4f) 1 else 0
                val now = System.currentTimeMillis()
                if (side != 0) {
                    pending?.cancel()
                    pending = null
                    lastTap = 0L
                    sideCb(side)
                } else if (pending != null && now - lastTap < 300L) {
                    pending?.cancel()
                    pending = null
                    doZoomCb(upAt, Offset(size.width / 2f, size.height / 2f))
                } else {
                    lastTap = now
                    pending = scope.launch {
                        delay(300)
                        pending = null
                        tapCb()
                    }
                }
            }
        }
    }

    val gesture = tapModifier
        .pointerInput(allowRotate, m.key) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var multi = false
                var unlocked = false
                var rotAcc = 0f
                var dragged = Offset.Zero
                do {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.count { it.pressed }
                    if (pressed >= 2) {
                        multi = true
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        val angle = event.calculateRotation()
                        val newScale = (scale * zoom).coerceIn(0.6f, 24f)
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val focus = event.calculateCentroid(useCurrent = false) - center
                        // titik di antara dua jari tetap di tempatnya
                        offset = if (!allowRotate && alignCb) Offset.Zero
                        else focus - (focus - offset) * (newScale / scale) + pan
                        scale = newScale
                        if (allowRotate) {
                            rotAcc += angle
                            // abaikan goyangan kecil saat cubit biasa
                            if (!unlocked && abs(rotAcc) > 12f) unlocked = true
                            if (unlocked) rotDeg += angle
                        }
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    } else if (pressed == 1 && scale > 1.01f && !(!allowRotate && alignCb)) {
                        val pan = event.calculatePan()
                        dragged += pan
                        // goyangan kecil saat tap (pindah foto ketika zoom) tidak dianggap geser
                        if (pan != Offset.Zero && dragged.getDistance() > viewConfiguration.touchSlop) {
                            offset += pan
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    }
                } while (event.changes.any { it.pressed })

                if (multi) {
                    if (scale <= 1f) {
                        scale = 1f
                        offset = Offset.Zero
                    }
                    if (allowRotate) {
                        val target = (rotDeg / 90f).roundToInt() * 90f
                        scope.launch {
                            Animatable(rotDeg).animateTo(target, tween(180)) { rotDeg = value }
                            rotCb(((target.roundToInt() % 360) + 360) % 360)
                        }
                    }
                }
            }
        }

    val layer = Modifier.graphicsLayer {
        val w = size.width
        val h = size.height
        val r = if (m.ratio > 0f) m.ratio else w / h
        // ukuran gambar setelah "fit" di layar
        val iw: Float
        val ih: Float
        if (r > w / h) { iw = w; ih = w / r } else { ih = h; iw = h * r }
        val a = Math.toRadians(rotDeg.toDouble())
        val c = abs(cos(a)).toFloat()
        val s = abs(sin(a)).toFloat()
        val bw = iw * c + ih * s
        val bh = iw * s + ih * c
        // setelah diputar, gambar diperkecil supaya tetap utuh di dalam layar
        val fit = if (bw > 0f && bh > 0f) minOf(w / bw, h / bh) else 1f
        scaleX = scale * fit
        scaleY = scale * fit
        rotationZ = rotDeg
        translationX = offset.x
        translationY = offset.y
    }

    Box(Modifier.fillMaxSize().clipToBounds().then(gesture), Alignment.Center) {
        Box(Modifier.fillMaxSize().then(layer), Alignment.Center) {
            if (m.mayHaveAlpha && m.ratio > 0f) AlphaBackdrop(alphaBg, Modifier.aspectRatio(m.ratio))
            // poster video: thumbnail dari cache dulu, gambar tajam menyusul setelah transisi (FullResImage dua tahap)
            if (m.isVideo) FullResImage(m.uri, Modifier.fillMaxSize(), previewKey = m.key)
            else {
                val si = stack.indexOfFirst { it.key == m.key }
                for ((i, mm) in stack.withIndex()) {
                    if (abs(i - si) > 3 && mm.key != showKey) continue
                    key(mm.key) {
                        DisposableEffect(mm.key) { onDispose { ready.remove(mm.key) } }
                        Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (mm.key == showKey) 1f else 0f }) {
                            FullResImage(
                                mm.uri, Modifier.fillMaxSize(),
                                zoom = if (abs(i - si) <= 1 || mm.key == showKey) ZoomInfo({ if (nearNow) scale else 1f }, { offset }, { rotDeg }) else null,
                                onReady = { ready[mm.key] = true },
                                previewKey = mm.key
                            )
                        }
                    }
                }
            }
            if (m.isVideo && active) VideoSurface(player, m.ratio)
        }
        if (m.isVideo && seekSide != 0) {
            Box(
                Modifier.align(if (seekSide < 0) Alignment.CenterStart else Alignment.CenterEnd).fillMaxWidth(0.5f),
                Alignment.Center
            ) {
            Column(
                Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    if (seekSide < 0) Icons.Default.FastRewind else Icons.Default.FastForward, null,
                    tint = Color.White, modifier = Modifier.size(32.dp)
                )
                Text("${if (seekSide < 0) "-" else "+"}${seekTotal} dtk", color = Color.White,
                    style = MaterialTheme.typography.titleMedium)
            }
            }
        }
    }
}

/** Latar di belakang foto transparan: 0 = papan catur (kotak terang dan gelap), 1 = putih, 2 = hitam. */
@Composable
private fun AlphaBackdrop(mode: Int, modifier: Modifier) {
    Canvas(modifier) {
        when (mode) {
            1 -> drawRect(Color.White)
            2 -> drawRect(Color.Black)
            else -> {
                val cell = 10.dp.toPx()
                drawRect(Color(0xFF9E9E9E))
                var y = 0
                while (y * cell < size.height) {
                    var x = 0
                    while (x * cell < size.width) {
                        if ((x + y) % 2 == 0) {
                            drawRect(
                                Color(0xFFE6E6E6), Offset(x * cell, y * cell),
                                Size(minOf(cell, size.width - x * cell), minOf(cell, size.height - y * cell))
                            )
                        }
                        x++
                    }
                    y++
                }
            }
        }
    }
}

@Composable
private fun VideoSurface(player: ExoPlayer, initialRatio: Float) {
    var ratio by remember { mutableFloatStateOf(initialRatio) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height > 0) {
                    ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    AndroidView(
        factory = { ctx -> TextureView(ctx).also { player.setVideoTextureView(it) } },
        onRelease = { player.clearVideoTextureView(it) },
        modifier = if (ratio > 0f) Modifier.aspectRatio(ratio) else Modifier.fillMaxSize()
    )
}

@Composable
private fun DoubleTapIcon(icon: ImageVector, desc: String, onSingle: () -> Unit, onDouble: () -> Unit) {
    val single by rememberUpdatedState(onSingle)
    val double by rememberUpdatedState(onDouble)
    Box(
        Modifier.size(40.dp).pointerInput(Unit) {
            detectTapGestures(onTap = { single() }, onDoubleTap = { double() })
        },
        Alignment.Center
    ) { Icon(icon, desc, tint = Color.White) }
}

@Composable
private fun SpeedButton(vertical: Boolean, speed: Float, onSpeed: (Float) -> Unit, onTouch: () -> Unit) {
    var speedMenu by remember { mutableStateOf(false) }
    Box {
        OptButton(vertical, Icons.Default.Speed, speedText(speed), "Kecepatan") { speedMenu = true; onTouch() }
        DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
            Speeds.forEach { s ->
                DropdownMenuItem(
                    text = { Text(speedText(s) + if (s == speed) "  ✓" else "") },
                    onClick = { speedMenu = false; onSpeed(s) }
                )
            }
        }
    }
}

/** Slider paling bawah: tombol play/pause di kiri, slider panjang, waktu di kanan. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(player: ExoPlayer, large: Boolean, onToggle: () -> Unit, onTouch: () -> Unit) {
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var drag by remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0L)
            playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            delay(200)
        }
    }
    val slideSrc = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().padding(start = if (large) 0.dp else 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (large) {
            // lebar 40dp = sama dengan kolom tombol kiri, supaya ikon play/pause sejajar dengan tombol di atasnya
            Box(Modifier.width(40.dp).height(72.dp), Alignment.Center) {
                IconButton(onClick = onToggle, modifier = Modifier.requiredSize(72.dp)) {
                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/pause",
                        tint = Color.White, modifier = Modifier.size(48.dp))
                }
            }
        } else {
            IconButton(onClick = onToggle) {
                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/pause", tint = Color.White)
            }
        }
        if (large) LandSlider(
            value = drag ?: position.toFloat(), duration = duration,
            onDrag = { drag = it; player.setScrubbingModeEnabled(true); player.seekTo(it.toLong()); onTouch() },
            onDone = {
                player.setScrubbingModeEnabled(false)
                drag?.let { position = it.toLong(); player.seekTo(it.toLong()) }
                drag = null
            },
            modifier = Modifier.weight(1f).height(64.dp)
        ) else Slider(
            value = (drag ?: position.toFloat()).coerceAtMost(duration.coerceAtLeast(1L).toFloat()),
            onValueChange = { drag = it; player.setScrubbingModeEnabled(true); player.seekTo(it.toLong()); onTouch() },
            onValueChangeFinished = { drag?.let { position = it.toLong(); player.setScrubbingModeEnabled(false); player.seekTo(it.toLong()) }; drag = null },
            valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
            interactionSource = slideSrc,
            thumb = {
                SliderDefaults.Thumb(interactionSource = slideSrc, thumbSize = DpSize(20.dp, 20.dp))
            },
            modifier = Modifier.weight(1f)
        )
        Text(" ${durationText(position)}/${durationText(duration)} ", color = Color.White,
            style = MaterialTheme.typography.labelSmall)
    }
}

/** Slider landscape: garis tipis dan titik kecil, tetapi area sentuhnya setinggi panel bawah. */
@Composable
private fun LandSlider(
    value: Float, duration: Long, onDrag: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier
) {
    val max by rememberUpdatedState(duration.coerceAtLeast(1L).toFloat())
    val drag by rememberUpdatedState(onDrag)
    val done by rememberUpdatedState(onDone)
    Canvas(
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val r = 7.dp.toPx() // sama dengan jari-jari titik, supaya titik tepat di bawah jari
                fun send(x: Float) = drag(((x - r) / (size.width - 2f * r)).coerceIn(0f, 1f) * max)
                down.consume()
                send(down.position.x)
                try {
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        c.consume()
                        if (!c.pressed) break
                        send(c.position.x)
                    }
                } finally {
                    done()
                }
            }
        }
    ) {
        val r = 7.dp.toPx()
        val y = size.height / 2f
        val x = r + (value / max).coerceIn(0f, 1f) * (size.width - 2f * r)
        val line = 4.dp.toPx()
        drawLine(Color.White.copy(alpha = 0.35f), Offset(r, y), Offset(size.width - r, y), line, StrokeCap.Round)
        drawLine(Color.White, Offset(r, y), Offset(x, y), line, StrokeCap.Round)
        drawCircle(Color.White, r, Offset(x, y))
    }
}

@Composable
private fun OptButton(
    vertical: Boolean, icon: ImageVector, label: String, desc: String,
    tint: Color = Color.White, onClick: () -> Unit
) {
    if (vertical) {
        IconButton(onClick = onClick, modifier = Modifier.size(44.dp)) { Icon(icon, desc, tint = tint) }
    } else {
        TextButton(
            onClick = onClick,
            colors = ButtonDefaults.textButtonColors(contentColor = tint),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
        ) {
            Icon(icon, desc, Modifier.size(18.dp))
            Spacer(Modifier.width(3.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** Opsi video: kecepatan, repeat, mute, align center (zoom), putar layar. Potret = baris, landscape = kolom di kanan. */
@Composable
private fun VideoOptions(
    vertical: Boolean,
    player: ExoPlayer,
    muted: Boolean,
    onMute: () -> Unit,
    speed: Float,
    onSpeed: (Float) -> Unit,
    repeat: RepeatKind,
    onRepeat: () -> Unit,
    alignCenter: Boolean,
    onAlign: () -> Unit,
    land: Boolean,
    onOrient: () -> Unit,
    onTouch: () -> Unit
) {
    val accent = Color(0xFF64B5F6)
    val items: @Composable () -> Unit = {
        SpeedButton(vertical, speed, onSpeed, onTouch)
        OptButton(
            vertical, if (repeat == RepeatKind.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
            repeat.label, "Repeat: ${repeat.label}",
            tint = if (repeat == RepeatKind.OFF) Color.White.copy(alpha = 0.45f) else Color.White, onClick = onRepeat
        )
        OptButton(
            vertical, if (muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
            if (muted) "Mute" else "Suara", "Mute", onClick = onMute
        )
        OptButton(
            vertical, if (alignCenter) Icons.Default.CenterFocusStrong else Icons.Default.CenterFocusWeak,
            "Tengah", "Zoom tetap di tengah", tint = if (alignCenter) accent else Color.White, onClick = onAlign
        )
        OptButton(vertical, Icons.Default.ScreenRotation, if (land) "Potret" else "Landscape", "Putar layar", onClick = onOrient)
    }
    if (vertical) Column(horizontalAlignment = Alignment.CenterHorizontally) { items() }
    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) { items() }
}

@Composable
private fun InfoDialog(m: Media, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val info by produceState(Info("", ""), m.key) {
        value = withContext(Dispatchers.IO) { loadInfo(context, m) }
    }
    @Composable
    fun line(label: String, value: String) {
        Column {
            Text(label, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
            Text(value, style = MaterialTheme.typography.bodyMedium)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Tutup") } },
        title = { Text("Detail") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                line("Nama", m.name.ifBlank { "-" })
                line("Lokasi", (m.relPath + m.name).ifBlank { m.folder })
                line("Tanggal", dateTimeText(m.date))
                line("Ukuran", sizeText(m.size))
                if (info.detail.isNotBlank()) line(if (m.isVideo) "Video" else "Resolusi", info.detail)
                if (info.device.isNotBlank()) line("Perangkat", info.device)
            }
        }
    )
}

/**
 * Pemanasan ExoPlayer: membuat instance-nya (berat, di main thread) saat grid sedang diam, bukan saat viewer
 * dibuka. [take] memberi instance yang sudah jadi (atau membuat baru kalau belum ada).
 */
object ViewerPlayer {
    private var shared: ExoPlayer? = null

    fun take(context: Context): ExoPlayer {
        prewarm(context)
        return shared!!.apply { playWhenReady = true }
    }

    fun prewarm(context: Context) {
        if (shared == null) shared = ExoPlayer.Builder(context.applicationContext).build()
    }
}
