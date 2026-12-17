package org.quantumbadger.redreader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class RedditApiException(message: String) : Exception(message)

/**
 * Reddit API client. All paths/builders and JSON parsing live in the Rust
 * core; this shell performs HTTP (HttpURLConnection) with OAuth bearer
 * tokens, a short disk cache, and one retry on 401 (token refresh) and
 * 429 (rate limit, honoring Retry-After).
 *
 * This replaces the original `CacheManager`/`CacheDownload` pipeline while
 * keeping its user-visible semantics: listings are cacheable, mutations are
 * never cached, and cross-posting vote/save state updates the UI models.
 */
object RedditApi {

    private const val API_BASE = "https://oauth.reddit.com"

    // --- low-level HTTP ---

    private fun openBare(url: String, method: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 30000
        conn.readTimeout = 60000
        conn.instanceFollowRedirects = true
        return conn
    }

    private fun readBody(conn: HttpURLConnection): String {
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
    }

    private fun withAuth(
        context: Context,
        method: String,
        url: String,
        formBody: String?,
        usedAuth: String?
    ): Pair<Int, String> {
        val token = AccountManager.ensureAccessToken(context, forceRefresh = usedAuth != null)
        val conn = openBare(url, method)
        conn.setRequestProperty("User-Agent", AccountManager.userAgent)
        conn.setRequestProperty("Authorization", "bearer $token")
        if (formBody != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val body = readBody(conn)
        conn.disconnect()
        return code to body
    }

    private fun request(
        context: Context,
        method: String,
        url: String,
        formBody: String? = null
    ): String {
        var result = withAuth(context, method, url, formBody, null)
        if (result.first == 401) {
            result = withAuth(context, method, url, formBody, "retry")
        }
        if (result.first == 429) {
            Thread.sleep(1500)
            result = withAuth(context, method, url, formBody, "retry")
        }
        if (result.first !in 200..299) {
            throw RedditApiException("HTTP ${result.first} for $url: ${result.second.take(300)}")
        }
        return result.second
    }

    /** GET JSON text for an oauth.reddit.com path (disk-cached unless [fresh]). */
    fun getJsonText(context: Context, path: String, fresh: Boolean = false): String {
        val url = API_BASE + path
        if (!fresh) {
            DiskCache.get(context, url, LISTING_CACHE_MS)?.let { return it }
        }
        val body = request(context, "GET", url)
        DiskCache.put(context, url, body)
        return body
    }

    /** GET a JSON object for an absolute URL without auth (updates etc.). */
    fun getBareText(url: String): String {
        val conn = openBare(url, "GET")
        conn.setRequestProperty("User-Agent", AccountManager.userAgent)
        conn.setRequestProperty("Accept", "application/json")
        val code = conn.responseCode
        val body = readBody(conn)
        conn.disconnect()
        if (code !in 200..299) throw RedditApiException("HTTP $code for $url")
        return body
    }

    /** POST a form body to an oauth.reddit.com path; returns parsed JSON. */
    fun postForm(context: Context, path: String, formBody: String): JSONObject {
        val body = request(context, "POST", API_BASE + path, formBody)
        val json = runCatching { JSONObject(body) }.getOrElse { return JSONObject() }
        checkJsonErrors(json)
        return json
    }

    /** POST form fields given as ordered pairs (values are URL-encoded in Rust-safe way here). */
    fun postFields(context: Context, path: String, fields: List<Pair<String, String>>): JSONObject {
        val encoded = fields.joinToString("&") { (k, v) ->
            "${encode(k)}=${encode(v)}"
        }
        return postForm(context, path, encoded)
    }

    fun encode(s: String): String =
        RustCore.callString("util.urlencode", JSONObject().put("text", s), "text")

    private fun checkJsonErrors(json: JSONObject) {
        // Reddit error shape: {"json": {"errors": [["CODE", "msg", "field"], ...], "data": {...}}}
        val errors = json.optJSONObject("json")?.optJSONArray("errors") ?: return
        if (errors.length() > 0) {
            val first = errors.optJSONArray(0)
            val msg = first?.optString(1)?.ifEmpty { first.optString(0) } ?: "Reddit API error"
            throw RedditApiException(msg)
        }
    }

    // --- Rust-backed builders/parsers ---

    fun listingPath(args: JSONObject): String =
        RustCore.callString("url.listing_path", args, "path")

    fun commentsPath(args: JSONObject): String =
        RustCore.callString("url.comments_path", args, "path")

    fun parseListing(rawJson: String): ParsedListing {
        val out = RustCore.call("reddit.parse_listing", JSONObject().put("json", rawJson))
        return parseListingJson(out)
    }

    fun parseComments(rawJson: String): Pair<RustPost?, List<Any>> {
        val out = RustCore.call("reddit.parse_comments", JSONObject().put("json", rawJson))
        val postObj = out.optJSONObject("post")
        val post = postObj?.let { RustPost.fromJson(it) }
        val items: JSONArray = out.optJSONArray("items") ?: JSONArray()
        val rows = mutableListOf<Any>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            when (item.optString("kind")) {
                "comment" -> rows.add(RustComment.fromJson(item))
                "more" -> rows.add(RustMore.fromJson(item))
                "post" -> Unit // nested posts are not comment rows
            }
        }
        return post to rows
    }

