package com.swipebersih.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Media yang dikirim app lain lewat ACTION_VIEW ("Buka dengan"): file di perangkat (content/file) atau link web (http/https). */
data class ExternalMedia(val uri: Uri, val mime: String, val name: String) {
    val isVideo: Boolean get() = mime.startsWith("video/")
}

val Uri.isWeb: Boolean get() = scheme == "http" || scheme == "https"

/** Baca intent ACTION_VIEW; null jika bukan permintaan membuka foto / video. */
fun parseExternalView(context: Context, intent: Intent?): ExternalMedia? {
    intent ?: return null
    if (intent.action != Intent.ACTION_VIEW) return null
    val uri = intent.data ?: return null
    if (uri.scheme !in setOf("content", "file", "http", "https")) return null
    val mime = (intent.type ?: if (uri.isWeb) null else runCatching { context.contentResolver.getType(uri) }.getOrNull())
        ?.takeIf { it.startsWith("image/") || it.startsWith("video/") }
        ?: guessMime(uri)
        ?: return null
    return ExternalMedia(uri, mime, displayNameOf(context, uri, mime))
}

private fun guessMime(uri: Uri): String? {
    val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
    if (ext.isEmpty()) return null
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        ?.takeIf { it.startsWith("image/") || it.startsWith("video/") }
}

private fun displayNameOf(context: Context, uri: Uri, mime: String): String {
    val fromProvider = if (uri.isWeb) null else runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()
    val raw = fromProvider?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.takeIf { it.isNotBlank() }
        ?: (if (mime.startsWith("video/")) "video" else "foto")
    // nama file tidak boleh berisi pemisah folder
    val clean = raw.replace('/', '_').replace('\\', '_').trim().ifEmpty { "media" }
    if (clean.substringAfterLast('.', "").isNotEmpty()) return clean
    val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    return if (ext != null) "$clean.$ext" else clean
}

/**
 * Menyalin media ke folder Download publik lewat MediaStore.Downloads.
 * Tanpa izin penyimpanan (minSdk 30). Jika nama sudah ada, sistem memberi akhiran otomatis: nama (1).jpg
 */
fun saveToDownloads(context: Context, m: ExternalMedia): OpResult {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, m.name)
        put(MediaStore.MediaColumns.MIME_TYPE, m.mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val target = try {
        resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    } catch (e: Exception) {
        return OpResult(false, e.message ?: e.javaClass.simpleName)
    } ?: return OpResult(false, "sistem menolak membuat file di Download")
    return try {
        if (m.uri.isWeb) {
            val conn = (URL(m.uri.toString()).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android) Pilah")
            }
            try {
                if (conn.responseCode !in 200..299) throw IllegalStateException("server menjawab ${conn.responseCode}")
                conn.inputStream.use { i -> resolver.openOutputStream(target)!!.use { out -> i.copyTo(out) } }
            } finally {
                conn.disconnect()
            }
        } else {
            val input = resolver.openInputStream(m.uri) ?: throw IllegalStateException("file asal tidak bisa dibaca")
            input.use { i -> resolver.openOutputStream(target)!!.use { out -> i.copyTo(out) } }
        }
        resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        OpResult(true)
    } catch (e: Exception) {
        try { resolver.delete(target, null, null) } catch (e2: Exception) {}
        OpResult(false, e.message ?: e.javaClass.simpleName)
    }
}

/** Penampil untuk media dari app lain: foto (zoom cubit) atau video, dengan satu tombol Download. */
@Composable
fun ExternalViewer(media: ExternalMedia, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }

    BackHandler { onClose() }

    fun download() {
        if (saving || saved) return
        saving = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { saveToDownloads(context, media) }
            saving = false
            if (r.ok) {
                saved = true
                Toast.makeText(context, "Tersimpan di folder Download", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(context, "Gagal mengunduh: ${r.error ?: "tidak diketahui"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Default.ArrowBack, "Kembali", tint = Color.White) }
            Text(
                media.name, color = Color.White, style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 4.dp)
            )
            IconButton(onClick = { download() }, enabled = !saving && !saved) {
                when {
                    saving -> CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.dp)
                    saved -> Icon(Icons.Default.Check, "Sudah tersimpan", tint = KeepColor)
                    else -> Icon(Icons.Default.Download, "Download", tint = Color.White)
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (media.isVideo) ExternalVideo(media.uri) else ExternalPhoto(media.uri)
        }
    }
}

@Composable
private fun ExternalPhoto(uri: Uri) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    FullResImage(
        uri,
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 18f)
                    offset = if (scale <= 1.01f) Offset.Zero else offset + pan
                }
            }
            .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
        zoom = ZoomInfo({ scale }, { offset })
    )
}

/** Pemutar video untuk media yang dibuka dari app lain: ketuk = putar/jeda, slider di bawah untuk geser. */
@Composable
private fun ExternalVideo(uri: Uri) {
    val context = LocalContext.current
    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_ONE
            playWhenReady = true
            prepare()
        }
    }
    var ratio by remember(uri) { mutableFloatStateOf(0f) }
    var playing by remember(uri) { mutableStateOf(true) }
    var position by remember(uri) { mutableLongStateOf(0L) }
    var duration by remember(uri) { mutableLongStateOf(0L) }
    var drag by remember(uri) { mutableStateOf<Float?>(null) }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onVideoSizeChanged(v: androidx.media3.common.VideoSize) {
                if (v.height > 0) ratio = v.width * v.pixelWidthHeightRatio / v.height
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0L)
            kotlinx.coroutines.delay(200)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .pointerInput(player) {
                    detectTapGestures {
                        player.playWhenReady = !player.playWhenReady
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { ctx -> android.view.TextureView(ctx).also { player.setVideoTextureView(it) } },
                onRelease = { player.clearVideoTextureView(it) },
                modifier = if (ratio > 0f) Modifier.aspectRatio(ratio) else Modifier.fillMaxSize()
            )
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { player.playWhenReady = !player.playWhenReady }) {
                Icon(
                    if (playing) Icons.Default.Pause
                    else Icons.Default.PlayArrow,
                    "Play/pause", tint = Color.White
                )
            }
            Slider(
                value = (drag ?: position.toFloat()).coerceAtMost(duration.coerceAtLeast(1L).toFloat()),
                onValueChange = { drag = it; player.seekTo(it.toLong()) },
                onValueChangeFinished = { drag?.let { position = it.toLong() }; drag = null },
                valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
                modifier = Modifier.weight(1f)
            )
        }
    }
}
