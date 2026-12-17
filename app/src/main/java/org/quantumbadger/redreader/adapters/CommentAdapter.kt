package org.quantumbadger.redreader.adapters

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import org.json.JSONObject
import org.quantumbadger.redreader.RustCore
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RustComment
import org.quantumbadger.redreader.RustMore
import org.quantumbadger.redreader.RustPost
import org.quantumbadger.redreader.UiHelpers

class CommentAdapter(private val callbacks: Callbacks) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    interface Callbacks {
        fun onHeaderVote(post: RustPost, dir: Int)
        fun onHeaderReply(post: RustPost)
        fun onHeaderLink(post: RustPost)
        fun onHeaderImage(post: RustPost)
        fun onCommentMenu(comment: RustComment, anchor: View)
        fun onCommentMediaMenu(url: String, anchor: View)
        fun onAuthorClick(author: String)
        fun onMoreClick(more: RustMore, position: Int)
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_COMMENT = 1
        private const val TYPE_MORE = 2

        /** Vote / new-message colours as ARGB ints (parsed once, not per bind). */
        val COLOR_UP: Int = 0xFFFF4500.toInt()
        val COLOR_DOWN: Int = 0xFF7193FF.toInt()
        val COLOR_NEW_DAY: Int = 0xFF2E7D32.toInt()
        val COLOR_NEW_NIGHT: Int = 0xFF99DD99.toInt()

