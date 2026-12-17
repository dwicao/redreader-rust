package org.quantumbadger.redreader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Minimal image loader (memory + disk cache, HttpURLConnection, downsampled
 * decode) replacing Picasso in the original app. Views are tagged with the
 * URL they are waiting for so recycled rows never show stale bitmaps.
 */
object ImageLoader {

    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val memoryCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun load(context: Context, url: String, view: ImageView, maxDimension: Int = 2048) {
        if (url.isEmpty()) {
            view.setImageBitmap(null)
            return
        }
        view.tag = url
        memoryCache.get(url)?.let {
            view.setImageBitmap(it)
            return
        }
        executor.execute {
            // Decode near the displayed size: full-width rows pass their
            // pixel width, grid columns stay cheap (less churn/pressure).
            val bitmap = loadBitmap(context, url, maxDimension.coerceAtLeast(1)) ?: return@execute
            memoryCache.put(url, bitmap)
            mainHandler.post {
                if (view.tag == url) view.setImageBitmap(bitmap)
            }
        }
    }

    /** Blocking download+decode (call from a background thread). */
    fun loadBitmap(context: Context, url: String, maxDimension: Int = 2048): Bitmap? {
        memoryCache.get(url)?.let { return it }
        val file = diskFile(context, url)
        val bytes: ByteArray = if (file.exists() && file.length() > 0) {
            runCatching { file.readBytes() }.getOrNull() ?: return null
        } else {
            download(url) ?: return null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options = BitmapFactory.Options().apply {
            inSampleSize = calculateSampleSize(bounds, maxDimension)
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (bitmap != null) {
            runCatching { file.writeBytes(bytes) }
            memoryCache.put(url, bitmap)
        }
        return bitmap
    }

    /** Raw bytes for an image URL (used by share / Imgur upload). */
    fun downloadBytes(context: Context, url: String): ByteArray? {
        val file = diskFile(context, url)
        if (file.exists() && file.length() > 0) {
            runCatching { file.readBytes() }.getOrNull()?.let { return it }
        }
        val bytes = download(url) ?: return null
        runCatching { file.writeBytes(bytes) }
        return bytes
    }

    /** Drop memory+disk entries (e.g. after a decode failure on poisoned bytes). */
    fun evict(context: Context, url: String) {
        memoryCache.remove(url)
        runCatching { diskFile(context, url).delete() }
    }

    fun pruneOld(context: Context, maxAgeMs: Long) {
        val dir = File(context.cacheDir, "images")
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { file ->
            if (now - file.lastModified() > maxAgeMs) runCatching { file.delete() }
        }
    }

    private fun download(url: String): ByteArray? {
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 30000
            conn.readTimeout = 60000
            conn.setRequestProperty("User-Agent", AccountManager.userAgent)
            // GIFs must come back as GIF bytes: preferring webp/avif here
            // makes CDNs transcode them into animated WebP, which older
            // ImageDecoder versions cannot decode inline.
            val accept = if (UiHelpers.isGifUrl(url)) {
                "image/gif,image/*;q=0.8"
            } else {
                "image/webp,image/avif,image/*;q=0.8"
            }
            conn.setRequestProperty("Accept", accept)
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { it.readBytes() }
        } catch (e: Exception) {
            null
        }
    }

    private fun calculateSampleSize(bounds: BitmapFactory.Options, maxDimension: Int): Int {
        var sample = 1
        var width = bounds.outWidth
        var height = bounds.outHeight
        while (width / 2 >= maxDimension || height / 2 >= maxDimension) {
            width /= 2
            height /= 2
            sample *= 2
        }
        return sample
    }

    private fun diskFile(context: Context, url: String): File {
        val dir = File(context.cacheDir, "images").apply { mkdirs() }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val ext = url.substringBefore('?').substringAfterLast('.', "img")
            .takeIf { it.length in 2..5 } ?: "img"
        return File(dir, "$hash.$ext")
    }
}
