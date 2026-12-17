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

    /** Memory-cache key includes the decode-size bucket so a grid-sized
     *  bitmap is never reused for a full-width row (or vice versa). */
    private fun cacheKey(url: String, maxDimension: Int): String = "$url@$maxDimension"

    /** Views waiting on an in-flight load, per cache key (coalescing:
     *  N rows showing the same URL share one download+decode). */
    private val inFlight = mutableMapOf<String, MutableList<ImageView>>()

    fun load(context: Context, url: String, view: ImageView, maxDimension: Int = 2048) {
        if (url.isEmpty()) {
            view.setImageBitmap(null)
            return
        }
        view.tag = url
        val key = cacheKey(url, maxDimension.coerceAtLeast(1))
        memoryCache.get(key)?.let {
            view.setImageBitmap(it)
            return
        }
        synchronized(inFlight) {
            inFlight[key]?.let { waiters ->
                waiters.add(view)
                return
            }
            inFlight[key] = mutableListOf(view)
        }
        executor.execute {
            // Decode near the displayed size: full-width rows pass their
            // pixel width, grid columns stay cheap (less churn/pressure).
            val bitmap = loadBitmap(context, url, maxDimension.coerceAtLeast(1))
            val waiters = synchronized(inFlight) { inFlight.remove(key) }.orEmpty()
            if (bitmap != null) {
                for (waiting in waiters) {
                    mainHandler.post {
                        if (waiting.tag == url) waiting.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }

    /** Warm the disk cache for [url] without decoding (precache). */
    fun preload(context: Context, url: String) {
        if (url.isEmpty()) return
        executor.execute { downloadBytes(context, url) }
    }

    /** Blocking download+decode (call from a background thread). Streams
     *  the download straight to the cache file and decodes from disk —
     *  the whole compressed byte array is never held in memory. */
    fun loadBitmap(context: Context, url: String, maxDimension: Int = 2048): Bitmap? {
        val key = cacheKey(url, maxDimension.coerceAtLeast(1))
        memoryCache.get(key)?.let { return it }
        val file = diskFile(context, url)
        if (!file.exists() || file.length() == 0L) {
            if (!downloadToFile(url, file)) return null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val options = BitmapFactory.Options().apply {
            inSampleSize = calculateSampleSize(bounds, maxDimension)
        }
        val bitmap = BitmapFactory.decodeFile(file.path, options)
        if (bitmap != null) {
            memoryCache.put(key, bitmap)
        }
        return bitmap
    }

    /** Raw bytes for an image URL (used by share / Imgur upload). */
    fun downloadBytes(context: Context, url: String): ByteArray? {
        val file = diskFile(context, url)
        if (!file.exists() || file.length() == 0L) {
            if (!downloadToFile(url, file)) return null
        }
        return runCatching { file.readBytes() }.getOrNull()
    }

    /** Drop memory+disk entries (e.g. after a decode failure on poisoned bytes). */
    fun evict(context: Context, url: String) {
        memoryCache.snapshot().keys
            .filter { it.startsWith("$url@") }
            .forEach { memoryCache.remove(it) }
        runCatching { diskFile(context, url).delete() }
    }

    fun pruneOld(context: Context, maxAgeMs: Long) {
        val dir = File(context.cacheDir, "images")
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { file ->
            if (now - file.lastModified() > maxAgeMs) runCatching { file.delete() }
        }
    }

    /** Stream [url] into [dest] (atomic-ish: writes a temp sibling then
     *  renames, so a killed download never leaves a truncated cache file). */
    private fun downloadToFile(url: String, dest: File): Boolean {
        val tmp = File(dest.parentFile, dest.name + "." + Thread.currentThread().id + ".part")
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 30000
            conn.readTimeout = 60000
            conn.setRequestProperty("User-Agent", AccountManager.userAgent)
            // GIFs must come back as GIF bytes: preferring webp/avif here
            // makes CDNs transcode them into animated WebP, which older
            // ImageDecoder versions cannot decode inline. Strict
            // image/gif only — the image/* fallback let CDNs answer
            // AVIF/WebP for .gif URLs (external-preview included).
            val accept = if (UiHelpers.isGifUrl(url)) {
                "image/gif"
            } else {
                "image/webp,image/avif,image/*;q=0.8"
            }
            conn.setRequestProperty("Accept", accept)
            val code = conn.responseCode
            if (code !in 200..299) {
                CrashLog.log(
                    "ImageLoader",
                    "download HTTP $code contentType=${conn.contentType} url=$url"
                )
                return false
            }
            conn.inputStream.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
            }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            CrashLog.log("ImageLoader", "download failed url=$url", e)
            runCatching { tmp.delete() }
            false
        }
    }

    private fun calculateSampleSize(bounds: BitmapFactory.Options, maxDimension: Int): Int =
        RustCore.sampleSize(bounds.outWidth, bounds.outHeight, maxDimension)

    private fun diskFile(context: Context, url: String): File {
        val dir = File(context.cacheDir, "images").apply { mkdirs() }
        // Single typed JNI call (was two JSON round-trips per lookup).
        return File(dir, RustCore.cacheFileName(url))
    }
}
