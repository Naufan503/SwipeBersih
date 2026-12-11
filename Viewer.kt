package com.swipebersih.app

import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/** onSwipe(true) = erase (geser kiri), onSwipe(false) = keep (geser kanan) */
@Composable
fun Viewer(media: Media, isFav: Boolean, onZoom: (Boolean) -> Unit, onSwipe: (Boolean) -> Unit, onFavorite: () -> Unit) {
    val scope = rememberCoroutineScope()
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var swipe by remember { mutableFloatStateOf(0f) }
    var swipeY by remember { mutableFloatStateOf(0f) }
    var sticky by remember { mutableStateOf(false) }
    var lastTap by remember { mutableLongStateOf(0L) }
    val favCallback by rememberUpdatedState(onFavorite)
    var resetJob by remember { mutableStateOf<Job?>(null) }
    val zoomCallback by rememberUpdatedState(onZoom)
    val swipeCallback by rememberUpdatedState(onSwipe)
    val zoomed = scale > 1.01f

    LaunchedEffect(zoomed) { zoomCallback(zoomed) }
    DisposableEffect(Unit) { onDispose { zoomCallback(false) } }

    val context = LocalContext.current
    val player = remember {
        if (!media.isVideo) null else ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(media.uri))
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
            playWhenReady = true
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        resetJob?.cancel() // selama jari menempel, zoom tidak kembali
                        val t0 = System.currentTimeMillis()
                        var moved = 0f
                        var doubled = false
                        var multi = false
                        var cancelled = true
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.count { it.pressed }
                                event.changes.firstOrNull { it.pressed }?.let { moved = maxOf(moved, (it.position - down.position).getDistance()) }
                                if (pressed == 0) break
                                if (pressed >= 2) {
                                    multi = true
                                    swipe = 0f
                                    swipeY = 0f
                                    val newScale = (scale * event.calculateZoom()).coerceIn(1f, 18f)
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    val focus = event.calculateCentroid(useCurrent = false) - center
                                    // titik di antara dua jari tetap di tempatnya
                                    offset = focus - (focus - offset) * (newScale / scale) + event.calculatePan()
                                    scale = newScale
                                } else if (scale > 1.01f) {
                                    offset += event.calculatePan()
                                } else if (!multi) {
                                    val ch = event.changes.first { it.pressed }
                                    swipe += ch.positionChange().x
                                    swipeY += ch.positionChange().y
                                    moved = maxOf(moved, (ch.position - down.position).getDistance())
                                }
                                event.changes.forEach { it.consume() }
                            }
                            cancelled = false
                        } finally {
                            val now = System.currentTimeMillis()
                            if (!cancelled && !multi && moved < 24f && now - t0 < 300L) {
                                // ketuk: dua ketukan beruntun = zoom in / kembali ke ukuran awal
                                if (now - lastTap < 320L) {
                                    lastTap = 0L
                                    doubled = true
                                    if (scale > 1.01f) {
                                        scale = 1f; offset = Offset.Zero; sticky = false
                                    } else {
                                        val focus = down.position - Offset(size.width / 2f, size.height / 2f)
                                        scale = 2.5f
                                        offset = focus - focus * 2.5f
                                        sticky = true
                                    }
                                } else {
                                    lastTap = now
                                }
                            } else if (!cancelled && !multi && scale <= 1.01f) {
                                if (abs(swipeY) > size.height * 0.18f && swipeY > abs(swipe)) {
                                    favCallback()
                                } else if (abs(swipe) > size.width * 0.28f) {
                                    swipeCallback(swipe < 0)
                                }
                            }
                            swipe = 0f
                            swipeY = 0f
                            if (scale <= 1.01f) {
                                scale = 1f
                                offset = Offset.Zero
                                sticky = false
                            } else if (doubled || sticky) {
                                // zoom dari double tap bertahan sampai di-double tap lagi
                            } else {
                                resetJob = scope.launch {
                                    delay(3000)
                                    val fromScale = scale
                                    val fromOffset = offset
                                    Animatable(0f).animateTo(1f) {
                                        scale = fromScale + (1f - fromScale) * value
                                        offset = fromOffset * (1f - value)
                                    }
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val transform = Modifier.graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x + swipe
                translationY = offset.y + (if (swipeY > 0f && swipeY > abs(swipe)) swipeY else 0f)
                rotationZ = swipe / 80f
            }
            Box(transform.fillMaxSize(), Alignment.Center) {
                if (player == null) {
                    // Fit: seluruh foto terlihat, tidak ada yang terpotong
                    FullResImage(media.uri, Modifier.fillMaxSize(), zoom = ZoomInfo({ scale }, { offset }))
                } else {
                    VideoSurface(player)
                }
            }
            if (swipeY > 20f && swipeY > abs(swipe) && scale <= 1.01f) {
                Row(
                    Modifier.background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(12.dp))
                        .border(4.dp, Color(0xFFFFC107), RoundedCornerShape(12.dp))
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Star, null, tint = Color(0xFFFFC107), modifier = Modifier.size(36.dp))
                    Text(if (isFav) " LEPAS" else " FAVORIT", color = Color(0xFFFFC107), style = MaterialTheme.typography.displaySmall)
                }
            } else if (abs(swipe) > 20f) {
                Text(
                    if (swipe < 0) "ERASE" else "KEEP",
                    color = if (swipe < 0) EraseColor else KeepColor,
                    style = MaterialTheme.typography.displayMedium,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(12.dp))
                        .border(4.dp, if (swipe < 0) EraseColor else KeepColor, RoundedCornerShape(12.dp))
                        .padding(horizontal = 24.dp, vertical = 8.dp)
                )
            }
        }
        if (player != null) VideoControls(player, visible = !zoomed)
    }

    // Dideklarasikan terakhir supaya player dilepas setelah kontrol selesai
    if (player != null) {
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
        DisposableEffect(player) { onDispose { player.release() } }
    }
}

@Composable
internal fun VideoSurface(player: ExoPlayer) {
    var ratio by remember { mutableFloatStateOf(0f) }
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
        factory = { TextureView(it).also { view -> player.setVideoTextureView(view) } },
        modifier = if (ratio > 0f) Modifier.aspectRatio(ratio) else Modifier.fillMaxSize()
    )
}

@Composable
internal fun VideoControls(player: ExoPlayer, visible: Boolean) {
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var muted by remember { mutableStateOf(false) }
    var drag by remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0L)
            playing = player.playWhenReady
            delay(200)
        }
    }
    fun time(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

    Row(
        Modifier.fillMaxWidth().alpha(if (visible) 1f else 0f).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = { playing = !playing; player.playWhenReady = playing }, enabled = visible) {
            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/pause", tint = Color.White)
        }
        Slider(
            value = drag ?: position.toFloat(),
            onValueChange = { drag = it; player.seekTo(it.toLong()) },
            onValueChangeFinished = { drag?.let { position = it.toLong() }; drag = null },
            valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
            enabled = visible,
            modifier = Modifier.weight(1f)
        )
        Text(" ${time(position)}/${time(duration)}", style = MaterialTheme.typography.labelSmall)
        IconButton(onClick = { muted = !muted; player.volume = if (muted) 0f else 1f }, enabled = visible) {
            Icon(if (muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, "Mute", tint = Color.White)
        }
    }
}
