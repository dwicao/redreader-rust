package org.quantumbadger.redreader

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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

    /** Max subreddits fetched at once for a combined feed page. */
    private const val COMBINED_FETCH_PARALLELISM = 6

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
        // Retry policy (401 refresh / 429 back-off) is decided in Rust.
        var forceRefresh = false
        var attempt = 0
        while (true) {
            val (code, body) = withAuth(
                context, method, url, formBody,
                if (forceRefresh) "retry" else null
            )
            val action = RustCore.call(
                "api.retry_decision",
                JSONObject().put("code", code).put("attempt", attempt)
            ).optString("action")
            when (action) {
                "refresh" -> {
                    forceRefresh = true
                    attempt++
                }
                "sleep" -> {
                    Thread.sleep(1500)
                    attempt++
                }
                else -> {
                    if (code !in 200..299) {
                        throw RedditApiException("HTTP $code for $url: ${body.take(300)}")
                    }
                    return body
                }
            }
        }
    }

    /** GET JSON text for an oauth.reddit.com path (disk-cached unless [fresh]). */
    fun getJsonText(context: Context, path: String, fresh: Boolean = false): String {
        val url = API_BASE + path
        if (!fresh) {
            DiskCache.get(context, url, Prefs.cacheMaxAgeListingMs(context))?.let { return it }
        }
        val body = request(context, "GET", url)
        val trimmed = body.trimStart()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            DiskCache.put(context, url, body)
        }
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
        val body = postFormText(context, path, formBody)
        return runCatching { JSONObject(body) }.getOrElse { JSONObject() }
    }

    /** POST a form body and return the raw response text (errors checked). */
    private fun postFormText(context: Context, path: String, formBody: String): String {
        val body = request(context, "POST", API_BASE + path, formBody)
        runCatching { JSONObject(body) }.getOrNull()?.let { checkJsonErrors(it) }
        return body
    }

    /** POST form fields given as ordered pairs; encoding happens in Rust. */
    fun postFields(context: Context, path: String, fields: List<Pair<String, String>>): JSONObject {
        val arr = JSONArray()
        for ((k, v) in fields) arr.put(JSONArray().put(k).put(v))
        val encoded = RustCore.callString(
            "api.form_body", JSONObject().put("fields", arr), "body"
        )
        return postForm(context, path, encoded)
    }

    fun encode(s: String): String =
        RustCore.callString("util.urlencode", JSONObject().put("text", s), "text")

    private fun checkJsonErrors(json: JSONObject) {
        // Reddit error shape: {"json": {"errors": [["CODE", "msg", "field"], ...], "data": {...}}}
        val err = RustCore.call(
            "api.check_json_errors", JSONObject().put("json", json)
        ).optString("error")
        if (err.isNotEmpty()) throw RedditApiException(err)
    }

    /** Executes a Rust-built mutation request ({path, body}). */
    private fun postBuilt(context: Context, built: JSONObject): JSONObject =
        postForm(context, built.optString("path"), built.optString("body"))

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
        // Combined feeds fetch each subreddit separately and merge in
        // Rust: the single /r/a+b/…json endpoint answers HTML errors in
        // some environments, and one bogus subreddit must not sink the
        // whole feed.
        if (listingArgs.optString("kind") == "combination") {
            return fetchCombinedListing(context, listingArgs, fresh)
        }
        val path = listingPath(listingArgs)
        val raw = getJsonText(context, path, fresh)
        val out = parseListingOrLog(raw, path, context)
        val items: JSONArray = out.optJSONArray("items") ?: JSONArray()
        return applyPostFilter(context, items) to out.optString("after")
    }

    /** Parse a listing response; on failure log path + body head and
     *  evict the cached body so a poisoned entry cannot wedge a feed. */
    private fun parseListingOrLog(raw: String, path: String, context: Context): JSONObject {
        return try {
            RustCore.call("reddit.parse_listing", JSONObject().put("json", raw))
        } catch (e: Exception) {
            CrashLog.log(
                "RedditApi",
                "listing parse failed path=$path error=${e.message} " +
                    "bodyStart=${raw.take(200).replace("\n", " ")}"
            )
            DiskCache.delete(context, API_BASE + path)
            throw e
        }
    }

    private fun applyPostFilter(context: Context, items: JSONArray): List<RustPost> {
        val settings = RustCore.call(
            "api.filter_settings",
            JSONObject()
                .put("hideNsfw", !Prefs.showNsfw(context))
                .put("postType", Prefs.postTypeFilter)
                .put("hiddenIds", JSONArray(Prefs.hiddenPostIds().toList()))
        ).optJSONObject("settings") ?: JSONObject()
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
        // User keyword/domain filters + blocked subreddits (Settings).
        val keywords = Prefs.keywordFilterTerms(context)
        val domains = Prefs.domainFilterTerms(context)
        val blockedSubs = Prefs.blockedSubreddits()
        if (keywords.isEmpty() && domains.isEmpty() && blockedSubs.isEmpty()) return posts
        return posts.filter { post ->
            if (post.subreddit in blockedSubs) return@filter false
            if (domains.any { d -> post.domain.equals(d, ignoreCase = true) }) return@filter false
            if (keywords.isNotEmpty()) {
                val haystack = (post.title + "\n" + post.selftext).lowercase()
                if (keywords.any { it in haystack }) return@filter false
            }
            true
        }
    }

    /** Subreddits of a combined feed, in order, de-duplicated (a repeat
     *  would refetch the same page and race its own cache entry), capped
     *  at 10 so one page stays a bounded number of requests. */
    fun combinationSubs(combo: String): List<String> =
        combo.split('+').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(10)

    /** One subreddit's page inside a combined fetch (error captured, not
     *  thrown, so one failing subreddit never sinks the whole feed). */
    private data class CombinedSubResult(
        val items: JSONArray,
        val nextCursor: String,
        val error: Exception?
    )

    /** Fetch one subreddit's page for a combined feed (blocking IO). */
    private fun fetchCombinedSubPage(
        context: Context,
        sub: String,
        cursor: String,
        sort: String,
        timeFilter: String,
        limit: Int,
        fresh: Boolean
    ): CombinedSubResult {
        val subArgs = JSONObject()
            .put("kind", "subreddit")
            .put("subreddit", sub)
            .put("sort", sort)
            .put("timeFilter", timeFilter)
            .put("after", cursor)
            .put("limit", limit)
        return try {
            val path = listingPath(subArgs)
            val raw = getJsonText(context, path, fresh)
            val out = parseListingOrLog(raw, path, context)
            CombinedSubResult(
                out.optJSONArray("items") ?: JSONArray(),
                out.optString("after").ifEmpty { "-" },
                null
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLog.log("RedditApi", "combination sub r/$sub failed cursor=$cursor", e)
            CombinedSubResult(JSONArray(), cursor, e)
        }
    }

    /** One page of a combined feed: fetch each subreddit's page (its own
     *  cursor ride along in the combined `after` string), merge+dedupe
     *  in Rust, then apply the usual post filter. A failing subreddit is
     *  skipped this page (logged); only all-fail surfaces an error.
     *
     *  Pages are fetched in parallel (bounded): a first load used to pay
     *  every subreddit's latency back to back, so a 4-subreddit list took
     *  sum-of-latencies instead of the slowest single request. Token
     *  acquisition stays serialized inside AccountManager (synchronized),
     *  and results are collected by subreddit index, so merge order,
     *  cursor order and first-error choice are unchanged. */
    private fun fetchCombinedListing(
        context: Context,
        listingArgs: JSONObject,
        fresh: Boolean
    ): Pair<List<RustPost>, String> {
        val subs = combinationSubs(listingArgs.optString("subreddit"))
        if (subs.isEmpty()) return emptyList<RustPost>() to ""
        val sort = listingArgs.optString("sort")
        val timeFilter = listingArgs.optString("timeFilter")
        val limit = listingArgs.optInt("limit", 25)
        val cursorsArr = RustCore.call(
            "util.combination_cursors",
            JSONObject()
                .put("after", listingArgs.optString("after"))
                .put("count", subs.size)
        ).optJSONArray("cursors") ?: JSONArray()
        val cursors = List(subs.size) { cursorsArr.optString(it) }
        val results = runBlocking {
            val out = mutableListOf<CombinedSubResult>()
            for (chunk in subs.withIndex().chunked(COMBINED_FETCH_PARALLELISM)) {
                val deferreds = chunk.map { (index, sub) ->
                    async(Dispatchers.IO) {
                        val cursor = cursors[index]
                        if (cursor == "-") {
                            CombinedSubResult(JSONArray(), "-", null)
                        } else {
                            fetchCombinedSubPage(
                                context, sub, cursor, sort, timeFilter, limit, fresh
                            )
                        }
                    }
                }
                for (deferred in deferreds) out += deferred.await()
            }
            out
        }
        val allItems = JSONArray()
        val nextCursors = mutableListOf<String>()
        var successes = 0
        var firstError: Exception? = null
        for (result in results) {
            for (j in 0 until result.items.length()) {
                result.items.optJSONObject(j)?.let { allItems.put(it) }
            }
            nextCursors += result.nextCursor
            if (result.error == null) {
                successes++
            } else if (firstError == null) {
                firstError = result.error
            }
        }
        if (successes == 0) {
            throw firstError ?: IllegalStateException("All subreddits in the combination failed")
        }
        val merged = RustCore.call(
            "reddit.merge_combined",
            JSONObject().put("items", allItems).put("sort", sort)
        ).optJSONArray("items") ?: JSONArray()
        val posts = applyPostFilter(context, merged)
        val nextAfter = if (nextCursors.all { it == "-" }) "" else RustCore.callString(
            "util.encode_combination_cursors",
            JSONObject().put("cursors", JSONArray(nextCursors)),
            "text"
        )
        return posts to nextAfter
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
        val path = RustCore.callString(
            "api.subreddit_about_path", JSONObject().put("subreddit", subreddit), "path"
        )
        val raw = getJsonText(context, path)
        val out = RustCore.call("reddit.parse_subreddit_about", JSONObject().put("json", raw))
        return RustSubreddit.fromJson(out)
    }

    /** Batch-resolve subreddits by short id via one /api/info.json call. */
    fun fetchSubredditsByIds(context: Context, ids: List<String>): List<RustSubreddit> {
        if (ids.isEmpty()) return emptyList()
        val joined = ids.joinToString(",") { "t5_$it" }
        val raw = getJsonText(context, "/api/info.json?raw_json=1&id=$joined", true)
        return parseListing(raw).subreddits
    }

    data class SubredditRule(
        val kind: String,
        val shortName: String,
        val title: String,
        val description: String,
        val violationReason: String
    )

    fun fetchSubredditRules(context: Context, subreddit: String): List<SubredditRule> {
        val path = RustCore.callString(
            "api.subreddit_rules_path", JSONObject().put("subreddit", subreddit), "path"
        )
        val raw = getJsonText(context, path)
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
        val path = RustCore.callString(
            "api.user_about_path", JSONObject().put("username", username), "path"
        )
        val raw = getJsonText(context, path)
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
        val built = RustCore.call(
            "api.morechildren",
            JSONObject()
                .put("linkFullname", linkFullname)
                .put("children", JSONArray(childrenIds))
                .put("sort", sort)
        )
        val body = postFormText(
            context, built.optString("path"), built.optString("body")
        )
        val out = RustCore.call(
            "reddit.parse_morechildren", JSONObject().put("json", body)
        )
        return parseListingJson(out).commentRows
    }

    // mutations (request building in Rust; HTTP here) --------------------------

    fun vote(context: Context, fullname: String, dir: Int) {
        postBuilt(
            context,
            RustCore.call(
                "api.vote",
                JSONObject().put("fullname", fullname).put("dir", dir)
            )
        )
    }

    fun save(context: Context, fullname: String, undo: Boolean) {
        postBuilt(
            context,
            RustCore.call(
                "api.save",
                JSONObject().put("fullname", fullname).put("undo", undo)
            )
        )
    }

    fun hide(context: Context, fullname: String) {
        postBuilt(
            context,
            RustCore.call("api.hide", JSONObject().put("fullname", fullname))
        )
    }

    fun subscribe(context: Context, subredditFullname: String, subscribe: Boolean) {
        postBuilt(
            context,
            RustCore.call(
                "api.subscribe",
                JSONObject().put("sr", subredditFullname).put("subscribe", subscribe)
            )
        )
    }

    fun addComment(context: Context, thingFullname: String, text: String) {
        postBuilt(
            context,
            RustCore.call(
                "api.comment",
                JSONObject().put("thingId", thingFullname).put("text", text)
            )
        )
    }

    fun editThing(context: Context, thingFullname: String, text: String) {
        postBuilt(
            context,
            RustCore.call(
                "api.edit",
                JSONObject().put("thingId", thingFullname).put("text", text)
            )
        )
    }

    fun deleteThing(context: Context, thingFullname: String) {
        postBuilt(
            context,
            RustCore.call("api.delete", JSONObject().put("fullname", thingFullname))
        )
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
        val built = RustCore.call(
            "api.submit",
            JSONObject()
                .put("subreddit", subreddit)
                .put("kind", kind)
                .put("title", title)
                .put("text", text)
                .put("url", url)
                .put("nsfw", nsfw)
                .put("spoiler", spoiler)
        )
        val json = postBuilt(context, built)
        return RustCore.call(
            "api.submit_result_name", JSONObject().put("json", json)
        ).optString("name")
    }

    fun sendMessage(context: Context, to: String, subject: String, text: String) {
        postBuilt(
            context,
            RustCore.call(
                "api.compose",
                JSONObject().put("to", to).put("subject", subject).put("text", text)
            )
        )
    }

    fun markMessageRead(context: Context, fullname: String) {
        postBuilt(
            context,
            RustCore.call("api.mark_read", JSONObject().put("fullname", fullname))
        )
    }

    fun markAllMessagesRead(context: Context) {
        postBuilt(context, RustCore.call("api.mark_all_read"))
    }

    fun report(context: Context, fullname: String, reason: String) {
        postBuilt(
            context,
            RustCore.call(
                "api.report",
                JSONObject().put("fullname", fullname).put("reason", reason)
            )
        )
    }

    /** Block/unblock by t2 fullname (resolve via [resolveUserFullname]). */
    fun blockUserByFullname(context: Context, userFullname: String, blocked: Boolean) {
        postBuilt(
            context,
            RustCore.call(
                "api.block_user",
                JSONObject().put("fullname", userFullname).put("blocked", blocked)
            )
        )
    }

    /** t2 fullname for [username] from their about page ("" on failure). */
    fun resolveUserFullname(context: Context, username: String): String {
        val id = fetchUserAbout(context, username).optString("id")
        if (id.isEmpty()) return ""
        return if (id.startsWith("t2_")) id else "t2_$id"
    }

    /** Subreddits the logged-in user is subscribed to (main menu). */
    fun fetchSubscribedSubreddits(context: Context): List<RustSubreddit> {
        val path = RustCore.callString("api.subscribed_path", JSONObject(), "path")
        val raw = getJsonText(context, path)
        val out = RustCore.call("reddit.parse_subreddit_list", JSONObject().put("json", raw))
        val arr = out.optJSONArray("subreddits") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { RustSubreddit.fromJson(it) }
        }
    }

    data class MultiListItem(val name: String, val path: String)

    /** Multireddits owned by [username] (`/user/<name>/multis`). */
    fun fetchMultireddits(context: Context, username: String): List<MultiListItem> {
        val path = RustCore.callString(
            "api.multis_path", JSONObject().put("username", username), "path"
        )
        val raw = getJsonText(context, path)
        val out = RustCore.call("reddit.parse_multireddits", JSONObject().put("json", raw))
        val arr = out.optJSONArray("multis") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = obj.optString("name")
            val path = obj.optString("path")
            if (name.isEmpty()) null else MultiListItem(name, path)
        }
    }
}
