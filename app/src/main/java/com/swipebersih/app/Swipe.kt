package com.swipebersih.app

import android.app.Activity
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val KeepColor = Color(0xFF2E9D57)
val EraseColor = Color(0xFFD93A3A)

private val ChipWidth = 100.dp

private data class Step(val key: String, val wasErased: Boolean, val wasKept: Boolean, val wasFav: Boolean)

@Composable
fun SwipeScreen(
    media: List<Media>,
    erased: Set<String>,
    kept: Set<String>,
    favs: Set<String>,
    store: Store,
    initialFolder: String?,
    onMark: (Set<String>, Set<String>) -> Unit,
    onFavs: (Set<String>) -> Unit,
    onExit: () -> Unit,
    onOpenErase: () -> Unit
) {
    var group by remember { mutableStateOf(if (initialFolder != null) Group.FOLDER else Group.ALL) }
    var groupValue by remember { mutableStateOf<String?>(initialFolder) }
    var sort by remember { mutableStateOf(Sort.NEWEST) }
    var currentKey by remember { mutableStateOf<String?>(null) }
    var right by remember { mutableStateOf(store.buttonsRight) }
    var skip by remember { mutableStateOf(store.skipMarked) }
    var zoomed by remember { mutableStateOf(false) }
    val history = remember { mutableStateListOf<Step>() }

    BackHandler { onExit() }

    fun update(newErased: Set<String>, newKept: Set<String>) = onMark(newErased, newKept)

    val groups = remember(media, group) {
        media.sortedByDescending { it.date }.map { groupName(it, group) }.distinct()
            .let { if (group == Group.FOLDER) it.sorted() else it }
    }
    val selectedGroup = groupValue?.takeIf { it in groups } ?: groups.firstOrNull()
    val items = remember(media, group, selectedGroup, sort) {
        media.filter { groupName(it, group) == selectedGroup }.sortedFor(sort)
    }

    fun undecided(m: Media) = m.key !in erased && m.key !in kept
    // Jika belum ada pilihan, lanjutkan dari media pertama yang belum diproses
    val index = items.indexOfFirst { it.key == currentKey }.takeIf { it >= 0 }
        ?: if (skip) items.indexOfFirst { undecided(it) }.coerceAtLeast(0) else 0
    val current = items.getOrNull(index)

    fun decide(erase: Boolean) {
        val m = current ?: return
        history.add(Step(m.key, m.key in erased, m.key in kept, m.key in favs))
        if (erase) update(erased + m.key, kept - m.key) else update(erased - m.key, kept + m.key)
        val next = if (skip) {
            items.drop(index + 1).firstOrNull { undecided(it) }
                ?: items.take(index).firstOrNull { undecided(it) }
                ?: items.getOrNull(index + 1)
                ?: m
        } else {
            items.getOrNull(index + 1) ?: m
        }
        currentKey = next.key
    }

    fun undo() {
        if (history.isEmpty()) return
        val step = history.removeAt(history.lastIndex)
        update(
            if (step.wasErased) erased + step.key else erased - step.key,
            if (step.wasKept) kept + step.key else kept - step.key
        )
        onFavs(if (step.wasFav) favs + step.key else favs - step.key)
        currentKey = step.key
    }

    // Geser ke bawah: tandai favorit (sekaligus Keep, lanjut ke berikutnya). Jika sudah favorit: lepas tanda.
    fun favorite() {
        val m = current ?: return
        if (m.key in favs) {
            onFavs(favs - m.key)
            return
        }
        history.add(Step(m.key, m.key in erased, m.key in kept, false))
        onFavs(favs + m.key)
        update(erased - m.key, kept + m.key)
        val next = if (skip) {
            items.drop(index + 1).firstOrNull { undecided(it) }
                ?: items.take(index).firstOrNull { undecided(it) }
                ?: items.getOrNull(index + 1)
                ?: m
        } else {
            items.getOrNull(index + 1) ?: m
        }
        currentKey = next.key
    }

    fun resetPosition() {
        currentKey = null
        history.clear()
    }

    // UI disembunyikan dengan alpha supaya tata letak tidak bergeser saat zoom
    val ui = Modifier.alpha(if (zoomed) 0f else 1f)

    Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
        Column(ui.zIndex(0f)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onExit, enabled = !zoomed) {
                    Icon(Icons.Default.ArrowBack, "Kembali")
                }
                Column(Modifier.weight(1f)) {
                    Text(current?.folder ?: "Tidak ada media", style = MaterialTheme.typography.titleLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (current != null) {
                        val inFolder = media.filter { it.folder == current.folder }
                        Text("${index + 1}/${items.size} • ${sizeText(inFolder.sumOf { it.size })}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                val marked = media.filter { it.key in erased }
                Column(Modifier.padding(end = 8.dp), horizontalAlignment = Alignment.End) {
                    Text("${marked.size} file", style = MaterialTheme.typography.labelMedium)
                    Text(sizeText(marked.sumOf { it.size }), color = EraseColor,
                        style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(onClick = onOpenErase, enabled = !zoomed) {
                    Icon(Icons.Default.Delete, null, tint = EraseColor)
                    Text(" Erase")
                }
            }
            Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Picker(group.label, Group.entries.map { it.label }) {
                    group = Group.entries[it]; groupValue = null; resetPosition()
                }
                if (group != Group.ALL) {
                    Box(Modifier.weight(1f)) {
                        Picker(selectedGroup ?: "-", groups) { groupValue = groups[it]; resetPosition() }
                    }
                }
                Picker(sort.label, Sort.entries.map { it.label }) { sort = Sort.entries[it]; resetPosition() }
            }
        }

        // zIndex lebih tinggi: foto yang di-zoom digambar di atas area lain
        // Dipotong ke area media saat tidak di-zoom: foto yang digeser ke bawah (favorit) tidak menimpa panel dan tombol.
        // Saat di-zoom UI disembunyikan, jadi foto boleh melebar ke area lain.
        Box(Modifier.weight(1f).fillMaxWidth().zIndex(1f).then(if (zoomed) Modifier else Modifier.clipToBounds())) {
            if (current != null) {
                key(current.key) {
                    Viewer(current, isFav = current.key in favs, onZoom = { zoomed = it }, onSwipe = { decide(it) }, onFavorite = { favorite() })
                }
            }
        }

        if (current != null) {
            Row(
                ui.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = skip,
                    enabled = !zoomed,
                    onClick = {
                        currentKey = current.key // tetap di media yang sedang dilihat
                        skip = !skip
                        store.skipMarked = skip
                    },
                    modifier = Modifier.width(ChipWidth),
                    label = { Text("Skip") },
                    leadingIcon = { Icon(Icons.Default.SkipNext, null, Modifier.size(18.dp)) }
                )
                Spacer(Modifier.width(8.dp))
                AssistChip(
                    onClick = { right = !right; store.buttonsRight = right },
                    enabled = !zoomed,
                    modifier = Modifier.width(ChipWidth),
                    label = { Text("Swap") },
                    leadingIcon = { Icon(Icons.Default.SwapHoriz, null, Modifier.size(18.dp)) }
                )
                Spacer(Modifier.weight(1f))
                if (current.key in favs) {
                    Icon(Icons.Default.Star, "Favorit", Modifier.padding(end = 8.dp), tint = Color(0xFFFFC107))
                }
                val (status, color) = when (current.key) {
                    in erased -> "ERASE" to EraseColor
                    in kept -> "KEEP" to KeepColor
                    else -> "BELUM DIPILIH" to Color.Gray
                }
                Text(status, color = color, style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.border(2.dp, color, RoundedCornerShape(8.dp))
                        .padding(horizontal = 16.dp, vertical = 4.dp))
            }
        }

        Box(ui.fillMaxWidth()) {
            Strip(items, index, erased, kept, favs) { if (!zoomed) currentKey = items[it].key }
        }

        Row(
            ui.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val buttons: @Composable () -> Unit = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RoundButton(Icons.Default.Delete, "Erase", EraseColor, !zoomed && current != null) { decide(true) }
                    RoundButton(Icons.Default.Undo, "Undo", Color.DarkGray, !zoomed && history.isNotEmpty()) { undo() }
                    RoundButton(Icons.Default.Check, "Keep", KeepColor, !zoomed && current != null) { decide(false) }
                }
            }
            if (right) {
                InfoCard(current, Modifier.weight(1f), Alignment.Start)
                buttons()
            } else {
                buttons()
                InfoCard(current, Modifier.weight(1f), Alignment.End)
            }
        }
    }
}

