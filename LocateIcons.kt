package com.swipebersih.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Ikon media (bingkai foto) dengan [arrows] panah yang mengarah ke dalamnya. */
private fun locateIcon(name: String, arrows: Int): ImageVector {
    val ink = SolidColor(Color.Black)
    return ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        // bingkai media + gunung
        path(stroke = ink, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(11.5f, 6f); lineTo(19.5f, 6f)
            arcTo(2f, 2f, 0f, false, true, 21.5f, 8f); lineTo(21.5f, 16f)
            arcTo(2f, 2f, 0f, false, true, 19.5f, 18f); lineTo(11.5f, 18f)
            arcTo(2f, 2f, 0f, false, true, 9.5f, 16f); lineTo(9.5f, 8f)
            arcTo(2f, 2f, 0f, false, true, 11.5f, 6f); close()
            moveTo(10f, 16.2f); lineTo(13.5f, 11.8f); lineTo(16.2f, 14.8f); lineTo(18f, 12.8f); lineTo(21f, 16.2f)
        }
        // matahari kecil
        path(fill = ink) {
            moveTo(16.4f, 9.2f)
            arcTo(1.2f, 1.2f, 0f, true, true, 18.8f, 9.2f)
            arcTo(1.2f, 1.2f, 0f, true, true, 16.4f, 9.2f); close()
        }
        // panah ke arah media: satu panah di tengah, atau dua panah (atas dan bawah)
        val ys = if (arrows == 1) listOf(12f) else listOf(9f, 15f)
        path(stroke = ink, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            for (y in ys) {
                moveTo(2f, y); lineTo(8f, y)
                moveTo(5.6f, y - 2.4f); lineTo(8f, y); lineTo(5.6f, y + 2.4f)
            }
        }
    }.build()
}

/** Cari media ini di tampilan Semua media (tetap di sana, 4 kolom, media berkedip). Satu panah. */
val LocateAllIcon: ImageVector by lazy { locateIcon("LocateAll", 1) }

/** Pindah ke folder tempat media berada (4 kolom, media berkedip). Dua panah. */
val LocateFolderIcon: ImageVector by lazy { locateIcon("LocateFolder", 2) }
