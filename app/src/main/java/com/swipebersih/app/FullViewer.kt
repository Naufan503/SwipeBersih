package com.swipebersih.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class RepeatKind(val label: String) { ONE("Video"), FOLDER("Folder"), OFF("Off") }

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

/**
 * Viewer layar penuh ala galeri. [snapshot] = daftar saat dibuka; item yang sudah ditandai erase
 * disembunyikan, dan kembali muncul jika di-undo.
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
    onCopy: (Media) -> Unit,
    onCut: (Media) -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val visible = remember(snapshot, existing, erased) {
        snapshot.filter { it.key in existing && it.key !in erased }
    }
    if (visible.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }

    val start = remember { visible.indexOfFirst { it.key == startKey }.coerceAtLeast(0) }
    val pagerState = rememberPagerState(initialPage = start) { visible.size }

    var uiVisible by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var orient by remember { mutableIntStateOf(0) }
    var touch by remember { mutableIntStateOf(0) }
    var infoMedia by remember { mutableStateOf<Media?>(null) }
    var speed by remember { mutableFloatStateOf(1f) }
    var repeat by remember { mutableStateOf(RepeatKind.ONE) }
    var muted by remember { mutableStateOf(false) }
    var goto by remember { mutableStateOf<String?>(null) }
    val undoStack = remember { mutableStateListOf<String>() }
    val rotations = remember { mutableStateMapOf<String, Int>() }

    val current = visible.getOrNull(pagerState.currentPage)
    val settledKey = visible.getOrNull(pagerState.settledPage)?.key

    val player = remember { ExoPlayer.Builder(context).build().apply { playWhenReady = true } }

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
            player.playWhenReady = true
        } else {
            player.pause()
            player.clearMediaItems()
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
            val n = visible.size
            var next = -1
            for (i in 1..n) {
                val idx = (cur + i) % n
                if (visible[idx].isVideo) { next = idx; break }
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
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) onEnded.value()
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }

    // Landscape: UI hilang sendiri jika tidak ada interaksi
    LaunchedEffect(uiVisible, orient, touch) {
        if (orient != 0 && uiVisible) {
            delay(3000)
            uiVisible = false
        }
    }
    LaunchedEffect(current?.key) { orient = 0 }

    // Setelah undo, kembali ke media yang dipulihkan
    LaunchedEffect(goto, visible) {
        val k = goto
        if (k != null) {
            val idx = visible.indexOfFirst { it.key == k }
            if (idx >= 0) {
                goto = null
                pagerState.animateScrollToPage(idx)
            }
        }
    }

    BackHandler { if (orient != 0) orient = 0 else onClose() }

    fun erase() {
        val m = current ?: return
        undoStack.add(m.key)
        onErase(m)
        touch++
    }
    fun undo() {
        if (undoStack.isEmpty()) return
        val k = undoStack.removeAt(undoStack.lastIndex)
        onRestore(k)
        goto = k
        touch++
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize().rotated(orient)) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                pageSpacing = 8.dp,
                userScrollEnabled = !zoomed && orient == 0,
                key = { visible.getOrNull(it)?.key ?: it }
            ) { page ->
                val m = visible.getOrNull(page)
                if (m != null) {
                    MediaPage(
                        m = m,
                        active = pagerState.settledPage == page,
                        player = player,
                        savedRot = rotations[m.key] ?: store.rotation(m.key),
                        onRotated = { deg -> rotations[m.key] = deg; store.setRotation(m.key, deg) },
                        onTap = { uiVisible = !uiVisible; touch++ },
                        onZoomed = { zoomed = it }
                    )
                }
            }

            AnimatedVisibility(
                visible = uiVisible, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)))
                        .statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { if (orient != 0) orient = 0 else onClose() }) {
                        Icon(Icons.Default.ArrowBack, "Kembali", tint = Color.White)
                    }
                    Text(
                        current?.let { dateTimeText(it.date) } ?: "",
                        color = Color.White, style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }

            AnimatedVisibility(
                visible = uiVisible, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Column(
                    Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                        .navigationBarsPadding()
                ) {
                    if (current != null && current.isVideo) {
                        VideoBar(
                            player = player,
                            muted = muted, onMute = { muted = !muted; touch++ },
                            speed = speed, onSpeed = { speed = it; touch++ },
                            repeat = repeat,
                            onRepeat = {
                                repeat = when (repeat) {
                                    RepeatKind.ONE -> RepeatKind.FOLDER
                                    RepeatKind.FOLDER -> RepeatKind.OFF
                                    RepeatKind.OFF -> RepeatKind.ONE
                                }
                                touch++
                            },
                            orient = orient,
                            onOrient = {
                                orient = when (orient) { 0 -> 90; 90 -> 270; else -> 0 }
                                uiVisible = true
                                touch++
                            },
                            onTouch = { touch++ }
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        ActionIcon(Icons.Default.Info, "Info detail", enabled = current != null) {
                            infoMedia = current; touch++
                        }
                        ActionIcon(Icons.Default.Share, "Bagikan", enabled = current != null) {
                            current?.let { shareMedia(context, it) }
                        }
                        ActionIcon(Icons.Default.ContentCopy, "Salin", enabled = current != null) {
                            current?.let { onCopy(it) }
                        }
                        ActionIcon(Icons.Default.ContentCut, "Potong", enabled = current != null) {
                            current?.let { onCut(it) }
                        }
                        ActionIcon(Icons.Default.Undo, "Undo", enabled = undoStack.isNotEmpty()) { undo() }
                        ActionIcon(Icons.Default.Delete, "Erase", tint = EraseColor, enabled = current != null) { erase() }
                    }
                }
            }
        }
        infoMedia?.let { InfoDialog(it) { infoMedia = null } }
    }
}

@Composable
private fun ActionIcon(
    icon: ImageVector,
    desc: String,
    tint: Color = Color.White,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(icon, desc, tint = if (enabled) tint else tint.copy(alpha = 0.35f))
    }
}

/** Satu halaman: foto (zoom + rotate) atau video (zoom). Rotate foto disimpan di preview saja. */
@Composable
private fun MediaPage(
    m: Media,
    active: Boolean,
    player: ExoPlayer,
    savedRot: Int,
    onRotated: (Int) -> Unit,
    onTap: () -> Unit,
    onZoomed: (Boolean) -> Unit
) {
    val scope = rememberCoroutineScope()
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var rotDeg by remember { mutableFloatStateOf(savedRot.toFloat()) }
    val allowRotate = !m.isVideo
    val tapCb by rememberUpdatedState(onTap)
    val zoomCb by rememberUpdatedState(onZoomed)
    val rotCb by rememberUpdatedState(onRotated)
    val isZoomed = scale > 1.01f

    LaunchedEffect(isZoomed, active) { if (active) zoomCb(isZoomed) }
    LaunchedEffect(active) {
        if (!active) { scale = 1f; offset = Offset.Zero }
    }

    val gesture = Modifier
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = { tapCb() },
                onDoubleTap = { p ->
                    if (scale > 1.01f) {
                        scale = 1f
                        offset = Offset.Zero
                    } else {
                        val newScale = 2.5f
                        val focus = p - Offset(size.width / 2f, size.height / 2f)
                        offset = focus - (focus - offset) * (newScale / scale)
                        scale = newScale
                    }
                }
            )
        }
        .pointerInput(allowRotate) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var multi = false
                var unlocked = false
                var rotAcc = 0f
                do {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.count { it.pressed }
                    if (pressed >= 2) {
                        multi = true
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        val angle = event.calculateRotation()
                        val newScale = (scale * zoom).coerceIn(0.6f, 8f)
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val focus = event.calculateCentroid(useCurrent = false) - center
                        // titik di antara dua jari tetap di tempatnya
                        offset = focus - (focus - offset) * (newScale / scale) + pan
                        scale = newScale
                        if (allowRotate) {
                            rotAcc += angle
                            // abaikan goyangan kecil saat cubit biasa
                            if (!unlocked && abs(rotAcc) > 12f) unlocked = true
                            if (unlocked) rotDeg += angle
                        }
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    } else if (pressed == 1 && scale > 1.01f) {
                        val pan = event.calculatePan()
                        if (pan != Offset.Zero) {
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

    Box(Modifier.fillMaxSize().then(gesture), Alignment.Center) {
        Box(Modifier.fillMaxSize().then(layer), Alignment.Center) {
            AsyncImage(m.uri, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            if (m.isVideo && active) VideoSurface(player, m.ratio)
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
private fun VideoBar(
    player: ExoPlayer,
    muted: Boolean,
    onMute: () -> Unit,
    speed: Float,
    onSpeed: (Float) -> Unit,
    repeat: RepeatKind,
    onRepeat: () -> Unit,
    orient: Int,
    onOrient: () -> Unit,
    onTouch: () -> Unit
) {
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var drag by remember { mutableStateOf<Float?>(null) }
    var speedMenu by remember { mutableStateOf(false) }

    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0L)
            playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            delay(200)
        }
    }
    val white = ButtonDefaults.textButtonColors(contentColor = Color.White)

    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                if (player.playbackState == Player.STATE_ENDED) {
                    player.seekTo(0)
                    player.play()
                } else {
                    player.playWhenReady = !player.playWhenReady
                }
                onTouch()
            }) {
                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/pause", tint = Color.White)
            }
            Slider(
                value = (drag ?: position.toFloat()).coerceAtMost(duration.coerceAtLeast(1L).toFloat()),
                onValueChange = { drag = it; player.seekTo(it.toLong()); onTouch() },
                onValueChangeFinished = { drag?.let { position = it.toLong() }; drag = null },
                valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
                modifier = Modifier.weight(1f)
            )
            Text(" ${durationText(position)}/${durationText(duration)} ", color = Color.White,
                style = MaterialTheme.typography.labelSmall)
            IconButton(onClick = onMute) {
                Icon(if (muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, "Mute", tint = Color.White)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            Box {
                TextButton(onClick = { speedMenu = true; onTouch() }, colors = white) {
                    Icon(Icons.Default.Speed, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(speedText(speed))
                }
                DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                    Speeds.forEach { s ->
                        DropdownMenuItem(
                            text = { Text(speedText(s) + if (s == speed) "  ✓" else "") },
                            onClick = { speedMenu = false; onSpeed(s) }
                        )
                    }
                }
            }
            TextButton(onClick = onRepeat, colors = white) {
                Icon(
                    if (repeat == RepeatKind.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat, null,
                    Modifier.size(18.dp),
                    tint = if (repeat == RepeatKind.OFF) Color.White.copy(alpha = 0.45f) else Color.White
                )
                Spacer(Modifier.width(4.dp))
                Text("Repeat: ${repeat.label}")
            }
            TextButton(onClick = onOrient, colors = white) {
                Icon(Icons.Default.ScreenRotation, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (orient == 0) "Landscape" else "Potret")
            }
        }
    }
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
