package com.swipebersih.app

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer

/** Naik setiap ada salinan baru, supaya galeri memuat ulang. */
object TrimEvents { var saved by mutableIntStateOf(0) }

private fun clock(seconds: Float): String {
    val t = (seconds * 10).toInt()
    return "%d:%02d.%d".format(t / 600, t / 10 % 60, t % 10)
}

/** Menerima "75", "1:15" atau "1:15.5". */
private fun parseClock(text: String): Float? {
    val parts = text.trim().replace(',', '.').split(":")
    if (parts.size > 3) return null
    var total = 0f
    for (p in parts) total = total * 60 + (p.toFloatOrNull() ?: return null)
    return total
}

@Composable
fun TrimDialog(m: Media, durationMs: Long, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val length = durationMs / 1000f
    var range by remember { mutableStateOf(0f..length) }
    var from by remember { mutableStateOf(clock(0f)) }
    var to by remember { mutableStateOf(clock(length)) }
    var busy by remember { mutableStateOf(false) }
    var meter by remember { mutableStateOf<TransferMeter?>(null) }

    val start = parseClock(from)
    val end = parseClock(to)
    val valid = start != null && end != null && start >= 0 && end <= length + 0.1f && end - start >= 0.5f

    fun run(done: String, work: suspend () -> Unit) {
        busy = true
        scope.launch {
            val error = withContext(Dispatchers.IO) { runCatching { work() }.exceptionOrNull() }
            busy = false
            meter = null
            Toast.makeText(context, error?.let { "Gagal: ${it.message}" } ?: done, Toast.LENGTH_LONG).show()
            if (error == null) { TrimEvents.saved++; onDismiss() }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Potong video") },
        text = {
            Column {
                RangeSlider(
                    value = range, valueRange = 0f..length, enabled = !busy,
                    onValueChange = { range = it; from = clock(it.start); to = clock(it.endInclusive) }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    fun sync() {
                        val a = parseClock(from) ?: return
                        val b = parseClock(to) ?: return
                        if (a in 0f..b && b <= length + 0.1f) range = a..b.coerceAtMost(length)
                    }
                    val keys = KeyboardOptions(keyboardType = KeyboardType.Text)
                    OutlinedTextField(from, { from = it; sync() }, Modifier.weight(1f), label = { Text("Awal") },
                        singleLine = true, enabled = !busy, keyboardOptions = keys)
                    OutlinedTextField(to, { to = it; sync() }, Modifier.weight(1f), label = { Text("Akhir") },
                        singleLine = true, enabled = !busy, keyboardOptions = keys)
                }
                Text(
                    if (valid) "Hasil: ${clock(end!! - start!!)} (salinan, awal bisa mundur ke keyframe terdekat)"
                    else "Isi menit:detik, minimal 0,5 detik",
                    style = MaterialTheme.typography.bodySmall
                )
                val p = meter
                if (p != null) p.View() else if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Row {
                if (Remote.active) TextButton(enabled = valid && !busy, onClick = {
                    val path = "/trimfile/${Remote.idOf(m)}?s=$start&e=$end"
                    val name = m.name.substringBeforeLast('.') + "_potong." + m.name.substringAfterLast('.', "mp4")
                    run("Tersimpan di HP (DCIM/Laptop)") {
                        var progress: TransferMeter? = null
                        Remote.download(context, path, name, m.mime, true, m.date) { n, total ->
                            val pm = progress ?: TransferMeter(total).also {
                                it.label = "Menyalin ke HP"; progress = it; meter = it
                            }
                            pm.update(n)
                        }
                    }
                }) { Text("Ke HP") }
                TextButton(enabled = valid && !busy, onClick = {
                    run(if (Remote.active) "Salinan tersimpan di laptop" else "Salinan tersimpan") {
                        if (Remote.active) Remote.trim(m, start!!.toDouble(), end!!.toDouble())
                        else trimLocal(context, m, (start!! * 1_000_000).toLong(), (end!! * 1_000_000).toLong())
                    }
                }) { Text(if (Remote.active) "Simpan di laptop" else "Simpan salinan") }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Batal") } }
    )
}

/** Potong tanpa encode ulang (cepat, kualitas tetap). */
private fun trimLocal(context: Context, m: Media, startUs: Long, endUs: Long) {
    val resolver = context.contentResolver
    val folder = m.relPath.takeIf { p -> listOf("DCIM/", "Movies/", "Pictures/").any { p.startsWith(it) } } ?: "Movies/Pilah/"
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, m.name.substringBeforeLast('.').ifBlank { "video" } + "_potong.mp4")
        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val out = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        ?: throw IOException("tidak bisa membuat file")
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, m.uri, null)
        resolver.openFileDescriptor(out, "rw")!!.use { fd ->
            val muxer = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val tracks = HashMap<Int, Int>()
                var max = 4 * 1024 * 1024
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        max = maxOf(max, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                    tracks[i] = muxer.addTrack(format)
                    extractor.selectTrack(i)
                }
                MediaMetadataRetriever().let { r ->
                    r.setDataSource(context, m.uri)
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
                        ?.let { muxer.setOrientationHint(it) }
                    r.release()
                }
                muxer.start()
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val base = extractor.sampleTime.coerceAtLeast(0)
                val buffer = ByteBuffer.allocate(max)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val track = extractor.sampleTrackIndex
                    if (track < 0) break
                    val time = extractor.sampleTime
                    if (time > endUs) { extractor.unselectTrack(track); continue }
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, size, (time - base).coerceAtLeast(0), flags)
                    muxer.writeSampleData(tracks.getValue(track), buffer, info)
                    extractor.advance()
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
        }
        resolver.update(out, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        resolver.delete(out, null, null)
        throw IOException("Format video ini tidak bisa dipotong di HP")
    } finally {
        extractor.release()
    }
}
