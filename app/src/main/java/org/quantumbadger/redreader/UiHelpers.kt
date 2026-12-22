package org.quantumbadger.redreader

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ClickableSpan
import android.text.style.ImageSpan
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.ContextThemeWrapper
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.DrawableCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.quantumbadger.redreader.activities.ImageViewActivity
import java.io.File
import java.nio.ByteBuffer

/** Small UI utilities shared by the activities (shell-side helpers). */
object UiHelpers {

    /** Shared scope for inline-image loads (one per image was wasteful). */
    private val inlineImageScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Max height (dp) for inline comment images; tall images shrink to fit. */
    const val INLINE_IMAGE_MAX_HEIGHT_DP = 240

    /**
     * Aspect-preserved size fitting ([maxW] x [maxH]) for an ([iw] x [ih])
     * image. Tall images come out narrower than [maxW] so their height is
     * capped; wide images keep full width. Null when any dimension is
     * non-positive (caller keeps the placeholder bounds).
     */
    fun inlineImageSize(iw: Int, ih: Int, maxW: Int, maxH: Int): Pair<Int, Int>? {
        val r = RustCore.call(
            "media.inline_image_size",
            JSONObject()
                .put("iw", iw).put("ih", ih).put("maxW", maxW).put("maxH", maxH)
        )
        val w = r.optInt("width")
        val h = r.optInt("height")
        return if (w > 0 && h > 0) Pair(w, h) else null
    }

    /**
     * Source URL of the inline-media range covering [offset] (half-open
     * [start, end)), or null when the offset sits on plain text or a span
     * without a source. Ranges come from ImageSpans in a comment body.
     */
    fun inlineMediaUrlAtOffset(ranges: List<Triple<Int, Int, String>>, offset: Int): String? =
        ranges.firstOrNull { offset >= it.first && offset < it.second && it.third.isNotEmpty() }?.third

    /**
     * Pan deltas for a one-finger drag: both components are dropped
     * until the image has been zoomed in at least once this viewer
     * session, so a first-open drag never shifts the image — it
     * belongs to the system gesture navigation (edge back swipe
     * horizontally, and no accidental shifting vertically either).
     */
    fun gatedPanDelta(hasZoomedOnce: Boolean, dx: Float, dy: Float): Pair<Float, Float> =
        if (hasZoomedOnce) Pair(dx, dy) else Pair(0f, 0f)

    /**
     * Scale after a pinch step on video: before the first zoom-in the
     * floor is the fit scale (pinch-out at fit is a no-op); once the
     * session latch is set the floor drops to the image viewer's 0.5.
     * Ceiling is 8x either way. Pinch-in is never blocked — it is what
     * opens the latch.
     */
    fun gatedVideoScale(hasZoomedOnce: Boolean, currentScale: Float, factor: Float): Float {
        val minScale = if (hasZoomedOnce) 0.5f else 1f
        return (currentScale * factor).coerceIn(minScale, 8f)
    }

    /**
     * True when [post] is playable as a fullscreen-feed video: a Reddit
     * video post or a direct video-file link. GIFs (including
     * format=mp4 GIFs) and embed pages are excluded.
     */
    fun isInfinityVideo(post: RustPost): Boolean {
        if (post.isVideo) return true
        val path = post.findUrl.substringBefore('?').lowercase()
        return path.endsWith(".mp4") || path.endsWith(".webm") ||
            path.endsWith(".mov") || path.endsWith(".m3u8")
    }

    /** Vote dir to send after tapping [tappedDir] given the current
     *  likes state ("up" | "down" | "none"): tapping the active dir
     *  again turns the vote off. */
    fun voteToggle(currentLikes: String, tappedDir: Int): Int =
        if ((currentLikes == "up" && tappedDir == 1) ||
            (currentLikes == "down" && tappedDir == -1)
        ) 0 else tappedDir

    /** Score delta when moving from [currentLikes] to [newDir]. */
    fun voteDelta(currentLikes: String, newDir: Int): Long {
        fun value(dir: Int): Long = when (dir) {
            1 -> 1L
            -1 -> -1L
            else -> 0L
        }
        val current = when (currentLikes) {
            "up" -> 1
            "down" -> -1
            else -> 0
        }
        return value(newDir) - value(current)
    }

    /**
     * Whether the screen must stay on for native video playback:
     * while play-when-ready is engaged and the player is buffering or
     * ready (buffering included so a stall cannot sleep the screen
     * mid-video). Paused, ended and idle release the screen.
     */
    fun videoKeepScreenOn(playWhenReady: Boolean, playbackState: Int): Boolean =
        playWhenReady &&
            (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY)

