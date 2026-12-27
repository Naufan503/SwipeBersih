package com.swipebersih.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import java.io.File
import java.io.FileNotFoundException

/**
 * File di laptop tampil sebagai content:// biasa, jadi penampil, zoom, video, EXIF dan thumbnail
 * memakai kode yang sama dengan galeri HP. Isi file dibaca per potongan, hanya bagian yang diminta.
 */
class RemoteProvider : ContentProvider() {
    override fun onCreate() = true

    private fun media(uri: Uri): Media =
        uri.lastPathSegment?.toLongOrNull()?.let { Remote.items[it] } ?: throw FileNotFoundException("$uri")

    override fun getType(uri: Uri): String? = runCatching { media(uri).mime }.getOrNull()

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("hanya baca")
        val m = media(uri)
        val id = uri.lastPathSegment!!.toLong()
        val thread = HandlerThread("remote-file").apply { start() }
        val callback = object : ProxyFileDescriptorCallback() {
            private var start = -1L
            private var chunk = ByteArray(0)
            override fun onGetSize() = m.size
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                var done = 0
                while (done < size && offset + done < m.size) {
                    val pos = offset + done
                    if (start < 0 || pos < start || pos >= start + chunk.size) {
                        chunk = try {
                            Remote.range(id, pos, CHUNK)
                        } catch (e: Exception) {
                            throw ErrnoException("read", OsConstants.EIO)
                        }
                        start = pos
                        if (chunk.isEmpty()) break
                    }
                    val from = (pos - start).toInt()
                    val n = minOf(size - done, chunk.size - from)
                    System.arraycopy(chunk, from, data, done, n)
                    done += n
                }
                return done
            }
            override fun onRelease() { thread.quitSafely() }
        }
        return context!!.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(thread.looper)
        )
    }

    /** Dipakai ContentResolver.loadThumbnail. */
    override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor? {
        @Suppress("DEPRECATION")
        val want = opts?.getParcelable<Point>(android.content.ContentResolver.EXTRA_SIZE)
            ?: return super.openTypedAssetFile(uri, mimeTypeFilter, opts)
        val m = media(uri)
        val id = uri.lastPathSegment!!.toLong()
        val px = maxOf(want.x, want.y)
        val size = if (px <= 160) 160 else if (px <= 384) 384 else 768
        val dir = File(context!!.cacheDir, "remote_thumbs").apply { mkdirs() }
        val file = File(dir, "${id}_${m.size}_${m.date}_$size.jpg")
        if (!file.exists()) {
            val bytes = try { Remote.thumb(id, size) } catch (e: Exception) { throw FileNotFoundException(e.message) }
            val tmp = File.createTempFile("thumb", null, dir)
            tmp.writeBytes(bytes)
            tmp.renameTo(file)
        }
        return AssetFileDescriptor(
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, file.length()
        )
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor {
        val m = media(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            addRow(cols.map { when (it) { OpenableColumns.DISPLAY_NAME -> m.name; OpenableColumns.SIZE -> m.size; else -> null } })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    private companion object { const val CHUNK = 512 * 1024 }
}
