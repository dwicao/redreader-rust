package org.quantumbadger.redreader.adapters

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.util.TypedValue
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import org.quantumbadger.redreader.ImageLoader
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RustPost
import org.quantumbadger.redreader.RustCore
import org.quantumbadger.redreader.UiHelpers

class PostAdapter(
    var posts: List<RustPost>,
    private val callbacks: Callbacks
) : RecyclerView.Adapter<PostAdapter.PostViewHolder>() {

    /** Compact (grid) rows: shorter thumbnails, no self-text preview. */
    var compact: Boolean = false

    /** Column count of the hosting list (for pre-sizing thumbnails). */
    var spanCount: Int = 1

    // --- Prefs/theme snapshot (perf phase 2) --------------------------------
    // Font scales, NSFW flag and resolved theme colours are read from
    // SharedPreferences / theme attrs ONCE per refreshPrefs() call (from
    // ListingActivity.onResume), not on every bind while scrolling.
    private var prefsReady = false
    private var showNsfwCached = false
    private var postsScale = 1f
    private var subtitlesScale = 1f
    private var bodyScale = 1f
    private var linksScale = 1f
    private var primaryColor = Color.WHITE
    private var readColor = Color.GRAY
    // Wired preference snapshot (subtitle items / thumbs / precache).
    private var subtitleItems: List<String>? = null
    private var selfPostTapAction = "collapse"
    private var showCommentsButton = true
    private var thumbsAllowed = true
    private var spoilerThumbsAllowed = false
    private var thumbRatio = 1f
    private var hiResThumbMult = 1
    private var precacheAllowed = false

    /** Re-read prefs/theme; returns true when a value actually changed. */
    fun refreshPrefs(context: Context): Boolean {
        val newPrimary = UiHelpers.resolveThemeColor(context, android.R.attr.textColorPrimary)
        val newShowNsfw = Prefs.showNsfw(context) || Prefs.thumbnailsNsfwShow(context)
        val newSubtitleItems = Prefs.subtitleItems(context)
        val newSelfPostTap = Prefs.selfPostTapAction(context)
        val newShowComments = Prefs.showCommentsButton(context)
        val newThumbsAllowed = Prefs.modeAllowsNow(context, Prefs.thumbnailsShowListMode(context))
        val newSpoilerThumbs = Prefs.thumbnailsSpoilerShow(context)
        val newThumbRatio = Prefs.thumbnailSizeRatio(context)
        val newHiResMult = if (Prefs.modeAllowsNow(context, Prefs.highResThumbnailsMode(context))) 2 else 1
        val newPrecache = Prefs.modeAllowsNow(context, Prefs.precacheImagesMode(context))
        val newPosts = Prefs.fontScaleFor(context, R.string.pref_appearance_fontscale_posts_key)
        val newSubs = Prefs.fontScaleFor(context, R.string.pref_appearance_fontscale_post_subtitles_key)
        val newBody = Prefs.fontScaleFor(context, R.string.pref_appearance_fontscale_bodytext_key)
        val newLinks = Prefs.fontScaleFor(context, R.string.pref_appearance_fontscale_linkbuttons_key)
        val newRead = UiHelpers.resolveThemeColor(context, R.attr.rrSubTextCol)
        val changed = prefsReady && (newShowNsfw != showNsfwCached || newPosts != postsScale ||
            newSubs != subtitlesScale || newBody != bodyScale || newLinks != linksScale ||
            newPrimary != primaryColor || newRead != readColor ||
            newSubtitleItems != subtitleItems || newSelfPostTap != selfPostTapAction ||
            newShowComments != showCommentsButton || newThumbsAllowed != thumbsAllowed ||
            newSpoilerThumbs != spoilerThumbsAllowed || newThumbRatio != thumbRatio ||
            newHiResMult != hiResThumbMult || newPrecache != precacheAllowed)
        showNsfwCached = newShowNsfw
        postsScale = newPosts
        subtitlesScale = newSubs
        bodyScale = newBody
        linksScale = newLinks
        primaryColor = newPrimary
        readColor = newRead
        subtitleItems = newSubtitleItems
        selfPostTapAction = newSelfPostTap
        showCommentsButton = newShowComments
        thumbsAllowed = newThumbsAllowed
        spoilerThumbsAllowed = newSpoilerThumbs
        thumbRatio = newThumbRatio
        hiResThumbMult = newHiResMult
        precacheAllowed = newPrecache
        prefsReady = true
        return changed
    }

    private fun ensurePrefs(context: Context) {
        if (!prefsReady) refreshPrefs(context)
    }

    // Comment-icon drawable cache (was getDrawable+wrap+tint per bind).
    private var cachedIcon: Drawable? = null
    private var cachedIconColor: Int = Int.MIN_VALUE
    private var cachedIconDensity: Float = 0f

    interface Callbacks {
        fun onPostClick(post: RustPost)
        fun onImageClick(post: RustPost)
        fun onCommentsClick(post: RustPost)
        fun onVote(post: RustPost, dir: Int)
        fun onPostMenu(post: RustPost, anchor: View)
        fun onAuthorClick(author: String)
        fun onSubredditClick(subreddit: String)
    }

    class PostViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val root: View = view.findViewById(R.id.post_root)
        val title: TextView = view.findViewById(R.id.title)
        val selftext: TextView = view.findViewById(R.id.selftext)
        val subtitle: TextView = view.findViewById(R.id.subtitle)
        val thumbContainer: View = view.findViewById(R.id.thumb_container)
        val thumb: ImageView = view.findViewById(R.id.thumb)
        val thumbProgress: ProgressBar = view.findViewById(R.id.thumb_progress)
        val playBadge: ImageView = view.findViewById(R.id.play_badge)
        val galleryBadge: TextView = view.findViewById(R.id.gallery_badge)
        val voteUp: TextView = view.findViewById(R.id.vote_up)
        val voteDown: TextView = view.findViewById(R.id.vote_down)
        val scoreText: TextView = view.findViewById(R.id.score_text)
        val commentsText: TextView = view.findViewById(R.id.comments_text)
        val menuBtn: TextView = view.findViewById(R.id.post_menu)
        val divider: View = view.findViewById(R.id.divider)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PostViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_post, parent, false)
        return PostViewHolder(view)
    }

    override fun getItemCount(): Int = posts.size

    override fun onBindViewHolder(holder: PostViewHolder, position: Int) {
        val post = posts[position]
        val context = holder.itemView.context
        ensurePrefs(context)
        val showNsfw = showNsfwCached

        // Font-scale settings (Settings -> Fonts) from the snapshot.
        holder.title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * postsScale)
        holder.subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * subtitlesScale)
        holder.selftext.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * bodyScale)
        val linkScale = linksScale
        holder.voteUp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * linkScale)
        holder.voteDown.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * linkScale)
        holder.scoreText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * linkScale)
        holder.commentsText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * linkScale)

        // Grid (compact) rows: zero horizontal gap — no root side padding
        // (thumbnails stay full-bleed), tight vertical padding; a thin
        // divider under every card stays as the row separator. Text views
        // get their own small inset so title/subtitle don't hug the edge.
        // List rows keep airy padding.
        val density = context.resources.displayMetrics.density
        if (compact) {
            holder.root.setPaddingRelative(
                0, (4 * density).toInt(), 0, (4 * density).toInt()
            )
            val textPad = (8 * density).toInt()
            for (tv in listOf(holder.title, holder.selftext, holder.subtitle)) {
                tv.setPaddingRelative(textPad, tv.paddingTop, textPad, tv.paddingBottom)
            }
            // No 3-dot button in grid: long-pressing the card opens the
            // same menu (root long-click below).
            holder.menuBtn.visibility = View.GONE
            holder.divider.visibility = View.VISIBLE
        } else {
            holder.menuBtn.visibility = View.VISIBLE
            holder.root.setPaddingRelative(
                (12 * density).toInt(), (10 * density).toInt(),
                (12 * density).toInt(), (10 * density).toInt()
            )
            for (tv in listOf(holder.title, holder.selftext, holder.subtitle)) {
                tv.setPaddingRelative(0, tv.paddingTop, 0, tv.paddingBottom)
            }
            holder.divider.visibility = View.VISIBLE
        }

        // Title is plain; the link flair renders in the subtitle (after
        // the subreddit name, built by the Rust core in post_row).
        holder.title.text = post.title
        holder.title.setTextColor(if (post.isRead) readColor else primaryColor)

        // Self-text preview (plain text precomputed by the Rust core at
        // parse time; legacy JNI cache only as fallback). The self-post
        // tap action setting can hide it or make tapping it collapse it.
        if (!compact && post.isSelf && post.selftext.isNotEmpty() &&
            selfPostTapAction != "nothing"
        ) {
            holder.selftext.visibility = View.VISIBLE
            holder.selftext.text = post.selftextPlain.ifEmpty { plainText(post.selftext) }
            holder.selftext.setOnClickListener {
                if (selfPostTapAction == "collapse") {
                    holder.selftext.visibility =
                        if (holder.selftext.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                }
            }
        } else {
            holder.selftext.visibility = View.GONE
            holder.selftext.setOnClickListener(null)
        }

        // Thumbnail / inline image preview: full-width at natural aspect
        // (wrap_content + adjustViewBounds in item_post.xml — no crop).
        // Source is picked by target width so it stays sharp instead of
        // upscaling Reddit's tiny thumbnail.
        val targetWidthPx = holder.thumb.width.takeIf { it > 0 }
            ?: context.resources.displayMetrics.widthPixels
        // Single bundled JNI call for everything this row needs
        // (thumb choice+height, subtitle, score/comments) — was 4-6 calls.
        val effectiveTargetPx = (targetWidthPx * hiResThumbMult).coerceAtLeast(1)
        val row = postRow(post, thumbWidthPx(holder, context), effectiveTargetPx)
        val imageUrl = row.optString("thumbUrl")
        val hideImage = !thumbsAllowed || (post.over18 && !showNsfw) ||
            (post.spoiler && !spoilerThumbsAllowed)
        if (imageUrl.isNotEmpty() && !hideImage && !post.isSelf) {
            holder.thumbContainer.visibility = View.VISIBLE
            // Fix the thumb height from known aspect BEFORE loading, so the
            // card height (and staggered span assignment) cannot change
            // when the bitmap arrives asynchronously.
            applyThumbHeight(holder, row)
            val loadDimension =
                (effectiveTargetPx * thumbRatio).toInt().coerceAtLeast(1)
            // Spinner while loading; cache hits finish synchronously and
            // failures end loading too. The tag check keeps a recycled
            // holder from toggling another row's spinner.
            holder.thumbProgress.visibility = View.GONE
            ImageLoader.load(
                context, imageUrl, holder.thumb, maxDimension = loadDimension
            ) { key, loading, _ ->
                if (holder.thumb.tag == key) {
                    holder.thumbProgress.visibility =
                        if (loading) View.VISIBLE else View.GONE
                }
            }
            // Precache the next few posts' thumbnails (Settings -> Cache).
            if (precacheAllowed) {
                for (j in 1..3) {
                    val next = posts.getOrNull(position + j) ?: break
                    val nextUrl = next.previewSource.ifEmpty { next.thumbnail }
                    if (nextUrl.isNotEmpty() && nextUrl != imageUrl) {
                        ImageLoader.preload(context, nextUrl)
                    }
                }
            }
            holder.thumb.setOnClickListener { callbacks.onImageClick(post) }
            // Play badge for video/GIF posts (GIFs arrive as mp4 variants).
            val showPlayBadge = post.isVideo || post.mediaVideoUrl.isNotEmpty() ||
                UiHelpers.isVideoFileUrl(post.findUrl) ||
                UiHelpers.isGifUrl(post.url) ||
                UiHelpers.isGifUrl(post.findUrl)
            holder.playBadge.visibility = if (showPlayBadge) View.VISIBLE else View.GONE
            // Gallery position badge [1/n] at the thumbnail's bottom-right.
            val galleryCount = post.galleryItems.count { it.url.isNotEmpty() }
            if (galleryCount > 1) {
                holder.galleryBadge.text = UiHelpers.galleryIndicator(0, galleryCount)
                holder.galleryBadge.visibility = View.VISIBLE
            } else {
                holder.galleryBadge.visibility = View.GONE
            }
        } else {
            holder.thumbContainer.visibility = View.GONE
            holder.thumbProgress.visibility = View.GONE
            holder.thumb.setImageBitmap(null)
            holder.thumb.tag = null
        }

        // Subtitle: author • subreddit • age • domain • flags (Rust-built,
        // riding along in the single post_row call above)
        holder.subtitle.text = row.optString("subtitle")
        holder.subtitle.setOnClickListener { callbacks.onAuthorClick(post.author) }

        // Vote state colours (up = orangered, down = periwinkle)
        holder.voteUp.setTextColor(
            if (post.likes == "up") COLOR_UP else holder.scoreText.currentTextColor
        )
        holder.voteDown.setTextColor(
            if (post.likes == "down") COLOR_DOWN else holder.scoreText.currentTextColor
        )
        holder.scoreText.text = row.optString("scoreText")
        // Compact affordance: [comment icon] 16.5k (actual total, compressed).
        holder.commentsText.text = row.optString("commentsText")
        holder.commentsText.visibility = if (showCommentsButton) View.VISIBLE else View.GONE
        applyCommentIcon(holder, density)

        holder.root.setOnClickListener { callbacks.onPostClick(post) }
        holder.root.setOnLongClickListener {
            callbacks.onPostMenu(post, holder.root)
            true
        }
        holder.voteUp.setOnClickListener {
            callbacks.onVote(post, if (post.likes == "up") 0 else 1)
        }
        holder.voteDown.setOnClickListener {
            callbacks.onVote(post, if (post.likes == "down") 0 else -1)
        }
        holder.commentsText.setOnClickListener { callbacks.onCommentsClick(post) }
        holder.menuBtn.setOnClickListener { callbacks.onPostMenu(post, holder.menuBtn) }
    }

    /** Speech-bubble icon before the comments label, tinted to its color. */
    private fun applyCommentIcon(holder: PostViewHolder, density: Float) {
        val color = holder.commentsText.currentTextColor
        val wrapped = cachedIcon?.takeIf {
            cachedIconColor == color && cachedIconDensity == density
        } ?: run {
            val drawable = ContextCompat.getDrawable(
                holder.itemView.context, R.drawable.ic_comment
            ) ?: return
            val tinted = DrawableCompat.wrap(drawable)
            DrawableCompat.setTint(tinted, color)
            cachedIcon = tinted
            cachedIconColor = color
            cachedIconDensity = density
            tinted
        }
        val size = (14 * density).toInt().coerceAtLeast(1)
        wrapped.setBounds(0, 0, size, size)
        holder.commentsText.setCompoundDrawablesRelative(wrapped, null, null, null)
        holder.commentsText.compoundDrawablePadding = (4 * density).toInt()
    }

    /** Pixel width available to the thumbnail in this holder (fallbacks pre-layout). */
    private fun thumbWidthPx(holder: PostViewHolder, context: android.content.Context): Int {
        val fallbackCardWidth = (context.resources.displayMetrics.widthPixels /
            spanCount.coerceAtLeast(1))
        val rootWidth = holder.root.width.takeIf { it > 0 } ?: fallbackCardWidth
        val pad = holder.root.paddingLeft + holder.root.paddingRight
        return holder.thumb.width.takeIf { it > 0 }
            ?: (rootWidth - pad).takeIf { it > 0 }
            ?: fallbackCardWidth
    }

    /**
     * The one bundled Rust call per bind: thumbnail choice (sharpest
     * sensible source for [targetWidthPx]) + deterministic height +
     * subtitle + score/comments texts. Replaces separate best_thumb,
     * thumb_height, time_ago, post_subtitle and score calls.
     */
    private fun postRow(post: RustPost, thumbWidthPx: Int, targetWidthPx: Int): JSONObject {
        val details = JSONArray()
        for (d in post.previewResolutionDetails) {
            details.put(
                JSONObject().put("url", d.url).put("width", d.width).put("height", d.height)
            )
        }
        val first = post.galleryItems.firstOrNull()
        return RustCore.call(
            "media.post_row",
            JSONObject()
                .put("isGallery", post.isGallery)
                .put("galleryUrl", first?.url ?: "")
                .put("galleryWidth", first?.width ?: 0)
                .put("galleryHeight", first?.height ?: 0)
                .put("details", details)
                .put("previewSource", post.previewSource)
                .put("thumbnail", post.thumbnail)
                .put("targetWidth", targetWidthPx)
                .put("thumbWidthPx", thumbWidthPx)
                .put("author", post.author)
                .put("subreddit", post.subreddit)
                .put("createdUtc", post.createdUtc)
                .put("nowUtc", System.currentTimeMillis() / 1000.0)
                .put("domain", post.domain)
                .put("isSelf", post.isSelf)
                .put("stickied", post.stickied)
                .put("over18", post.over18)
                .put("spoiler", post.spoiler)
                .put("archived", post.archived)
                .put("saved", post.saved)
                .put("hidden", post.hidden)
                .put("distinguished", post.distinguished)
                .put("authorFlairText", post.authorFlairText)
                .put("linkFlairText", post.linkFlairText)
                .put("score", post.score)
                .put("numComments", post.numComments.toLong())
                .put("upvoteRatio", post.upvoteRatio)
                .put("gilded", post.gilded.toLong())
                .put("crosspostParent", post.crosspostParent)
                .also { args ->
                    subtitleItems?.let { args.put("subtitleItems", JSONArray(it)) }
                }
        )
    }

    /**
     * Set a deterministic thumb height from the bundled row's source
     * aspect when known (card height then never changes when the bitmap
     * loads); otherwise fall back to wrap-content natural sizing.
     */
    private fun applyThumbHeight(holder: PostViewHolder, row: JSONObject) {
        val lp = holder.thumb.layoutParams
        holder.thumb.scaleType = ImageView.ScaleType.FIT_CENTER
        if (row.optInt("thumbWidth") > 0 && row.optInt("thumbHeight") > 0) {
            lp.height = row.optInt("height").coerceAtLeast(1)
            holder.thumb.adjustViewBounds = false
        } else {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            holder.thumb.adjustViewBounds = true
        }
        holder.thumb.layoutParams = lp
    }

    private fun plainText(markdown: String): String {
        // Cached per post id to avoid repeated JNI conversions while scrolling.
        val cached = plainTextCache[markdown.hashCode()]
        if (cached != null) return cached
        val text = RustCore.callString(
            "markdown.to_text", JSONObject().put("text", markdown), "text"
        )
        plainTextCache[markdown.hashCode()] = text
        return text
    }

    private companion object {
        /** Vote colours as ARGB ints (parsed once, not per bind). */
        val COLOR_UP: Int = 0xFFFF4500.toInt()
        val COLOR_DOWN: Int = 0xFF7193FF.toInt()

        val plainTextCache = object : LinkedHashMap<Int, String>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>): Boolean =
                size > 128
        }
    }
}
