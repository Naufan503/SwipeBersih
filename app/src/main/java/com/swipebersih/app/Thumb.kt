package com.swipebersih.app

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Thumbnail kualitas rendah dari cache thumbnail sistem (ContentResolver.loadThumbnail).
 * Ukuran dibulatkan ke beberapa "bucket" supaya zoom-out ke puluhan kolom tetap ringan.
 */
object ThumbCache {
    private val buckets = intArrayOf(48, 96, 192, 384, 640)
    private val cache = object : LruCache<String, Bitmap>(64 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    fun bucketFor(px: Int): Int = buckets.firstOrNull { it >= px } ?: buckets.last()

    /** Bitmap terbaik yang sudah ada di cache dengan ukuran >= bucket yang diminta. */
    fun best(key: String, bucket: Int): Bitmap? {
        for (b in buckets) {
            if (b >= bucket) cache.get("$key@$b")?.let { return it }
        }
        return null
    }

    fun load(context: Context, m: Media, bucket: Int): Bitmap? = try {
        context.contentResolver.loadThumbnail(m.uri, Size(bucket, bucket), null)
            .also { cache.put("${m.key}@$bucket", it) }
    } catch (e: Exception) {
        null
    }
}

private val loadGate = Semaphore(6)

@Composable
fun Thumb(m: Media, px: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bucket = ThumbCache.bucketFor(px)
    val bmp by produceState<ImageBitmap?>(ThumbCache.best(m.key, bucket)?.asImageBitmap(), m.key, bucket) {
        val cached = ThumbCache.best(m.key, bucket)
        if (cached != null) {
            value = cached.asImageBitmap()
        } else {
            val loaded = withContext(Dispatchers.IO) {
                loadGate.withPermit { ThumbCache.load(context, m, bucket) }
            }
            if (loaded != null) value = loaded.asImageBitmap()
        }
    }
    Box(modifier.background(Color(0xFF202020))) {
        bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}