    /** Resolves a theme color attribute (framework or RR custom attrs).
     *  The fallback is night-aware so a missing attribute can never
     *  resolve to invisible black-on-dark (or white-on-light). */
    fun resolveThemeColor(context: Context, attrResId: Int): Int {
        val night = (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val typed = context.obtainStyledAttributes(intArrayOf(attrResId))
        val color = typed.getColor(0, if (night) Color.WHITE else Color.BLACK)
        typed.recycle()
        return color
    }

    /**
     * PopupMenu wrapped in the RR popup theme matching the current
     * dark/light kind. Bare `PopupMenu(activity, …)` inherits whichever
     * popup styling the activity theme happens to resolve, which
     * produced black text on black menus — always build via this.
     */
    fun popupMenu(context: Context, anchor: View): PopupMenu {
        val themed = ContextThemeWrapper(
            context,
            if (Prefs.isDarkTheme(context)) R.style.RR_PopupTheme_Dark
            else R.style.RR_PopupTheme_Light
        )
        return PopupMenu(themed, anchor)
    }

    /**
     * Popup for a long-press on inline comment media: save [url] to the
     * gallery via [onSave] (the host activity's scoped download), open it
     * in the viewer, or copy its URL.
     */
    fun showInlineMediaMenu(context: Context, anchor: View, url: String, onSave: () -> Unit) {
        val popup = popupMenu(context, anchor)
        popup.menu.add(0, 1, 0, "Save media")
        popup.menu.add(0, 2, 0, "Open image")
        popup.menu.add(0, 3, 0, "Copy image URL")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> onSave()
                2 -> context.startActivity(ImageViewActivity.intent(context, url, ""))
                3 -> copyToClipboard(context, "image URL", url)
            }
            true
        }
        popup.show()
    }

    /** Report dialog (optional reason) for a post/comment/message fullname. */
    fun showReportDialog(context: Context, fullname: String, onReport: (String) -> Unit) {
        val input = EditText(context).apply { hint = "Reason (optional)" }
        AlertDialog.Builder(context)
            .setTitle("Report")
            .setMessage("Report this to the Reddit admins/moderators?")
            .setView(input)
            .setPositiveButton("Report") { _, _ ->
                onReport(input.text.toString().trim())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Toggle [username] in the local block list (always) and on Reddit
     * when logged in (best-effort). [afterChange] refreshes visible rows.
     */
    fun toggleBlockedUser(activity: BaseActivity, username: String, afterChange: () -> Unit) {
        val blocked = username !in Prefs.blockedUsers()
        Prefs.setBlockedUser(username, blocked)
        afterChange()
        toast(
            activity,
            if (blocked) "Blocked u/$username" else "Unblocked u/$username"
        )
        if (AccountManager.isLoggedIn()) {
            activity.apiCall(
                block = {
                    val fullname = RedditApi.resolveUserFullname(activity, username)
                    if (fullname.isNotEmpty()) {
                        RedditApi.blockUserByFullname(activity, fullname, blocked)
                    }
                    Unit
                },
                ui = { },
                onError = { e ->
                    CrashLog.log("UiHelpers", "block API failed user=$username", e)
                }
            )
        }
    }

    /** User profile dialog (about data + jump to their posts/comments). */
    fun showUserProfileDialog(activity: BaseActivity, username: String) {
        activity.apiCall(
            block = { RedditApi.fetchUserAbout(activity, username) },
            ui = { about ->
                if (activity.isFinishing || activity.isDestroyed) return@apiCall
                val created = about.optDouble("createdUtc", 0.0)
                val text = buildString {
                    append("u/").append(about.optString("name").ifEmpty { username }).append("\n\n")
                    append("Post karma: ").append(about.optLong("linkKarma")).append("\n")
                    append("Comment karma: ").append(about.optLong("commentKarma")).append("\n")
                    if (created > 0) {
                        append("Account since: ").append(timeAgoShort(created)).append(" ago\n")
                    }
                    if (about.optBoolean("isGold")) append("Gold\n")
                    if (about.optBoolean("isMod")) append("Moderator\n")
                    if (about.optBoolean("over18")) append("NSFW\n")
                }
                AlertDialog.Builder(activity)
                    .setTitle("u/$username")
                    .setMessage(text)
                    .setPositiveButton("Posts") { _, _ ->
                        activity.startActivity(
                            org.quantumbadger.redreader.activities.PostListingActivity.userIntent(
                                activity, "user_posts", username, "new"
                            )
                        )
                    }
                    .setNeutralButton("Comments") { _, _ ->
                        activity.startActivity(
                            org.quantumbadger.redreader.activities.PostListingActivity.userIntent(
                                activity, "user_comments", username, "new"
                            )
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            },
            onError = { e -> showError(activity, "User profile failed", e.message ?: "Unknown error") }
        )
    }

    /**
     * Data-index of the next/previous depth-0 ("main") comment relative to
     * [from] in [depths] (depth per visible row, -1 for non-comment rows).
     * Null when there is none in that direction.
     */
    fun adjacentMainComment(depths: List<Int>, from: Int, forward: Boolean): Int? {
        val arr = JSONArray()
        depths.forEach { arr.put(it) }
        val idx = RustCore.call(
            "util.adjacent_main_comment",
            JSONObject().put("depths", arr).put("from", from).put("forward", forward)
        ).optInt("index", -1)
        return idx.takeIf { it >= 0 }
    }

    /**
     * Collapses [toolbar] (animating its layout height to 0) after a
     * sustained downward scroll of [list], and restores it on sustained
     * upward scroll or when the list reaches the top. Used instead of
     * CoordinatorLayout scroll flags because the listing layout is a
     * plain LinearLayout shared by all listing screens.
     */
    fun attachToolbarHideOnScroll(toolbar: Toolbar, list: RecyclerView) {
        val density = toolbar.resources.displayMetrics.density
        val fullHeight = toolbar.layoutParams?.height?.takeIf { it > 0 }
            ?: (48 * density).toInt().coerceAtLeast(1)
        val threshold = (48 * density).toInt().coerceAtLeast(1)
        var hidden = false
        var accumulator = 0
        var animator: ValueAnimator? = null

        fun animateTo(target: Int) {
            animator?.cancel()
            val start = toolbar.layoutParams?.height ?: fullHeight
            if (start == target) return
            animator = ValueAnimator.ofInt(start, target).apply {
                duration = 200
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    toolbar.layoutParams?.let { lp ->
                        lp.height = anim.animatedValue as Int
                        toolbar.layoutParams = lp
                    }
                }
                start()
            }
        }
        fun setHidden(h: Boolean) {
            if (hidden == h) return
            hidden = h
            animateTo(if (h) 0 else fullHeight)
        }

        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                // Hide/show decision (accumulator + threshold) lives in Rust.
                val r = RustCore.call(
                    "ui.toolbar_action",
                    JSONObject()
                        .put("dy", dy)
                        .put("canScrollUp", rv.canScrollVertically(-1))
                        .put("hidden", hidden)
                        .put("accumulator", accumulator)
                        .put("threshold", threshold)
                )
                accumulator = r.optInt("accumulator")
                when (r.optString("action")) {
                    "hide" -> setHidden(true)
                    "show" -> setHidden(false)
                }
            }
        })
    }

    fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    fun showError(activity: Activity, title: String = "Error", message: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        // Scrollable message so verbose errors (incl. stacktraces) stay readable.
        val textView = TextView(activity).apply {
            text = message
            setPadding(48, 32, 48, 32)
            textSize = 13f
            movementMethod = android.text.method.ScrollingMovementMethod.getInstance()
        }
        val scrollView = android.widget.ScrollView(activity).apply {
            addView(textView)
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(scrollView)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // Pure helpers below delegate to the Rust core (util/media commands);
    // their logic and tests live in rust/redreader-core/src/util.rs.

    /** URL with query/fragment stripped — for reliable suffix checks. */
    fun stripQuery(url: String): String =
        RustCore.callString("util.strip_query", JSONObject().put("url", url), "text")

    fun isVideoFileUrl(url: String): Boolean =
        RustCore.call("media.is_video_url", JSONObject().put("url", url)).optBoolean("result")

    fun isGifUrl(url: String): Boolean =
        RustCore.call("media.is_gif_url", JSONObject().put("url", url)).optBoolean("result")

    fun isWebmUrl(url: String): Boolean =
        RustCore.call("media.is_webm_url", JSONObject().put("url", url)).optBoolean("result")

    /** Media kind for one viewer page: "video" | "gif" | "image". */
    fun mediaKindForUrl(url: String): String =
        RustCore.callString("media.kind_for_url", JSONObject().put("url", url), "kind")

    /**
     * Sniffs the actual image format from magic bytes (CDNs may transcode,
     * so the URL extension is not trustworthy): "gif" | "jpeg" | "png" |
     * "webp" | "avif" | "mp4" (ISO-BMFF container), or null when
     * unrecognized/short. Only the first 16 bytes are sent to the Rust
     * core (as hex) for sniffing.
     */
    fun sniffImageMime(bytes: ByteArray): String? {
        val hex = bytes.take(16).joinToString("") { "%02x".format(it) }
        return RustCore.callString(
            "media.sniff_mime", JSONObject().put("hex", hex), "mime"
        ).takeIf { it.isNotEmpty() }
    }

    /**
     * Normalizes a subreddit combination like "pics + funny" or
     * "r/pics+r/funny" to "pics+funny"; null when empty or any part is
     * not a valid subreddit name.
     */
    fun normalizeSubredditCombo(input: String): String? =
        RustCore.callString(
            "util.normalize_subreddit_combo", JSONObject().put("text", input), "combo"
        ).takeIf { it.isNotEmpty() }

    /** Clamp a gallery page index into [0, total-1]; 0 when there are no pages. */
    fun clampGalleryIndex(index: Int, total: Int): Int =
        RustCore.call(
            "util.clamp_gallery_index",
            JSONObject().put("index", index).put("total", total)
        ).optInt("value")

    /** Gallery position badge, e.g. "[1/4]"; empty when there are no pages. */
    fun galleryIndicator(index: Int, total: Int): String =
        RustCore.callString(
            "util.gallery_indicator",
            JSONObject().put("index", index).put("total", total),
            "text"
        )

    /** Direct image URLs of a gallery post, in order, empties dropped. */
    fun galleryUrls(post: RustPost): List<String> =
        post.galleryItems.map { it.url }.filter { it.isNotEmpty() }

    /**
     * Sibling audio URL for a Reddit DASH video file: `DASH_<height>.mp4`
     * renditions are video-only, the sound is in `DASH_audio.mp4` beside
     * them. Mirrors the Rust core derivation (the viewer works from page
     * URLs, including gallery pages). "" when there is no separate track.
     */
    fun audioUrlForVideoUrl(url: String): String =
        RustCore.callString(
            "util.audio_url_for_video", JSONObject().put("url", url), "text"
        )

    /**
     * Prefetch trigger for infinite scroll: load the next page when the
     * items remaining after the last visible one drop to a threshold of
     * at least [PREFETCH_MIN_ITEMS] items / two screenfuls, whichever is
     * larger — aggressive enough that scrolling never reaches a
     * not-yet-loaded (blank) end.
     */
    fun shouldLoadNextPage(total: Int, lastVisible: Int, visibleCount: Int): Boolean =
        RustCore.call(
            "util.should_load_next_page",
            JSONObject()
                .put("total", total)
                .put("lastVisible", lastVisible)
                .put("visibleCount", visibleCount)
        ).optBoolean("result")

    const val PREFETCH_MIN_ITEMS = 60

    /**
     * Resolve a font-scale preference value: the per-category raw value
     * (stored as a float string, "-1" = use global), falling back to the
     * global raw value, then to 1.0. Pure function for unit tests.
     */
    fun resolveFontScale(raw: String?, globalRaw: String?): Float =
        RustCore.call(
            "util.resolve_font_scale",
            JSONObject().put("raw", raw ?: "").put("globalRaw", globalRaw ?: "")
        ).optDouble("value", 1.0).toFloat()

    fun copyToClipboard(context: Context, label: String, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        toast(context, "Copied to clipboard")
    }

    fun shareText(context: Context, text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, "Share"))
    }

    fun openExternal(context: Context, url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast(context, "No app found to open link")
        }
    }

    /** Writes [bytes] to a cache file and returns a FileProvider Uri for sharing. */
    fun shareImage(context: Context, bytes: ByteArray, filename: String): Uri? {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, filename)
        return runCatching {
            file.writeBytes(bytes)
            FileProvider.getUriForFile(
                context, "org.quantumbadger.redreader.fileprovider", file
            )
        }.getOrNull()
    }

    fun timeAgoShort(createdUtc: Double): String {
        val now = System.currentTimeMillis() / 1000.0
        return RustCore.call(
            "format.time_ago",
            JSONObject().put("createdUtc", createdUtc).put("nowUtc", now)
        ).optString("short")
    }

    /** Posts of one fetched page to actually display: when [hideRead]
     *  is on, posts already marked read are dropped (the listing
     *  cursor has still advanced past them; chain-fill fetches more
     *  when the viewport comes up short). */
    fun visiblePosts(posts: List<RustPost>, hideRead: Boolean): List<RustPost> =
        if (hideRead) posts.filter { !it.isRead } else posts

    fun scoreText(value: Long): String =
        RustCore.call("format.score", JSONObject().put("value", value)).optString("text")

    /**
     * Renders a markdown comment/selftext body into a TextView as styled
     * text (links routed back through the in-app [LinkHandler]).
     */
    fun setBodyText(context: Context, textView: TextView, markdown: String) {
        setHtmlText(context, textView, markdownHtml(markdown))
    }

    /** Markdown -> HTML via the Rust core (cacheable by callers). */
    fun markdownHtml(markdown: String): String =
        RustCore.callString(
            "markdown.to_html", JSONObject().put("text", markdown), "html"
        )

    /** Render pre-computed HTML (e.g. from an adapter cache) into a TextView. */
    fun setBodyHtml(context: Context, textView: TextView, html: String) {
        setHtmlText(context, textView, html)
    }

    fun setHtmlText(context: Context, textView: TextView, html: String) {
        val imageGetter = InlineImageGetter(context, textView)
        val spanned: Spanned = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT, imageGetter, null)
        } else {
            @Suppress("DEPRECATION")
            Html.fromHtml(html, imageGetter, null)
        }
        // Re-route URLSpans through the in-app link handler.
        val editable = SpannableStringBuilder(spanned)
        // Ranges covered by tappable inline images: their tap opens the
        // viewer, so a URLSpan over the same range (linked image) must not
        // also become a competing ClickableSpan.
        var imageSpans = editable.getSpans(0, editable.length, ImageSpan::class.java)
        // Inline comment media preference (always | wifionly | never):
        // when off, image placeholders are stripped from the text entirely.
        val mediaAllowed = Prefs.modeAllowsNow(context, Prefs.inlineCommentMediaMode(context))
        if (!mediaAllowed && imageSpans.isNotEmpty()) {
            for (span in imageSpans.sortedByDescending { editable.getSpanStart(it) }) {
                val start = editable.getSpanStart(span)
                val end = editable.getSpanEnd(span)
                if (start >= 0 && end > start) editable.delete(start, end)
            }
            imageSpans = emptyArray()
        }
        val linksClickable = Prefs.linkTextClickable(context)
        val imageRanges = imageSpans
            .filter { !it.source.isNullOrEmpty() }
            .map { editable.getSpanStart(it) to editable.getSpanEnd(it) }
        val urlSpans = editable.getSpans(0, editable.length, URLSpan::class.java)
        for (span in urlSpans) {
            val start = editable.getSpanStart(span)
            val end = editable.getSpanEnd(span)
            val flags = editable.getSpanFlags(span)
            editable.removeSpan(span)
            if (!linksClickable) continue
            if (imageRanges.any { (s, e) -> start < e && s < end }) continue
            val url = span.url
            val clickable = object : android.text.style.ClickableSpan() {
                override fun onClick(widget: View) {
                    LinkHandler.open(context, url)
                }
                override fun updateDrawState(ds: android.text.TextPaint) {
                    super.updateDrawState(ds)
                    ds.isUnderlineText = true
                }
            }
            editable.setSpan(clickable, start, end, flags)
        }
        // Inline images open in the full viewer when tapped.
        for (span in imageSpans) {
            val start = editable.getSpanStart(span)
            val end = editable.getSpanEnd(span)
            val flags = editable.getSpanFlags(span)
            val source = span.source ?: continue
            val clickable = object : ClickableSpan() {
                override fun onClick(widget: View) {
                    context.startActivity(ImageViewActivity.intent(context, source, ""))
                }
                override fun updateDrawState(ds: android.text.TextPaint) {}
            }
            editable.setSpan(clickable, start, end, flags)
        }
        textView.text = editable
        textView.movementMethod = if (linksClickable) {
            LinkMovementMethod.getInstance()
        } else {
            null
        }
    }

    /** Scrollable key/value properties dialog with a Copy action (debug info). */
    fun showPropertiesDialog(context: Context, title: String, lines: List<Pair<String, String>>) {
        val text = lines.joinToString("\n") { "${it.first}: ${it.second}" }
        val body = TextView(context).apply {
            this.text = text
            setPadding(48, 32, 48, 32)
            textSize = 13f
            movementMethod = android.text.method.ScrollingMovementMethod.getInstance()
        }
        val scroll = android.widget.ScrollView(context).apply { addView(body) }
        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("Copy") { _, _ -> copyToClipboard(context, "properties", text) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Serializes a preferences map for backup export (typed envelope). */
    fun prefsMapToJson(map: Map<String, Any?>): String {
        val entries = JSONObject()
        for ((key, value) in map) {
            val entry = JSONObject()
            when (value) {
                is Boolean -> entry.put("t", "b").put("v", value)
                is Int -> entry.put("t", "i").put("v", value)
                is Long -> entry.put("t", "l").put("v", value)
                is Float -> entry.put("t", "f").put("v", value.toDouble())
                is Set<*> -> entry.put("t", "set").put("v", JSONArray(value.map { it.toString() }))
                is String -> entry.put("t", "str").put("v", value)
                else -> continue
            }
            entries.put(key, entry)
        }
        return JSONObject()
            .put("format", "redreader-rust-prefs-1")
            .put("entries", entries)
            .toString()
    }

    /** Inverse of [prefsMapToJson]; null when the envelope is not ours. */
    fun prefsMapFromJson(json: String): Map<String, Any>? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (root.optString("format") != "redreader-rust-prefs-1") return null
        val entries = root.optJSONObject("entries") ?: return null
        val out = mutableMapOf<String, Any>()
        val keys = entries.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val entry = entries.optJSONObject(key) ?: continue
            when (entry.optString("t")) {
                "b" -> out[key] = entry.optBoolean("v")
                "i" -> out[key] = entry.optInt("v")
                "l" -> out[key] = entry.optLong("v")
                "f" -> out[key] = entry.optDouble("v").toFloat()
                "str" -> out[key] = entry.optString("v")
                "set" -> {
                    val arr = entry.optJSONArray("v") ?: continue
                    out[key] = (0 until arr.length()).map { arr.optString(it) }.toSet()
                }
            }
        }
        return out
    }

    /**
     * Wrapper whose inner drawable arrives asynchronously; bounds are
     * tracked here so the span relayouts with the real aspect once the
     * image decodes. Initially a one-line placeholder.
     */
    private class InlineImageDrawable : Drawable() {
        private var inner: Drawable? = ColorDrawable(Color.TRANSPARENT)
        private var w: Int = 0
        private var h: Int = 0

        fun setInner(drawable: Drawable) {
            inner = drawable
            drawable.setBounds(0, 0, w, h)
            invalidateSelf()
        }

        override fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {
            super.setBounds(left, top, right, bottom)
            w = right - left
            h = bottom - top
            inner?.setBounds(0, 0, w, h)
        }

        override fun draw(canvas: Canvas) {
            inner?.draw(canvas)
        }

        override fun setAlpha(alpha: Int) {
            inner?.alpha = alpha
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            inner?.colorFilter = colorFilter
        }

        override fun getOpacity(): Int = inner?.opacity ?: PixelFormat.TRANSLUCENT

        override fun getIntrinsicWidth(): Int = w
        override fun getIntrinsicHeight(): Int = h
    }

    /**
     * Loads `<img>` sources for Html.fromHtml off the main thread and
     * swaps decoded drawables into their spans. GIFs animate via
     * AnimatedImageDrawable on API 28+ (static Movie frame below).
     * Completion is guarded by span identity so a recycled holder can
     * never receive another row's image.
     */
    private class InlineImageGetter(
        context: Context,
        private val textView: TextView
    ) : Html.ImageGetter {

        private val appContext: Context = context.applicationContext

        private fun targetWidthPx(): Int {
            val viewWidth = textView.width
            if (viewWidth > 0) return viewWidth
            val screen = appContext.resources.displayMetrics.widthPixels
            val margins = (48 * appContext.resources.displayMetrics.density).toInt()
            return (screen - margins).coerceAtLeast(1)
        }

        override fun getDrawable(source: String?): Drawable {
            val targetWidth = targetWidthPx()
            val maxHeightPx = (Prefs.inlineMediaMaxHeightDp(appContext) *
                appContext.resources.displayMetrics.density).toInt().coerceAtLeast(1)
            val lineHeight = (16 * appContext.resources.displayMetrics.density)
                .toInt().coerceAtLeast(1)
            val wrapped = InlineImageDrawable()
            wrapped.setBounds(0, 0, targetWidth, lineHeight)
            if (!source.isNullOrEmpty()) {
                UiHelpers.inlineImageScope.launch {
                    try {
                        // Fetch the URL exactly as signed: Reddit preview
                        // URLs 403 on any query change (the s= token binds
                        // every parameter), so format=mp4 GIF previews are
                        // fetched as MP4 and shown via a decoded first
                        // frame (decodeInline) instead of a rewritten URL.
                        val bytes = ImageLoader.downloadBytes(appContext, source)
                        if (bytes == null) {
                            CrashLog.log("InlineImage", "download failed url=$source")
                            return@launch
                        }
                        val decoded = decodeInline(source, bytes, targetWidth, maxHeightPx)
                        if (decoded == null) {
                            CrashLog.log(
                                "InlineImage",
                                "decode failed mime=${UiHelpers.sniffImageMime(bytes)} " +
                                    "url=$source bytes=${bytes.size}"
                            )
                            ImageLoader.evict(appContext, source)
                            return@launch
                        }
                        withContext(Dispatchers.Main) {
                            val current = textView.text as? Spanned ?: return@withContext
                            val spans = current.getSpans(
                                0, current.length, ImageSpan::class.java
                            )
                            if (spans.any { it.drawable === wrapped }) {
                                val fitted = UiHelpers.inlineImageSize(
                                    decoded.intrinsicWidth, decoded.intrinsicHeight,
                                    targetWidth, maxHeightPx
                                )
                                if (fitted != null) {
                                    wrapped.setBounds(0, 0, fitted.first, fitted.second)
                                }
                                wrapped.setInner(decoded)
                                textView.text = textView.text
                                textView.invalidate()
                                textView.requestLayout()
                            }
                        }
                    } catch (e: Exception) {
                        CrashLog.log("InlineImage", "load failed url=$source", e)
                        ImageLoader.evict(appContext, source)
                    }
                }
            }
            return wrapped
        }

        @SuppressLint("NewApi")
        private fun decodeInline(
            source: String, bytes: ByteArray, targetWidth: Int, maxHeightPx: Int
        ): Drawable? {
            // Route by sniffed format, not the URL extension: CDNs may
            // transcode (e.g. GIF -> animated WebP). ImageDecoder failures
            // fall back to a BitmapFactory first-frame decode below so the
            // image still shows instead of vanishing.
            val mime = UiHelpers.sniffImageMime(bytes)
            // Video bytes behind an image URL (Reddit .gif?format=mp4
            // previews when the image-bytes variant could not be served):
            // show the first frame inline; the tap still opens the
            // viewer, which plays the video itself.
            if (mime == "mp4" || UiHelpers.isVideoFileUrl(source)) {
                decodeVideoFrame(bytes, targetWidth)?.let { return it }
            }
            val animatedCapable = mime == "gif" || mime == "webp" || mime == "avif"
            if (animatedCapable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                (mime != "avif" || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            ) {
                try {
                    val drawable = ImageDecoder.decodeDrawable(
                        ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                    )
                    (drawable as? AnimatedImageDrawable)?.let {
                        it.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                        if (Prefs.inlineMediaAutoplay(appContext)) it.start()
                    }
                    if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
                        return drawable
                    }
                    CrashLog.log(
                        "InlineImage",
                        "decoder yielded empty drawable mime=$mime url=$source bytes=${bytes.size}"
                    )
                } catch (e: Exception) {
                    CrashLog.log(
                        "InlineImage",
                        "decoder failed mime=$mime url=$source bytes=${bytes.size}",
                        e
                    )
                }
            }
            // Still images, and GIFs below API 28 (first frame only). Decode
            // bounds first, then sample down to the fitted inline size; the
            // full viewer loads full resolution on its own.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val fit = UiHelpers.inlineImageSize(
                bounds.outWidth, bounds.outHeight, targetWidth, maxHeightPx
            )
            var sample = 1
            if (fit != null) {
                while (bounds.outWidth / (sample * 2) >= fit.first &&
                    bounds.outHeight / (sample * 2) >= fit.second
                ) {
                    sample *= 2
                }
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            val resources: Resources = appContext.resources
            return BitmapDrawable(resources, bitmap)
        }

        /** A frame of in-memory video bytes as a drawable (inline poster
         *  for mp4-format GIF previews), downscaled when huge.
         *
         *  Seeking is tried several ways: transcoded preview MP4s can
         *  have their first sync sample after t=0 (or an edit-list start
         *  offset), where a single closest-sync grab at 0 returns null —
         *  next-sync and mid-duration attempts cover those files. */
        private fun decodeVideoFrame(bytes: ByteArray, targetWidth: Int): Drawable? {
            val retriever = android.media.MediaMetadataRetriever()
            val tmp = File(appContext.cacheDir, "inline-frame-${System.nanoTime()}.mp4")
            return try {
                tmp.writeBytes(bytes)
                retriever.setDataSource(tmp.path)
                // METADATA_KEY_DURATION is in milliseconds; frame
                // grabbing below takes microseconds.
                val durationUs = (retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toLongOrNull() ?: 0L) * 1000L
                val attempts = mutableListOf(
                    0L to android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    0L to android.media.MediaMetadataRetriever.OPTION_NEXT_SYNC
                )
                if (durationUs > 0) {
                    attempts += (durationUs / 4) to
                        android.media.MediaMetadataRetriever.OPTION_NEXT_SYNC
                    attempts += (durationUs / 2) to
                        android.media.MediaMetadataRetriever.OPTION_NEXT_SYNC
                    attempts += (durationUs / 2) to
                        android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                }
                var frame: Bitmap? = null
                for ((timeUs, option) in attempts) {
                    frame = retriever.getFrameAtTime(timeUs, option)
                    if (frame != null) break
                }
                val bmp = frame ?: run {
                    CrashLog.log(
                        "InlineImage",
                        "video frame extract yielded null durationUs=$durationUs " +
                            "bytes=${bytes.size}"
                    )
                    return null
                }
                val maxW = (targetWidth.coerceAtLeast(1) * 2)
                val scaled = if (bmp.width > maxW) {
                    val h = (bmp.height.toFloat() * maxW / bmp.width)
                        .toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(bmp, maxW, h, true)
                } else {
                    bmp
                }
                BitmapDrawable(appContext.resources, scaled)
            } catch (e: Exception) {
                CrashLog.log("InlineImage", "video frame extract failed", e)
                null
            } finally {
                runCatching { retriever.release() }
                tmp.delete()
            }
        }
    }

    fun markdownHtmlDocument(bodyHtmlFragment: String, dark: Boolean): String =
        RustCore.callString(
            "markdown.document_html",
            JSONObject().put("bodyHtml", bodyHtmlFragment).put("dark", dark),
            "html"
        )
}

