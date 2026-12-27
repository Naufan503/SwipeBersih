package com.swipebersih.app

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlin.math.abs

/*
 * Pengelompokan foto hasil burst kamera.
 *
 * Kamera menyimpan semua foto satu burst dengan nama yang membawa waktu (sampai milidetik) dan nomor urut, mis.
 *   IMG_20261210_200210734_BURST0001_COVER.jpg ... IMG_20261210_200210734_BURST0004.jpg
 * Waktu di nama itu SAMA untuk semua foto satu burst, sedangkan DATE_TAKEN / DATE_ADDED tiap foto bisa berbeda
 * sedikit karena proses pemrosesan fotonya berbeda. Jadi nama file jadi patokan utama; waktu hanya cadangan.
 */

/** Tanda burst dari nama file: [id] sama untuk satu burst (sudah termasuk folder), [seq] nomor urut tangkapan. */
internal class BurstTag(val id: String, val seq: Int)

// IMG_20261210_200210734_BURST0001_COVER.jpg  (Xiaomi, Oppo, Vivo, Motorola, dll.)
private val BurstNamed = Regex("""(?i)^(.+?)_BURST(\d{1,5})(?:_[^.]*)?\.[A-Za-z0-9]+$""")
// 00001IMG_00001_BURST20261210200210734_COVER.jpg  (Google Pixel)
private val BurstPixel = Regex("""(?i)^(\d{3,6})?.*?BURST(\d{12,})""")
// 20261210_200210_001.jpg  (Samsung dan sejenisnya): waktu di nama sama, hanya nomor urut di belakang berbeda
private val BurstSeq = Regex("""^(.*?\d{8}_\d{6,9})_(\d{1,4})\.[A-Za-z0-9]+$""")

internal fun burstTag(m: Media): BurstTag? {
    if (m.isVideo || m.name.isEmpty()) return null
    BurstNamed.find(m.name)?.let {
        return BurstTag(m.folder + "|" + it.groupValues[1], it.groupValues[2].toInt())
    }
    BurstPixel.find(m.name)?.let {
        return BurstTag(m.folder + "|P" + it.groupValues[2], it.groupValues[1].toIntOrNull() ?: 0)
    }
    BurstSeq.find(m.name)?.let {
        return BurstTag(m.folder + "|S" + it.groupValues[1], it.groupValues[2].toInt())
    }
    return null
}

/** Cadangan untuk foto tanpa tanda di nama: dua tangkapan berurutan yang sangat dekat waktunya dan berukuran sama. */
private fun sameShot(first: Media, prev: Media, b: Media): Boolean =
    b.folder == prev.folder &&
        b.width > 0 && b.width == prev.width && b.height == prev.height &&
        abs(b.date - prev.date) <= 1000L && abs(b.date - first.date) <= 10_000L &&
        // hanya waktu yang punya ketelitian milidetik; DATE_ADDED (detik penuh) terlalu kasar dan bisa sama
        // untuk banyak foto hasil salin massal
        b.date % 1000L != 0L && prev.date % 1000L != 0L

/**
 * Rentang indeks di [list] yang membentuk satu burst. Anggota harus berurutan di daftar. Burst bernama minimal 2 foto,
 * burst yang hanya dikenali dari waktu minimal 3 foto. Media yang cocok dengan [skip] memutus kelompok.
 */
internal fun burstRuns(list: List<Media>, skip: (Media) -> Boolean = { false }): List<IntRange> {
    val out = ArrayList<IntRange>()
    val n = list.size
    var i = 0
    while (i < n) {
        val a = list[i]
        if (skip(a) || a.isVideo) { i++; continue }
        val ta = burstTag(a)
        var j = i + 1
        while (j < n) {
            val b = list[j]
            if (skip(b) || b.isVideo) break
            val tb = burstTag(b)
            val linked = if (ta != null || tb != null) ta != null && tb != null && ta.id == tb.id
            else sameShot(a, list[j - 1], b)
            if (!linked) break
            j++
        }
        if (j - i >= (if (ta != null) 2 else 3)) out += i until j
        i = j
    }
    return out
}

/** Indeks anggota [run] menurut urutan pengambilan (paling awal dulu, paling akhir terakhir). */
internal fun burstOrder(list: List<Media>, run: IntRange): List<Int> {
    val items = run.map { it to burstTag(list[it]) }
    val cmp = if (items.all { it.second != null })
        compareBy<Pair<Int, BurstTag?>>({ it.second!!.seq }, { list[it.first].date }, { list[it.first].name })
    else compareBy<Pair<Int, BurstTag?>>({ list[it.first].date }, { list[it.first].name })
    return items.sortedWith(cmp).map { it.first }
}

