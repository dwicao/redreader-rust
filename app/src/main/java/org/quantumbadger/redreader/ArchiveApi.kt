package org.quantumbadger.redreader

import androidx.appcompat.app.AlertDialog
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Recovery of removed/deleted Reddit comments from public archives.
 *
 * Once Reddit (or a moderator) replaces a comment body with
 * "[removed]"/"[deleted]", the live API never serves the original
 * again. The copies that survive live in archives that captured the
 * comment while it was visible:
 *  - Arctic Shift (arctic-shift.photon-reddit.com): the maintained
 *    Pushshift successor; free JSON API, no key. `/api/comments/ids`.
 *  - PullPush (api.pullpush.io): Pushshift-style archive, same
 *    response shape; useful fallback when Arctic Shift has no copy.
 *  - Wayback Machine: thread-page snapshots as a last resort (link
 *    only; the snapshot covers the whole thread, not just this
 *    comment).
 *
 * Pushshift's public API, Unddit, Removeddit and Ceddit are dead and
 * deliberately not used. A comment only recovers if an archive
 * captured it before removal, so "not found" is a normal outcome.
 */
object ArchiveApi {

    /** One archived comment body plus where it came from. */
    data class RecoveredComment(
        val body: String,
        val author: String,
        val createdUtc: Double,
        val source: String
    )

    private const val ARCTIC_SHIFT = "https://arctic-shift.photon-reddit.com/api/comments/ids?ids="
    private const val PULLPUSH = "https://api.pullpush.io/reddit/search/comment/?ids="
    private const val WAYBACK_AVAILABLE = "https://archive.org/wayback/available?url="

    /** True when [body] is Reddit's placeholder for a comment that is
     *  gone (moderator/server removal, author deletion, or the empty
     *  body of a collapsed-away comment). */
    fun isRemovedBody(body: String): Boolean =
        body.isEmpty() || body == "[removed]" || body == "[deleted]"

    /**
     * Parse one archive response (`{"data":[{...}, ...]}`; identical
     * shape on Arctic Shift and PullPush). Picks the entry whose id
     * matches [expectedId] (bare base36, no `t1_` prefix), else the
     * first usable one. Returns null when nothing usable is present:
     * no entries, or every entry's body is blank/still a placeholder
     * (the archive captured the comment only after removal).
     */
    fun parseArchiveJson(json: String, expectedId: String, source: String): RecoveredComment? {
        val data = runCatching { JSONObject(json).optJSONArray("data") }.getOrNull() ?: return null
        var fallback: RecoveredComment? = null
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val body = item.optString("body")
            if (body.isBlank() || isRemovedBody(body)) continue
            val recovered = RecoveredComment(
                body = body,
                author = item.optString("author"),
                createdUtc = item.optDouble("created_utc", 0.0),
                source = source
            )
            if (expectedId.isNotEmpty() && item.optString("id") == expectedId) return recovered
            if (fallback == null) fallback = recovered
        }
        return fallback
    }

    /** Closest Wayback snapshot URL from an availability response, or null. */
    fun parseWaybackJson(json: String): String? {
        val closest = runCatching {
            JSONObject(json).optJSONObject("archived_snapshots")?.optJSONObject("closest")
        }.getOrNull() ?: return null
        return closest.optString("url").takeIf { it.isNotEmpty() }
    }

    /** Look [bareId] up in Arctic Shift, then PullPush. Null = no copy. */
    fun lookupCommentById(bareId: String): RecoveredComment? {
        if (bareId.isEmpty()) return null
        val encId = URLEncoder.encode(bareId, "UTF-8")
        getText(ARCTIC_SHIFT + encId)?.let { json ->
            parseArchiveJson(json, bareId, "Arctic Shift")?.let { return it }
        }
        getText(PULLPUSH + encId)?.let { json ->
            parseArchiveJson(json, bareId, "PullPush")?.let { return it }
        }
        return null
    }

    /** Wayback snapshot URL for a comment permalink path, or null. */
    fun waybackSnapshotUrl(permalinkPath: String): String? {
        var path = permalinkPath
        for (prefix in listOf("https://www.reddit.com", "http://www.reddit.com",
            "https://reddit.com", "http://reddit.com")) {
            if (path.startsWith(prefix)) {
                path = path.removePrefix(prefix)
                break
            }
        }
        if (!path.startsWith("/")) return null
        val json = getText(WAYBACK_AVAILABLE + URLEncoder.encode("reddit.com$path", "UTF-8"))
            ?: return null
        return parseWaybackJson(json)
    }

    private fun getText(url: String): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", AccountManager.userAgent)
        return try {
            if (conn.responseCode !in 200..299) {
                CrashLog.log("ArchiveApi", "HTTP ${conn.responseCode} url=$url")
                return null
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            CrashLog.log("ArchiveApi", "lookup failed url=$url", e)
            null
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Search the public archives for [comment]'s original body (offered
 * from the comment menu when Reddit shows "[removed]"/"[deleted]").
 * On success [onRecovered] runs on the main thread with the archived
 * copy; on failure a dialog explains the miss and, when a Wayback
 * snapshot of the thread exists, offers to open it.
 */
fun BaseActivity.recoverRemovedComment(
    comment: RustComment,
    onRecovered: (ArchiveApi.RecoveredComment) -> Unit
) {
    UiHelpers.toast(this, "Searching public archives...")
    apiCall(
        block = {
            val bareId = comment.id.ifEmpty { comment.name.removePrefix("t1_") }
            val recovered = ArchiveApi.lookupCommentById(bareId)
            val wayback = if (recovered == null && comment.context.isNotEmpty()) {
                ArchiveApi.waybackSnapshotUrl(comment.context)
            } else {
                null
            }
            recovered to wayback
        },
        ui = { (recovered, wayback) ->
            if (recovered != null) {
                onRecovered(recovered)
            } else if (!isFinishing && !isDestroyed) {
                var message = "No archived copy of this comment was found in " +
                    "Arctic Shift or PullPush. It may have been removed " +
                    "before any archive captured it."
                if (wayback != null) {
                    message += "\n\nA Wayback Machine snapshot of this thread exists."
                }
                val builder = AlertDialog.Builder(this)
                    .setTitle("Archive lookup")
                    .setMessage(message)
                if (wayback != null) {
                    builder.setPositiveButton("Open Wayback snapshot") { _, _ ->
                        LinkHandler.open(this, wayback)
                    }
                    builder.setNegativeButton("Close") { _, _ -> }
                } else {
                    builder.setPositiveButton("OK") { _, _ -> }
                }
                builder.show()
            }
        },
        onError = { e ->
            UiHelpers.toast(this, "Archive lookup failed: ${e.message}")
        }
    )
}