/** Base activity: theme application plus coroutine helpers for API calls. */
abstract class BaseActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        // Canonical AppCompat position: after super.onCreate, before
        // setContentView in subclasses.
        setTheme(Prefs.themeRes(this))
        Prefs.init(this)
        if (Prefs.keepScreenAwake(this)) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        if (Prefs.blockScreenshots(this)) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        requestedOrientation = when (Prefs.screenOrientation(this)) {
            "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    /**
     * Theme-correct action-bar colours for both modes: background from the
     * RR theme's `rrActionBarCol`, title/menu foreground chosen by
     * luminance contrast against that background. (Previously the layouts
     * hardcoded a dark background + Dark overlay, which put white menu
     * text on Material3's light popup surface in light mode.)
     * The overflow popup itself inherits the activity theme, so its text
     * follows the mode once the dark overlay is gone.
     */
    fun styleActionBar(toolbar: Toolbar) {
        val background = resolveThemeColor(toolbar, R.attr.rrActionBarCol, Color.rgb(34, 34, 34))
        val foreground = contrastColor(background)
        toolbar.setBackgroundColor(background)
        toolbar.setTitleTextColor(foreground)
        toolbar.setSubtitleTextColor(foreground)
        toolbar.post { tintToolbarIcons(toolbar, foreground) }
        tintToolbarIcons(toolbar, foreground)
    }

    private fun tintToolbarIcons(toolbar: Toolbar, color: Int) {
        toolbar.overflowIcon?.let { icon ->
            DrawableCompat.wrap(icon).mutate().setTint(color)
        }
        toolbar.navigationIcon?.let { icon ->
            DrawableCompat.wrap(icon).mutate().setTint(color)
        }
    }

    private fun resolveThemeColor(view: View, attrRes: Int, fallback: Int): Int {
        val typed = view.context.obtainStyledAttributes(intArrayOf(attrRes))
        val color = typed.getColor(0, fallback)
        typed.recycle()
        return color
    }

    private fun contrastColor(background: Int): Int =
        RustCore.contrastColorArgb(background.toLong() and 0xFFFFFFFFL)

    /** Runs [block] on IO, then [ui] on the main thread. Errors go to [onError]. */
    fun <T> apiCall(
        block: suspend () -> T,
        ui: (T) -> Unit,
        onError: ((Exception) -> Unit)? = null,
        onFinally: (() -> Unit)? = null
    ) {
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { block() }
                ui(result)
            } catch (e: Exception) {
                (onError ?: { UiHelpers.showError(this@BaseActivity, "Error", it.message ?: "Unknown error") })(e)
            } finally {
                onFinally?.invoke()
            }
        }
    }
}
