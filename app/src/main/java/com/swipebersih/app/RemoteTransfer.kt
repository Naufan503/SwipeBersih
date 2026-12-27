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
    var status by remember { mutableStateOf<String?>(null) }
    var move by remember { mutableStateOf(false) }
    fun toast(t: String) = Toast.makeText(context, t, Toast.LENGTH_LONG).show()

    val deleter = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {}
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val clip = r.data?.clipData
        val uris = if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri } else listOfNotNull(r.data?.data)
        scope.launch {
            val sent = uris.filterIndexed { i, uri ->
                status = "Mengirim ${i + 1}/${uris.size}"
                withContext(Dispatchers.IO) { runCatching { Remote.upload(context, uri, folder) }.isSuccess }
            }
            status = null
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
            c.items.forEachIndexed { i, m ->
                status = "Menyimpan ${i + 1}/${c.items.size}"
                val done = withContext(Dispatchers.IO) {
                    copyMedia(context, m, "DCIM/Laptop/").ok.also {
                        // Potong: file di laptop masuk .trash, hanya kalau salinannya berhasil
                        if (it && c.cut) runCatching { Remote.trash(listOf(m.key)) }
                    }
                }
                if (done) ok++
            }
            status = null
            toast("$ok dari ${c.items.size} file tersimpan di HP (DCIM/Laptop)")
            onDone()
        }
    }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically
    ) {
        val s = status
        if (s != null) Text(s, Modifier.padding(12.dp))
        else {
            TextButton(onClick = { pick(false) }) { Text("Salin dari HP") }
            TextButton(onClick = { pick(true) }) { Text("Pindah dari HP") }
            if (clipboard != null) TextButton(onClick = { save(clipboard) }) { Text("Tempel ke HP (${clipboard.items.size})") }
        }
    }
}
