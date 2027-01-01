package com.swipebersih.app

import android.app.Activity
import android.content.Intent
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Transfer dua arah di mode Viewer. [folder] = folder tujuan di laptop untuk file dari HP. */
@Composable
fun RemoteTransferRow(clipboard: Clip?, folder: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var meter by remember { mutableStateOf<TransferMeter?>(null) }
    var move by remember { mutableStateOf(false) }
    fun toast(t: String) = Toast.makeText(context, t, Toast.LENGTH_LONG).show()

    val deleter = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {}
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val clip = r.data?.clipData
        val uris = if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri } else listOfNotNull(r.data?.data)
        scope.launch {
            val sizes = withContext(Dispatchers.IO) {
                uris.map { u -> runCatching { context.contentResolver.openFileDescriptor(u, "r")!!.use { it.statSize } }.getOrDefault(0L) }
            }
            val progress = TransferMeter(sizes.sum())
            meter = progress
            var before = 0L
            val sent = uris.filterIndexed { i, uri ->
                progress.label = "Mengirim ke laptop ${i + 1}/${uris.size}"
                val ok = withContext(Dispatchers.IO) {
                    runCatching { Remote.upload(context, uri, folder) { n, _ -> progress.update(before + n) } }.isSuccess
                }
                before += sizes[i]
                ok
            }
            meter = null
            toast("${sent.size} dari ${uris.size} file terkirim ke $folder")
            onDone()
            // Pindah: hanya yang sudah terkirim. Android tetap meminta izin hapus di HP.
            if (move && sent.isNotEmpty()) runCatching {
                val request = MediaStore.createDeleteRequest(context.contentResolver, sent)
                deleter.launch(IntentSenderRequest.Builder(request.intentSender).build())
            }.onFailure { toast("File asal di HP tidak bisa dihapus") }
        }
    }
    fun pick(cut: Boolean) {
        move = cut
        picker.launch(
            Intent(Intent.ACTION_GET_CONTENT).setPackage(context.packageName).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        )
    }
    fun save(c: Clip) {
        scope.launch {
            var ok = 0
            val progress = TransferMeter(c.items.sumOf { it.size })
            meter = progress
            var before = 0L
            c.items.forEachIndexed { i, m ->
                progress.label = "Menyalin ke HP ${i + 1}/${c.items.size}: ${m.name}"
                val done = withContext(Dispatchers.IO) {
                    runCatching {
                        Remote.download(context, "/file/${Remote.idOf(m)}", m.name, m.mime, m.isVideo, m.date) { n, _ ->
                            progress.update(before + n)
                        }
                        // Potong: file di laptop masuk .trash, hanya kalau salinannya berhasil
                        if (c.cut) runCatching { Remote.trash(listOf(m.key)) }
                    }.isSuccess
                }
                before += m.size
                if (done) ok++
            }
            meter = null
            toast("$ok dari ${c.items.size} file tersimpan di HP (DCIM/Laptop)")
            onDone()
        }
    }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically
    ) {
        val progress = meter
        if (progress != null) progress.View()
        else {
            TextButton(onClick = { pick(false) }) { Text("Salin dari HP") }
            TextButton(onClick = { pick(true) }) { Text("Pindah dari HP") }
            if (clipboard != null) TextButton(onClick = { save(clipboard) }) { Text("Tempel ke HP (${clipboard.items.size})") }
        }
    }
}
