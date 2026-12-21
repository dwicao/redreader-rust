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
 * cache key (`url@maxDimension`) they are waiting for so recycled rows
 * never show stale bitmaps: on a cache miss the previous bitmap is cleared
 * immediately (a recycled row must never keep showing the previous post's
 * image while the new one loads), and a failed download leaves the view
 * cleared instead of showing whatever the holder had before.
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
     *  N rows showing the same URL share one download+decode). Each waiter
     *  carries its own optional state listener. */
    private val inFlight = mutableMapOf<
        String, MutableList<Pair<ImageView, ((String, Boolean, Boolean) -> Unit)?>>
        >()

    /**
     * Load [url] into [view] (called on the main thread).
     *
     * [onState] receives `(key, loading, success)`:
     * - cache hit: once with `loading=false, success=true` (synchronous);
     * - cache miss: `loading=true` immediately (at which point the view's
     *   previous bitmap has already been cleared), then `loading=false`
     *   with `success` reporting whether a bitmap was delivered. Failed
     *   loads leave the view cleared, never showing a stale image.
     * Notifications are only delivered while the view's tag still equals
     * [key] (i.e. the view has not been recycled to another row).
     */
    fun load(
        context: Context,
        url: String,
        view: ImageView,
        maxDimension: Int = 2048,
        onState: ((key: String, loading: Boolean, success: Boolean) -> Unit)? = null
    ) {
        if (url.isEmpty()) {
            view.tag = null
            view.setImageBitmap(null)
            return
        }
        val key = cacheKey(url, maxDimension.coerceAtLeast(1))
        view.tag = key
        memoryCache.get(key)?.let {
            view.setImageBitmap(it)
            onState?.invoke(key, false, true)
            return
        }
        // Cache miss: clear whatever a recycled holder was showing and
        // report loading right away, before the async download starts.
        view.setImageBitmap(null)
        onState?.invoke(key, true, false)
        var launch = false
        synchronized(inFlight) {
            val waiters = inFlight[key]
            if (waiters != null) {
                waiters.add(view to onState)
            } else {
                inFlight[key] = mutableListOf(view to onState)
                launch = true
            }
        }
        if (!launch) return
        executor.execute {
            // Decode near the displayed size: full-width rows pass their
            // pixel width, grid columns stay cheap (less churn/pressure).
            val bitmap = runCatching {
                loadBitmap(context, url, maxDimension.coerceAtLeast(1))
            }.getOrNull()
            val waiters = synchronized(inFlight) { inFlight.remove(key) }.orEmpty()
            mainHandler.post {
                for ((waiting, listener) in waiters) {
                    if (waiting.tag != key) continue
                    if (bitmap != null) waiting.setImageBitmap(bitmap)
                    // On failure the view stays cleared (done above on
                    // the miss path) — no stale bitmap survives.
                    listener?.invoke(key, false, bitmap != null)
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
        val files = dir.listFiles()?.toList().orEmpty()
        if (files.isEmpty()) return
        // Batched Rust prune decision (same age rule as before).
        val entries = org.json.JSONArray()
        files.forEach { file ->
            entries.put(
                org.json.JSONObject()
                    .put("name", file.name)
                    .put("modified", file.lastModified())
            )
        }
        val delete = runCatching {
            RustCore.call(
                "cache.prune_plan",
                org.json.JSONObject()
                    .put("entries", entries)
                    .put("nowMs", System.currentTimeMillis())
                    .put("maxAgeMs", maxAgeMs)
            ).optJSONArray("delete")
        }.getOrNull() ?: return
        val names = mutableSetOf<String>()
        for (i in 0 until delete.length()) names.add(delete.optString(i))
        files.forEach { file ->
            if (file.name in names) runCatching { file.delete() }
        }
    }

    /** Stream [url] into [dest] (atomic-ish: writes a temp sibling then
     *  renames, so a killed download never leaves a truncated cache file).
     *  A signed preview/external-preview URL can be rejected (403) when
     *  it was minted for a user session; the unsigned i.redd.it original
     *  of the same file is the reliable fallback. */
    private fun downloadToFile(url: String, dest: File): Boolean {
        if (downloadToFileOnce(url, dest)) return true
        val fallback = reddItOriginalUrl(url) ?: return false
        CrashLog.log("ImageLoader", "retry via i.redd.it original $fallback (from $url)")
        return downloadToFileOnce(fallback, dest)
    }

    private fun downloadToFileOnce(url: String, dest: File): Boolean {
        val tmp = File(dest.parentFile, dest.name + "." + Thread.currentThread().id + ".part")
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 30000
            conn.readTimeout = 60000
            conn.setRequestProperty("User-Agent", AccountManager.userAgent)
            // Reddit's media CDNs increasingly expect the session token
            // (signed preview URLs minted for a logged-in user are
            // rejected without it; public-signed URLs tolerate it).
            if (isRedditMediaHost(url)) {
                Prefs.accessToken?.takeIf { it.isNotEmpty() }?.let { token ->
                    conn.setRequestProperty("Authorization", "Bearer $token")
                }
            }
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

/** True for Reddit media CDN hosts whose signed URLs may require the
 *  session Authorization header (preview/external-preview/i/v.redd.it,
 *  redditmedia thumbnail hosts). */
fun isRedditMediaHost(url: String): Boolean {
    val host = runCatching { URL(url).host }.getOrNull().orEmpty()
    return host == "redd.it" || host.endsWith(".redd.it") ||
        host == "redditmedia.com" || host.endsWith(".redditmedia.com")
}

/** Unsigned `i.redd.it` original for a signed preview/external-preview
 *  URL: same file name, with any `-v0-` slug segment dropped (preview
 *  names look like `<slug>-v0-<id>.<ext>`; plain names pass through).
 *  Null when [url] is not a preview-host URL or has no file name. */
fun reddItOriginalUrl(url: String): String? {
    val parsed = runCatching { URL(url) }.getOrNull() ?: return null
    if (parsed.host != "preview.redd.it" && parsed.host != "external-preview.redd.it") {
        return null
    }
    val base = parsed.path.substringAfterLast('/')
    if (base.isEmpty()) return null
    val file = base.substringAfterLast("-v0-")
    if (file.isEmpty()) return null
    return "https://i.redd.it/$file"
}