@Composable
private fun InfoCard(m: Media?, modifier: Modifier, align: Alignment.Horizontal) {
    val context = LocalContext.current
    val info by produceState(Info("", ""), m?.key) {
        value = Info("", "")
        if (m != null) value = withContext(Dispatchers.IO) { loadInfo(context, m) }
    }
    Column(modifier, horizontalAlignment = align) {
        if (m != null) {
            val style = MaterialTheme.typography.labelMedium
            Text("${dateText(m.date)} • ${sizeText(m.size)}", style = style, maxLines = 1)
            InfoDivider()
            Text(info.detail.ifBlank { " " }, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            InfoDivider()
            // baris perangkat dibiarkan kosong jika tidak ada, supaya tinggi tidak berubah
            MarqueeText(info.device.ifBlank { " " }, style, align == Alignment.End)
        }
    }
}

@Composable
private fun InfoDivider() {
    HorizontalDivider(Modifier.padding(vertical = 3.dp), thickness = 1.dp, color = Color(0xFF383838))
}

/**
 * Teks satu baris. Jika tidak muat: diam sebentar, geser sampai ujung, diam, balik lagi.
 * Bisa digeser dengan jari; animasi lanjut setelah jari dilepas.
 */
@Composable
private fun MarqueeText(text: String, style: androidx.compose.ui.text.TextStyle, alignEnd: Boolean) {
    val scroll = rememberScrollState()
    LaunchedEffect(text, scroll.maxValue) {
        if (scroll.maxValue <= 0) return@LaunchedEffect
        while (true) {
            for (target in intArrayOf(scroll.maxValue, 0)) {
                delay(1500)
                snapshotFlow { scroll.isScrollInProgress }.first { !it }
                try {
                    val distance = kotlin.math.abs(scroll.value - target)
                    scroll.animateScrollTo(target, tween(distance * 12 + 1, easing = LinearEasing))
                } catch (e: CancellationException) {
                    ensureActive() // dibatalkan karena jari menyentuh: lanjut setelah dilepas
                    snapshotFlow { scroll.isScrollInProgress }.first { !it }
                    delay(1500)
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val boxWidth = maxWidth
        Row(Modifier.horizontalScroll(scroll)) {
            Text(
                text, style = style, maxLines = 1, softWrap = false,
                textAlign = if (alignEnd) TextAlign.End else TextAlign.Start,
                modifier = Modifier.widthIn(min = boxWidth)
            )
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, color: Color, enabled: Boolean, onClick: () -> Unit) {
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(68.dp),
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = Color.White)
    ) { Icon(icon, label, Modifier.size(34.dp)) }
}

@Composable
private fun Picker(label: String, options: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("$label ▾", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { i, text ->
                DropdownMenuItem(text = { Text(text) }, onClick = { open = false; onPick(i) })
            }
        }
    }
}

@Composable
private fun Strip(items: List<Media>, index: Int, erased: Set<String>, kept: Set<String>, favs: Set<String>, onClick: (Int) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(index, items) {
        if (items.isNotEmpty()) state.animateScrollToItem((index - 2).coerceAtLeast(0))
    }
    LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.height(64.dp)) {
        itemsIndexed(items, key = { _, m -> m.key }) { i, m ->
            val mark = when (m.key) {
                in erased -> EraseColor
                in kept -> KeepColor
                else -> null
            }
            Box(
                Modifier.size(60.dp)
                    .border(if (i == index) 3.dp else 0.dp, if (i == index) Color.White else Color.Transparent)
                    .padding(3.dp)
                    .clickable { onClick(i) }
            ) {
                Thumb(m, 128, Modifier.fillMaxSize())
                if (m.isVideo) Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp).align(Alignment.TopStart))
                if (m.key in favs) Icon(Icons.Default.Star, null, Modifier.size(16.dp).align(Alignment.TopEnd), tint = Color(0xFFFFC107))
                if (mark != null) {
                    Icon(
                        if (mark == EraseColor) Icons.Default.Delete else Icons.Default.Check, null,
                        Modifier.align(Alignment.BottomEnd).size(20.dp).background(mark, CircleShape).padding(3.dp),
                        tint = Color.White
                    )
                }
            }
        }
    }
}