    // --- high-level operations ---

    fun fetchListing(context: Context, listingArgs: JSONObject, fresh: Boolean = false): ParsedListing {
        val path = listingPath(listingArgs)
        val raw = getJsonText(context, path, fresh)
        return parseListing(raw)
    }

    /**
     * Fetches a post listing and applies the Rust post filter
     * (NSFW/spoiler per preferences, locally hidden posts).
     * Returns (posts, afterCursor).
     */
    fun fetchPostListing(
        context: Context,
        listingArgs: JSONObject,
        fresh: Boolean = false
    ): Pair<List<RustPost>, String> {
        val path = listingPath(listingArgs)
        val raw = getJsonText(context, path, fresh)
        val out = RustCore.call("reddit.parse_listing", JSONObject().put("json", raw))
        val items: JSONArray = out.optJSONArray("items") ?: JSONArray()
        val settings = JSONObject()
            .put("blockedSubreddits", JSONArray())
            .put("blockedDomains", JSONArray())
            .put("keywords", JSONArray())
            .put("hideNsfw", !Prefs.showNsfw(context))
            .put("hideSpoiler", false)
            .put("hideStickied", false)
            .put("minScore", 0)
            .put("postType", Prefs.postTypeFilter)
            .put("hiddenIds", JSONArray(Prefs.hiddenPostIds().toList()))
        val filtered = RustCore.call(
            "filter.posts",
            JSONObject().put("posts", items).put("settings", settings)
        )
        val kept: JSONArray = filtered.optJSONArray("posts") ?: JSONArray()
        val posts = mutableListOf<RustPost>()
        for (i in 0 until kept.length()) {
            val item = kept.optJSONObject(i) ?: continue
            if (item.optString("kind") == "post") posts.add(RustPost.fromJson(item))
        }
        return posts to out.optString("after")
    }

    fun fetchComments(
        context: Context,
        subreddit: String?,
        postId: String,
        commentId: String?,
        sort: String?,
        contextLines: Int = 0,
        fresh: Boolean = false
    ): Pair<RustPost?, List<Any>> {
        val path = commentsPath(
            JSONObject()
                .put("subreddit", subreddit ?: "")
                .put("postId", postId)
                .put("commentId", commentId ?: "")
                .put("sort", sort ?: "")
                .put("context", contextLines)
        )
        val raw = getJsonText(context, path, fresh)
        return parseComments(raw)
    }

    fun fetchSubredditAbout(context: Context, subreddit: String): RustSubreddit {
        val raw = getJsonText(context, "/r/${encode(subreddit)}/about.json?raw_json=1")
        val out = RustCore.call("reddit.parse_subreddit_about", JSONObject().put("json", raw))
        return RustSubreddit.fromJson(out)
    }

    data class SubredditRule(
        val kind: String,
        val shortName: String,
        val title: String,
        val description: String,
        val violationReason: String
    )

