package com.swipebersih.app

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Mode "pilih media untuk app lain": Pilah dibuka lewat GET_CONTENT / OPEN_DOCUMENT / PICK (mis. tombol unggah di
 * app lain). Mode select aktif terus, jumlah pilihan dibatasi [limit] (1 = ceklis baru menggantikan yang lama),
 * tombol Select (biru) = batal, tombol bulat besar = kirim pilihan ke app asal.
 */
class PickMode(
    val limit: Int,
    private val patterns: List<String>,
    val onCancel: () -> Unit,
    val onDone: (List<Media>) -> Unit
) {
    /** Apakah media ini sesuai jenis yang diminta app asal (gambar, video, atau semua). */
    fun accepts(m: Media): Boolean {
        if (patterns.isEmpty()) return true
        val mime = m.mime.lowercase().ifEmpty { if (m.isVideo) "video/" else "image/" }
        return patterns.any { p ->
            when {
                p == "*/*" || p == "*" -> true
                p.endsWith("/*") -> mime.startsWith(p.dropLast(1))
                else -> mime == p
            }
        }
    }
}

/** Null = Pilah dibuka biasa (bukan sebagai pemilih untuk app lain). */
val LocalPick = compositionLocalOf<PickMode?> { null }

class PickSpec(val limit: Int, val patterns: List<String>)

private const val ExtraPickMax = "android.provider.extra.PICK_IMAGES_MAX"
private const val ActionPickImages = "android.provider.action.PICK_IMAGES"

/** Baca intent yang membuka app; null jika bukan permintaan memilih media. */
fun parsePick(intent: Intent?): PickSpec? {
    intent ?: return null
    val action = intent.action
    if (action != Intent.ACTION_GET_CONTENT && action != Intent.ACTION_OPEN_DOCUMENT &&
        action != Intent.ACTION_PICK && action != ActionPickImages
    ) return null

    val raw = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList()
        ?: listOfNotNull(intent.type)
    val patterns = raw.mapNotNull { t ->
        val x = t.lowercase()
        when {
            x == "vnd.android.cursor.dir/image" -> "image/*"
            x == "vnd.android.cursor.dir/video" -> "video/*"
            else -> x
        }
    }.toMutableList()
    // ACTION_PICK tanpa tipe: lihat alamat data (MediaStore.Images / Video)
    if (patterns.isEmpty()) {
        val d = intent.data?.toString() ?: ""
        if (d.contains("/video/")) patterns += "video/*" else if (d.contains("/images/")) patterns += "image/*"
    }

    val max = intent.getIntExtra(ExtraPickMax, -1)
    val multiple = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) ||
        (action == ActionPickImages && max > 1)
    val limit = if (!multiple) 1 else if (max >= 1) max else Int.MAX_VALUE
    return PickSpec(limit, patterns)
}

/** Hasil untuk app asal: data = media pertama, ClipData = semua media; izin baca diberikan sementara. */
fun buildPickResult(list: List<Media>): Intent {
    val out = Intent()
    val clip = ClipData.newRawUri("pilah", list.first().uri)
    list.drop(1).forEach { clip.addItem(ClipData.Item(it.uri)) }
    out.data = list.first().uri
    out.clipData = clip
    out.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return out
}

/** Tombol bulat besar: selesai memilih, kirim ke app asal. */
@Composable
fun BoxScope.PickDoneButton(count: Int, limit: Int, onClick: () -> Unit) {
    val enabled = count > 0
    Column(
        Modifier.align(Alignment.BottomEnd).padding(end = 34.dp, bottom = 16.dp).size(96.dp)
            .clip(CircleShape)
            .background(if (enabled) SelectBlue else Color(0xFF424242))
            .clickable(enabled = enabled, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Default.Check, null, Modifier.size(28.dp), tint = if (enabled) Color.White else Color(0xFF9E9E9E))
        Text(
            "Selesai", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge,
            color = if (enabled) Color.White else Color(0xFF9E9E9E)
        )
        Text(
            "Kirim " + if (limit == Int.MAX_VALUE) "$count" else "$count/$limit",
            style = MaterialTheme.typography.labelSmall, color = if (enabled) Color.White else Color(0xFF9E9E9E)
        )
    }
}