        /**
         * Identity diff between two visible-row lists.
         * Returns intArrayOf(prefix, removedMiddle, insertedMiddle):
         * rows before `prefix` and after the middle keep their positions.
         */
        fun diffRange(old: List<Any>, new: List<Any>): IntArray {
            var prefix = 0
            val minSize = minOf(old.size, new.size)
            while (prefix < minSize && old[prefix] === new[prefix]) prefix++
            var suffix = 0
            while (suffix < old.size - prefix && suffix < new.size - prefix &&
                old[old.size - 1 - suffix] === new[new.size - 1 - suffix]
            ) suffix++
            return intArrayOf(prefix, old.size - prefix - suffix, new.size - prefix - suffix)
        }
    }

    // --- Prefs/theme snapshot (perf phase 2) --------------------------------
    private var prefsReady = false
    private var headerTitleScale = 1f
    private var headerSubScale = 1f
    private var bodyScale = 1f
    private var linksScale = 1f
    private var commentHeaderScale = 1f
    private var primaryColor = Color.WHITE
    private var secondaryColor = Color.GRAY
    private var accentColor = Color.BLUE
    private var newMsgColor = COLOR_NEW_DAY

    /** Re-read prefs/theme; returns true when a value actually changed. */
    fun refreshPrefs(context: Context): Boolean {
        val newPrimary = UiHelpers.resolveThemeColor(context, android.R.attr.textColorPrimary)
        val night = (context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val newHeaderTitle = Prefs.fontScaleFor(context, R.string.pref_appearance_fontscale_post_header_titles_key)
        val newHeaderSub = Prefs.fontScaleFor(context, R.string.pref_appearance_fontscale_post_header_subtitles_key)
        val newBody = Prefs.fontScaleFor(context, R.string.pref_appearance_fontscale_bodytext_key)
        val newLinks = Prefs.fontScaleFor(context, R.string.pref_appearance_fontscale_linkbuttons_key)
        val newCommentHeader = Prefs.fontScaleFor(context, R.string.pref_appearance_fontscale_comment_headers_key)
        val newSecondary = UiHelpers.resolveThemeColor(context, android.R.attr.textColorSecondary)
        val newAccent = UiHelpers.resolveThemeColor(context, androidx.appcompat.R.attr.colorAccent)
        val newNewMsg = if (night) COLOR_NEW_NIGHT else COLOR_NEW_DAY
        val changed = prefsReady && (newHeaderTitle != headerTitleScale || newHeaderSub != headerSubScale ||
            newBody != bodyScale || newLinks != linksScale || newCommentHeader != commentHeaderScale ||
            newPrimary != primaryColor || newSecondary != secondaryColor ||
            newAccent != accentColor || newNewMsg != newMsgColor)
        headerTitleScale = newHeaderTitle
        headerSubScale = newHeaderSub
        bodyScale = newBody
        linksScale = newLinks
        commentHeaderScale = newCommentHeader
        primaryColor = newPrimary
        secondaryColor = newSecondary
        accentColor = newAccent
        newMsgColor = newNewMsg
        prefsReady = true
        return changed
    }

    private fun ensurePrefs(context: Context) {
        if (!prefsReady) refreshPrefs(context)
    }

    /** Targeted range notifications from an identity diff (replaces
     *  blanket notifyDataSetChanged, which forced a full rebind/flicker). */
    private fun notifyRowsChanged(
        oldVisible: List<Any>,
        hadHeader: Boolean,
        headerChanged: Boolean,
        changedDataIndex: Int = -1
    ) {
        val hasHeader = headerPost != null
        if (hasHeader != hadHeader) {
            notifyDataSetChanged()
            return
        }
        val offset = if (hasHeader) 1 else 0
        if (headerChanged && hasHeader) notifyItemChanged(0)
        val (prefix, removed, inserted) = diffRange(oldVisible, visibleRows)
        if (removed > 0) notifyItemRangeRemoved(offset + prefix, removed)
        if (inserted > 0) notifyItemRangeInserted(offset + prefix, inserted)
        if (changedDataIndex >= 0) notifyItemChanged(offset + changedDataIndex)
    }

    var headerPost: RustPost? = null
    var postAuthor: String = ""

    /** Full flattened rows (RustComment | RustMore), in tree order. */
    var allRows: MutableList<Any> = mutableListOf()

    // Rendered-HTML cache per comment (perf phase 3): scrolling rebinds
    // skip the markdown JNI conversion; bounded LRU, main-thread only.
    private val bodyHtmlCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean =
            size > 256
    }

    private fun bodyHtml(key: String, markdown: String): String =
        bodyHtmlCache[key] ?: UiHelpers.markdownHtml(markdown).also { bodyHtmlCache[key] = it }

    private var visibleRows: List<Any> = emptyList()

    init {
        rebuild()
    }

    fun setRows(rows: List<Any>, header: RustPost?) {
        val oldVisible = visibleRows
        val hadHeader = headerPost != null
        val headerChanged = hadHeader && header !== headerPost
        headerPost = header
        postAuthor = header?.author ?: ""
        allRows = rows.toMutableList()
        rebuild()
        notifyRowsChanged(oldVisible, hadHeader, headerChanged)
    }

    fun prependRows(rows: List<Any>) {
        val oldVisible = visibleRows
        val hadHeader = headerPost != null
        allRows.addAll(0, rows)
        rebuild()
        notifyRowsChanged(oldVisible, hadHeader, false)
    }

    /** Recomputes visible rows, hiding descendants of collapsed comments. */
    fun rebuild() {
        val result = mutableListOf<Any>()
        var skipDepth = -1
        for (row in allRows) {
            when (row) {
                is RustComment -> {
                    if (skipDepth >= 0 && row.depth > skipDepth) continue
                    skipDepth = -1
                    result.add(row)
                    if (row.collapsed) skipDepth = row.depth
                }
                is RustMore -> {
                    if (skipDepth >= 0 && row.depth > skipDepth) continue
                    result.add(row)
                }
            }
        }
        visibleRows = result
    }

    fun toggleCollapse(comment: RustComment) {
        val oldVisible = visibleRows
        val hadHeader = headerPost != null
        comment.collapsed = !comment.collapsed
        rebuild()
        val changedIndex = visibleRows.indexOfFirst { it === comment }
        notifyRowsChanged(oldVisible, hadHeader, false, changedIndex)
    }

    fun rowAt(position: Int): Any? {
        val dataIndex = position - if (headerPost != null) 1 else 0
        return visibleRows.getOrNull(dataIndex)
    }

    /** Depth per visible row (-1 for More rows); drives main-comment jumps. */
    fun visibleDepths(): List<Int> =
        visibleRows.map { if (it is RustComment) it.depth else -1 }

    override fun getItemViewType(position: Int): Int {
        if (position == 0 && headerPost != null) return TYPE_HEADER
        val dataIndex = position - if (headerPost != null) 1 else 0
        return when (visibleRows.getOrNull(dataIndex)) {
            is RustMore -> TYPE_MORE
            else -> TYPE_COMMENT
        }
    }

    override fun getItemCount(): Int =
        visibleRows.size + if (headerPost != null) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(
                inflater.inflate(R.layout.item_comment_header, parent, false)
            )
            TYPE_MORE -> MoreHolder(inflater.inflate(R.layout.item_comment, parent, false))
            else -> CommentHolder(inflater.inflate(R.layout.item_comment, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is HeaderHolder -> bindHeader(holder, headerPost ?: return)
            is MoreHolder -> {
                val more = rowAt(position) as? RustMore ?: return
                bindMore(holder, more, position)
            }
            is CommentHolder -> {
                val comment = rowAt(position) as? RustComment ?: return
                bindComment(holder, comment)
            }
        }
    }

    private inner class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.header_title)
        val meta: TextView = view.findViewById(R.id.header_meta)
        val selftext: TextView = view.findViewById(R.id.header_selftext)
        val linkButton: Button = view.findViewById(R.id.header_link_button)
        val imageButton: Button = view.findViewById(R.id.header_image_button)
        val voteUp: TextView = view.findViewById(R.id.header_vote_up)
        val voteDown: TextView = view.findViewById(R.id.header_vote_down)
        val score: TextView = view.findViewById(R.id.header_score)
        val reply: TextView = view.findViewById(R.id.header_reply)
    }

    private inner class CommentHolder(view: View) : RecyclerView.ViewHolder(view) {
        val root: View = view.findViewById(R.id.comment_root)
        val indent: View = view.findViewById(R.id.indent)
        val header: TextView = view.findViewById(R.id.header)
        val body: TextView = view.findViewById(R.id.body)
    }

    private inner class MoreHolder(view: View) : RecyclerView.ViewHolder(view) {
        val root: View = view.findViewById(R.id.comment_root)
        val indent: View = view.findViewById(R.id.indent)
        val header: TextView = view.findViewById(R.id.header)
        val body: TextView = view.findViewById(R.id.body)
    }

    private fun bindHeader(holder: HeaderHolder, post: RustPost) {
        val context = holder.itemView.context
        ensurePrefs(context)
        // Font-scale settings (Settings -> Fonts) from the snapshot.
        holder.title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f * headerTitleScale)
        holder.meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * headerSubScale)
        holder.selftext.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * bodyScale)
        val linkScale = linksScale
        holder.linkButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * linkScale)
        holder.imageButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * linkScale)
        holder.voteUp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f * linkScale)
        holder.voteDown.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f * linkScale)
        holder.score.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * linkScale)
        holder.reply.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * linkScale)
        holder.title.text = post.title
        holder.meta.text = buildString {
            append("u/").append(post.author)
            append(" • r/").append(post.subreddit)
            append(" • ").append(UiHelpers.timeAgoShort(post.createdUtc))
            append(" • ").append(UiHelpers.scoreText(post.score)).append(" points")
            if (post.linkFlairText.isNotEmpty()) append(" • ").append(post.linkFlairText)
            if (post.over18) append(" • NSFW")
            if (post.spoiler) append(" • spoiler")
            if (post.archived) append(" • archived")
        }
        if (post.selftext.isNotEmpty()) {
            holder.selftext.visibility = View.VISIBLE
            UiHelpers.setBodyHtml(
                context, holder.selftext, bodyHtml("post:" + post.name, post.selftext)
            )
        } else {
            holder.selftext.visibility = View.GONE
        }
        val isLink = !post.isSelf && post.findUrl.isNotEmpty()
        holder.linkButton.visibility = if (isLink) View.VISIBLE else View.GONE
        holder.linkButton.text = "Open link: ${post.domain}"
        holder.linkButton.setOnClickListener { callbacks.onHeaderLink(post) }

        val imageUrl = post.displayImageUrl
        val showImageButton = !post.isSelf && imageUrl.isNotEmpty() &&
            (post.isGallery || post.isVideo ||
                post.postHint == "image" || post.mediaVideoUrl.isNotEmpty())
        holder.imageButton.visibility = if (showImageButton) View.VISIBLE else View.GONE
        holder.imageButton.text = when {
            post.isGallery -> "View gallery (${post.galleryItems.size} images)"
            post.isVideo || post.mediaVideoUrl.isNotEmpty() -> "Watch video"
            else -> "View image"
        }
        holder.imageButton.setOnClickListener { callbacks.onHeaderImage(post) }

        holder.voteUp.setTextColor(
            if (post.likes == "up") COLOR_UP else holder.score.currentTextColor
        )
        holder.voteDown.setTextColor(
            if (post.likes == "down") COLOR_DOWN else holder.score.currentTextColor
        )
        holder.score.text = UiHelpers.scoreText(post.score)
        holder.voteUp.setOnClickListener { callbacks.onHeaderVote(post, if (post.likes == "up") 0 else 1) }
        holder.voteDown.setOnClickListener { callbacks.onHeaderVote(post, if (post.likes == "down") 0 else -1) }
        holder.reply.setOnClickListener { callbacks.onHeaderReply(post) }
        if (post.isGallery) {
            holder.itemView.setOnClickListener { callbacks.onHeaderImage(post) }
        }
    }

    private fun bindComment(holder: CommentHolder, comment: RustComment) {
        val context = holder.itemView.context
        ensurePrefs(context)
        holder.header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * commentHeaderScale)
        holder.body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * bodyScale)
        applyIndent(holder.indent, comment.depth, context)

        val headerText = RustCore.callString(
            "format.comment_header",
            JSONObject()
                .put("author", comment.author)
                .put("postAuthor", postAuthor)
                .put("authorFlairText", comment.authorFlairText)
                .put("scoreText", UiHelpers.scoreText(comment.score))
                .put("timeAgo", UiHelpers.timeAgoShort(comment.createdUtc))
                .put("edited", comment.editedUtc > 0)
                .put("stickied", comment.stickied)
                .put("distinguished", comment.distinguished)
                .put("newMsg", comment.newMsg)
                .put("collapsed", comment.collapsed),
            "text"
        )
        holder.header.text = headerText
        holder.header.setTextColor(
            if (comment.newMsg) newMsgColor else holder.header.currentTextColor
        )

        if (comment.collapsed) {
            holder.body.text = when {
                comment.collapsedReason == "BLOCKED_AUTHOR" -> "[blocked author]"
                comment.body.isEmpty() -> "[deleted]"
                else -> "[collapsed]"
            }
            holder.body.setTextColor(secondaryColor)
        } else if (comment.collapsedReason == "BLOCKED_AUTHOR") {
            holder.body.text = "[comment from blocked author]"
            holder.body.setTextColor(secondaryColor)
        } else {
            UiHelpers.setBodyHtml(
                context, holder.body, bodyHtml(comment.name, comment.body)
            )
            holder.body.setTextColor(primaryColor)
        }

        holder.header.setOnClickListener { toggleCollapse(comment) }
        // Tapping the comment text itself also collapses/expands (link
        // and inline-image spans still consume their own taps first).
        holder.body.setOnClickListener { toggleCollapse(comment) }
        // Body text also opens the menu on long-press: with
        // LinkMovementMethod the TextView consumes touches, so the
        // root listener alone never fired over the comment text.
        holder.body.setOnLongClickListener {
            callbacks.onCommentMenu(comment, holder.body)
            true
        }
        holder.root.setOnLongClickListener {
            callbacks.onCommentMenu(comment, holder.root)
            true
        }
        holder.header.setOnLongClickListener {
            callbacks.onCommentMenu(comment, holder.header)
            true
        }
        // Long-press exactly on an inline image/GIF offers saving that
        // media. The plain long-click listener above does not carry the
        // touch coordinates, so detect the press position here; anywhere
        // else the touch stream falls through untouched (taps, links,
        // collapse and scrolling behave as before, and the long-click
        // listener shows the comment menu).
        var mediaMenuShown = false
        val detector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onLongPress(e: MotionEvent) {
                    val url = inlineMediaUrlAt(holder.body, e)
                    if (url != null) {
                        mediaMenuShown = true
                        callbacks.onCommentMediaMenu(url, holder.body)
                    }
                }
            }
        )
        holder.body.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            val consume = mediaMenuShown
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                // Consume this final event (no tap/collapse after the
                // menu), then re-arm for the next press.
                mediaMenuShown = false
            }
            consume
        }
    }

    /** Inline-media source URL under touch [e] on [body], or null. */
    private fun inlineMediaUrlAt(body: TextView, e: MotionEvent): String? {
        val layout = body.layout ?: return null
        val text = body.text as? Spanned ?: return null
        val line = layout.getLineForVertical((e.y - body.paddingTop).toInt())
        val offset = layout.getOffsetForHorizontal(line, e.x - body.paddingLeft)
        val ranges = text.getSpans(0, text.length, ImageSpan::class.java).map { span ->
            Triple(text.getSpanStart(span), text.getSpanEnd(span), span.source ?: "")
        }
        return UiHelpers.inlineMediaUrlAtOffset(ranges, offset)
    }

    private fun bindMore(holder: MoreHolder, more: RustMore, position: Int) {
        val context = holder.itemView.context
        ensurePrefs(context)
        holder.header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * commentHeaderScale)
        holder.body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * bodyScale)
        applyIndent(holder.indent, more.depth, context)
        holder.header.text = "Load more comments"
        // Theme accent (snapshot): readable on both light and dark backgrounds.
        val accent = accentColor
        holder.header.setTextColor(accent)
        holder.body.text = "(${more.count} more)"
        holder.body.setTextColor(accent)
        holder.root.setOnClickListener { callbacks.onMoreClick(more, position) }
    }

    /** Thin color-coded guide lines instead of a solid indent block. */
    private fun applyIndent(indent: View, depth: Int, context: android.content.Context) {
        val stepPx = (12 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        indent.layoutParams.width = depth.coerceAtLeast(0) * stepPx
        indent.background =
            if (depth > 0) DepthLinesDrawable(depth, stepPx.toFloat()) else null
        indent.requestLayout()
    }
}

/**
 * One thin vertical line per nesting level, centered in its 12dp step,
 * colors cycling through a fixed palette so levels are distinguishable.
 */
private class DepthLinesDrawable(
    private val depth: Int,
    private val stepPx: Float
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        if (depth <= 0) return
        val lineWidth = (stepPx * 0.18f).coerceAtLeast(1f)
        val height = bounds.height().toFloat()
        for (level in 0 until depth) {
            paint.color = PALETTE[level % PALETTE.size]
            val cx = (level + 0.5f) * stepPx
            canvas.drawRect(cx - lineWidth / 2f, 0f, cx + lineWidth / 2f, height, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private val PALETTE = intArrayOf(
            0xFFFF4500.toInt(), // orangered
            0xFF7193FF.toInt(), // periwinkle
            0xFF46D160.toInt(), // green
            0xFFFFB000.toInt(), // amber
            0xFF9B7EDE.toInt(), // violet
            0xFF4FC3F7.toInt()  // sky
        )
    }
}