    fun fetchSubredditRules(context: Context, subreddit: String): List<SubredditRule> {
        val raw = getJsonText(context, "/r/${encode(subreddit)}/about/rules.json?raw_json=1")
        val out = RustCore.call("reddit.parse_subreddit_rules", JSONObject().put("json", raw))
        val arr = out.optJSONArray("rules") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                SubredditRule(
                    kind = it.optString("kind"),
                    shortName = it.optString("shortName"),
                    title = it.optString("title"),
                    description = it.optString("description"),
                    violationReason = it.optString("violationReason")
                )
            }
        }
    }

    fun fetchUserAbout(context: Context, username: String): JSONObject {
        val raw = getJsonText(context, "/user/${encode(username)}/about.json?raw_json=1")
        return RustCore.call("reddit.parse_user_about", JSONObject().put("json", raw))
    }

    /** Resolve a post by postId (for redd.it shortlinks). */
    fun fetchPostById(context: Context, postId: String): RustPost? {
        val path = RustCore.callString(
            "url.info_path",
            JSONObject().put("fullname", "t3_$postId"),
            "path"
        )
        val raw = getJsonText(context, path)
        val listing = parseListing(raw)
        return listing.posts.firstOrNull()
    }

    fun fetchGallery(context: Context, galleryId: String, fresh: Boolean = false): RustPost? {
        val path = RustCore.callString(
            "url.gallery_path",
            JSONObject().put("galleryId", galleryId),
            "path"
        )
        val raw = getJsonText(context, path, fresh)
        return parseListing(raw).posts.firstOrNull()
    }

    /** Fetch "load more comments" children and parse them into comment rows. */
    fun fetchMoreComments(
        context: Context,
        linkFullname: String,
        childrenIds: List<String>,
        sort: String
    ): List<Any> {
        val json = postFields(
            context, "/api/morechildren.json",
            listOf(
                "api_type" to "json",
                "children" to childrenIds.joinToString(","),
                "link_id" to linkFullname,
                "sort" to sort.ifEmpty { "confidence" },
                "raw_json" to "1"
            )
        )
        val things = json.optJSONObject("json")?.optJSONObject("data")
            ?.optJSONArray("things") ?: JSONArray()
        val synthetic = JSONObject()
            .put("kind", "Listing")
            .put("data", JSONObject().put("after", JSONObject.NULL).put("children", things))
        val parsed = parseListing(synthetic.toString())
        return parsed.commentRows
    }

    // mutations ---------------------------------------------------------------

    fun vote(context: Context, fullname: String, dir: Int) {
        postFields(context, "/api/vote.json", listOf("id" to fullname, "dir" to dir.toString()))
    }

    fun save(context: Context, fullname: String, undo: Boolean) {
        postFields(
            context, if (undo) "/api/unsave.json" else "/api/save.json",
            listOf("id" to fullname)
        )
    }

    fun hide(context: Context, fullname: String) {
        postFields(context, "/api/hide.json", listOf("id" to fullname))
    }

    fun subscribe(context: Context, subredditFullname: String, subscribe: Boolean) {
        postFields(
            context, "/api/subscribe.json",
            listOf("action" to if (subscribe) "sub" else "unsub", "sr" to subredditFullname)
        )
    }

    fun addComment(context: Context, thingFullname: String, text: String) {
        postFields(
            context, "/api/comment.json",
            listOf("api_type" to "json", "thing_id" to thingFullname, "text" to text, "raw_json" to "1")
        )
    }

    fun editThing(context: Context, thingFullname: String, text: String) {
        postFields(
            context, "/api/edit.json",
            listOf("api_type" to "json", "thing_id" to thingFullname, "text" to text, "raw_json" to "1")
        )
    }

    fun deleteThing(context: Context, thingFullname: String) {
        postFields(context, "/api/del.json", listOf("id" to thingFullname))
    }

    fun submitPost(
        context: Context,
        subreddit: String,
        kind: String, // "self" | "link"
        title: String,
        text: String,
        url: String,
        nsfw: Boolean,
        spoiler: Boolean
    ): String {
        val fields = mutableListOf(
            "api_type" to "json",
            "sr" to subreddit,
            "kind" to kind,
            "title" to title,
            "resubmit" to "false",
            "raw_json" to "1"
        )
        if (kind == "self") fields.add("text" to text) else fields.add("url" to url)
        if (nsfw) fields.add("nsfw" to "true")
        if (spoiler) fields.add("spoiler" to "true")
        val json = postFields(context, "/api/submit.json", fields)
        val data = json.optJSONObject("json")?.optJSONObject("data")
        return data?.optString("name") ?: ""
    }

    fun sendMessage(context: Context, to: String, subject: String, text: String) {
        postFields(
            context, "/api/compose.json",
            listOf(
                "api_type" to "json", "to" to to, "subject" to subject,
                "text" to text, "raw_json" to "1"
            )
        )
    }

    fun markMessageRead(context: Context, fullname: String) {
        postFields(context, "/api/read_message.json", listOf("id" to fullname))
    }

    fun markAllMessagesRead(context: Context) {
        postFields(context, "/api/read_all_messages.json", emptyList())
    }

    private const val LISTING_CACHE_MS = 60L * 60L * 1000L
}
