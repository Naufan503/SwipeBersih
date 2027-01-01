package com.swipebersih.app

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Kemajuan transfer: persen, kecepatan, sisa MB, perkiraan waktu. [update] boleh dipanggil dari thread IO. */
class TransferMeter(private val total: Long) {
    private val start = SystemClock.elapsedRealtime()
    private var last = 0L
    var done by mutableLongStateOf(0L)
        private set
    var label by mutableStateOf("")

    fun update(bytes: Long) {
        val now = SystemClock.elapsedRealtime()
        if (now - last < 200 && bytes < total) return
        last = now
        done = bytes
    }

    @Composable
    fun View() {
        val mb = 1024f * 1024f
        val seconds = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1) / 1000f
        val speed = done / seconds
        val left = (total - done).coerceAtLeast(0)
        val eta = if (speed > 0) (left / speed).toInt() else 0
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            if (total > 0) LinearProgressIndicator(
                progress = { (done.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()
            ) else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                "%.1f MB/s • sisa %.1f MB • ±%d:%02d".format(speed / mb, left / mb, eta / 60, eta % 60),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}
