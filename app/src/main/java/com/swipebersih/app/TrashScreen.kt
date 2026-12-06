package com.swipebersih.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

@Composable
fun TrashScreen(
    items: List<Media>,
    onBack: (() -> Unit)?,
    onRestore: (Set<String>) -> Unit,
    onDelete: (List<Media>) -> Unit
) {
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf(false) }
    // Tanpa pilihan, aksi berlaku untuk semua
    val target = items.filter { selected.isEmpty() || it.key in selected }
    val suffix = if (selected.isEmpty()) "semua" else "(${target.size})"

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Kembali") }
            } else {
                Spacer(Modifier.width(16.dp))
            }
            Text("Akan dihapus: ${items.size} • ${sizeText(items.sumOf { it.size })}",
                Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium)
        }
        Text("Ketuk untuk memilih", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
        LazyVerticalGrid(GridCells.Fixed(3), Modifier.weight(1f)) {
            items(items, key = { it.key }) { m ->
                val on = m.key in selected
                Box(
                    Modifier.aspectRatio(1f).padding(2.dp)
                        .clickable { selected = if (on) selected - m.key else selected + m.key }
                        .border(if (on) 3.dp else 0.dp, if (on) Color.White else Color.Transparent)
                ) {
                    AsyncImage(m.uri, null, Modifier.fillMaxSize().padding(3.dp), contentScale = ContentScale.Crop)
                    if (m.isVideo) Icon(Icons.Default.PlayArrow, "Video", Modifier.align(Alignment.TopStart))
                    if (on) Icon(Icons.Default.CheckCircle, null, Modifier.align(Alignment.TopEnd))
                    Text(sizeText(m.size), Modifier.align(Alignment.BottomStart).background(Color.Black),
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { onRestore(target.map { it.key }.toSet()); selected = emptySet() },
                enabled = target.isNotEmpty(),
                modifier = Modifier.weight(1f)
            ) { Text("Restore $suffix") }
            Button(
                onClick = { confirm = true },
                enabled = target.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = EraseColor, contentColor = Color.White),
                modifier = Modifier.weight(1f)
            ) { Text("Hapus permanen $suffix") }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Hapus permanen?") },
            text = {
                Text("${target.size} file (${sizeText(target.sumOf { it.size })}) akan dihapus dan tidak bisa dikembalikan.")
            },
            confirmButton = {
                TextButton(onClick = { confirm = false; onDelete(target); selected = emptySet() }) {
                    Text("Ya, hapus", color = EraseColor)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Batal") } }
        )
    }
}