/** Teks dengan garis tepi hitam supaya tetap terbaca di atas foto terang, tanpa menggelapkan foto. */
@Composable
internal fun OutlinedLabel(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    Box(modifier) {
        Text(
            text, fontWeight = FontWeight.Bold,
            style = style.copy(color = Color.Black, drawStyle = Stroke(width = 7f, join = StrokeJoin.Round))
        )
        Text(text, fontWeight = FontWeight.Bold, style = style.copy(color = Color.White))
    }
}

/**
 * Pilihan tampilan burst di grid rapat (7 kolom ke atas): true = satu foto sampul per burst (default),
 * false = semua foto burst tampil terpisah. Grid biasa (sampai 6 kolom) selalu menampilkan burst sebagai satu tile "+jumlah".
 */
internal object BurstPrefs {
    private var state: MutableState<Boolean>? = null

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("marks" + Remote.suffix, Context.MODE_PRIVATE)

    private fun state(context: Context): MutableState<Boolean> =
        state ?: mutableStateOf(prefs(context).getBoolean("burstCoarse", true)).also { state = it }

    fun coarseGrouped(context: Context): Boolean = state(context).value

    fun setCoarseGrouped(context: Context, v: Boolean) {
        state(context).value = v
        prefs(context).edit().putBoolean("burstCoarse", v).apply()
    }
}

/**
 * Deretan foto satu burst di penampil. Border di tengah diam (dengan panah ke bawah di atasnya); deretan foto
 * di belakangnya digeser kiri-kanan dan foto yang berada di dalam border langsung jadi foto yang tampil, tanpa animasi.
 * Ukuran setengah dari strip di mode swipe.
 *
 * @param selected indeks di [items] foto yang sedang tampil, -1 jika tidak ada
 * @param onPick dipanggil saat foto di dalam border berganti (karena digeser atau diketuk)
 */
@Composable
internal fun BurstStrip(items: List<Media>, selected: Int, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    val itemSize = 30.dp
    val gap = 2.dp
    val lastIndex = (items.size - 1).coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = selected.coerceIn(0, lastIndex))
    val scope = rememberCoroutineScope()
    val pick by rememberUpdatedState(onPick)
    val selectedNow by rememberUpdatedState(selected)
    val lastNow by rememberUpdatedState(lastIndex)
    // true selama deretan digeser oleh program (ketuk thumbnail): foto langsung ganti sekali, bukan tiap lewat
    var moving by remember { mutableStateOf(false) }
    val stepPx = with(LocalDensity.current) { (itemSize + gap).toPx() }

    // Indeks foto yang tepat di tengah border. Item pertama diberi padding awal setengah lebar, jadi item ke-k ada
    // di tengah saat (indeks item pertama yang terlihat + sisa geser / lebar satu langkah) = k.
    val centered by remember(state) {
        derivedStateOf {
            val frac = state.firstVisibleItemIndex + state.firstVisibleItemScrollOffset / stepPx
            frac.roundToInt().coerceIn(0, lastNow)
        }
    }

    // geser deretan -> foto yang tampil ikut berganti seketika
    LaunchedEffect(state) {
        snapshotFlow { if (state.isScrollInProgress && !moving) centered else -1 }
            .distinctUntilChanged()
            .collect { i -> if (i >= 0 && i != selectedNow) pick(i) }
    }
    // setelah geser berhenti, rapatkan foto terdekat tepat ke tengah border
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }
            .distinctUntilChanged()
            .filter { !it }
            .collect {
                if (state.firstVisibleItemScrollOffset != 0) state.animateScrollToItem(centered)
            }
    }
    // foto diganti dari luar: pindahkan deretan ke foto itu
    LaunchedEffect(selected, items.size) {
        if (selected in items.indices && !state.isScrollInProgress && centered != selected) {
            state.scrollToItem(selected)
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val sidePad = ((maxWidth - itemSize) / 2).coerceAtLeast(0.dp)
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(20.dp), tint = Color.White)
            Box(Modifier.fillMaxWidth().height(itemSize + 6.dp)) {
                LazyRow(
                    state = state,
                    contentPadding = PaddingValues(horizontal = sidePad),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(items, key = { _, m -> m.key }) { i, m ->
                        Box(
                            Modifier.size(itemSize).clickable {
                                moving = true
                                pick(i)
                                scope.launch {
                                    try { state.animateScrollToItem(i) } finally { moving = false }
                                }
                            }
                        ) {
                            Thumb(m, 64, Modifier.fillMaxSize())
                        }
                    }
                }
                // border diam di tengah, di depan deretan foto
                Box(
                    Modifier.align(Alignment.Center).size(itemSize + 6.dp).border(2.dp, Color.White)
                )
            }
        }
    }
}
