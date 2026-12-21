package org.quantumbadger.redreader

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Saves remote media (image/GIF/video) into the public gallery
 * (`Pictures/RedReader` or `Movies/RedReader`) via MediaStore.
 * Call the `save*` functions from a background thread; they stream
 * instead of holding the whole payload in memory.
 */
object MediaSaver {

    private const val PICTURES_REL = "Pictures/RedReader"
    private const val MOVIES_REL = "Movies/RedReader"

    /** Downloads [url] and saves it to the gallery in one streaming pass. */
    fun saveFromUrl(context: Context, url: String): Boolean {
        if (url.isEmpty()) return false
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 30000
        conn.readTimeout = 120000
        conn.setRequestProperty("User-Agent", AccountManager.userAgent)
        if (isRedditMediaHost(url)) {
            Prefs.accessToken?.takeIf { it.isNotEmpty() }?.let { token ->
                conn.setRequestProperty("Authorization", "Bearer $token")
            }
        }
        return try {
            if (conn.responseCode !in 200..299) {
                CrashLog.log("MediaSaver", "download HTTP ${conn.responseCode} url=$url")
                return false
            }
            val (name, mime) = fileNameAndMime(url, conn.contentType)
            val input = conn.inputStream
            saveStream(context, name, mime, input)
        } catch (e: Exception) {
            CrashLog.log("MediaSaver", "save failed url=$url", e)
            false
        } finally {
            conn.disconnect()
        }
    }

    /** Saves already-downloaded [bytes] (share/Imgur-style callers). */
    fun saveBytes(context: Context, bytes: ByteArray, displayName: String, mime: String): Boolean {
        return try {
            saveStream(context, displayName, mime, bytes.inputStream())
        } catch (e: Exception) {
            CrashLog.log("MediaSaver", "saveBytes failed name=$displayName", e)
            false
        }
    }

    private fun saveStream(context: Context, displayName: String, mime: String, input: java.io.InputStream): Boolean {
        val isVideo = mime.startsWith("video/")
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(context, displayName, mime, isVideo, input)
        } else {
            // Pre-Q: write into the public Pictures/Movies tree (located via
            // the app-specific external dir's ancestors — the classic
            // getExternalPublicDirectory is gone from newer SDK stubs),
            // register with MediaStore, and scan so the gallery sees it.
            val extFiles = context.getExternalFilesDir(null)
            val storageRoot = extFiles?.parentFile?.parentFile?.parentFile
                ?: return false
            val dir = File(storageRoot, if (isVideo) "Movies/RedReader" else "Pictures/RedReader")
                .apply { mkdirs() }
            val dest = File(dir, displayName)
            FileOutputStream(dest).use { out -> input.copyTo(out, 64 * 1024) }
            val resolver = context.contentResolver
            val uri = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            @Suppress("DEPRECATION")
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DATA, dest.path)
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
            }
            runCatching { resolver.insert(uri, values) }
            MediaScannerConnection.scanFile(context, arrayOf(dest.path), arrayOf(mime), null)
            true
        }
    }

    private fun saveViaMediaStore(
        context: Context,
        displayName: String,
        mime: String,
        isVideo: Boolean,
        input: java.io.InputStream
    ): Boolean {
        val resolver = context.contentResolver
        val uri: Uri = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (isVideo) MOVIES_REL else PICTURES_REL)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val inserted = resolver.insert(uri, values) ?: return false
        return try {
            resolver.openOutputStream(inserted)?.use { out: OutputStream ->
                input.copyTo(out, 64 * 1024)
            } ?: return false
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(inserted, values, null, null)
            true
        } catch (e: Exception) {
            runCatching { resolver.delete(inserted, null, null) }
            CrashLog.log("MediaSaver", "mediastore write failed name=$displayName", e)
            false
        }
    }

    /** (fileName, mime) for a media URL: URL basename when usable, else a
     *  timestamped fallback; extension/mime from the URL path, with the
     *  HTTP content-type as tie-breaker for extensionless CDN URLs. */
    fun fileNameAndMime(url: String, contentType: String?): Pair<String, String> {
        val clean = url.substringBefore('?').substringBefore('#')
        // preview.redd.it/*.gif?format=mp4 serves MP4 bytes behind a .gif
        // name: save it as the video it is, not as a mislabeled GIF.
        val query = url.substringAfter('?', "").substringBefore('#')
        val formatMp4 = query.split('&').any { pair ->
            val parts = pair.split('=', limit = 2)
            parts.size == 2 && parts[0].equals("format", ignoreCase = true) &&
                parts[1].equals("mp4", ignoreCase = true)
        }
        val ext = if (formatMp4) {
            "mp4"
        } else {
            clean.substringAfterLast('.', "").lowercase()
                .takeIf { it.length in 2..5 && it.all { c -> c.isLetterOrDigit() } }
        }
        val mimeFromExt = when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "avif" -> "image/avif"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            else -> null
        }
        val mime = mimeFromExt ?: contentType?.substringBefore(';')?.trim()?.lowercase()
            ?.takeIf { it.startsWith("image/") || it.startsWith("video/") }
            ?: "image/jpeg"
        val finalExt = ext ?: mime.substringAfterLast('/').substringBefore("jpeg").let {
            if (mime == "image/jpeg") "jpg" else it.substringBefore(';')
        }
        val base = clean.substringAfterLast('/', "")
            .substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .takeIf { it.isNotBlank() }
            ?: "redreader-${System.currentTimeMillis()}"
        return "$base.$finalExt" to mime
    }
}
