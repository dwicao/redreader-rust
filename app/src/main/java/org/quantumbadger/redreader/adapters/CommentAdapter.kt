package org.quantumbadger.redreader.adapters

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import org.json.JSONArray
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
        fun onCollapseThread(comment: RustComment)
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
    // Wired preference snapshot (blocked/filter/appearance) for rebuild+bind.
    private var blockedUsers: Set<String> = emptySet()
    private var hideBlockedUsers = true
    private var highlightOwn = true
    private var indentEnabled = true
    private var indentColorful = true
    private var lineSpacing = 1f
    private var minCommentHeightDp = 0
    private var collapseBots = false
    private var collapseStickyMode = "only_bots"
    private var collapseReaction = false
    private var reactionDomains: List<String> = emptyList()
    private var hideFew = false
    private var commentMinScore = -4
    private var commentTapAction = "collapse"
    private var commentLongClickAction = "action_menu"
    private var headerItems: List<String>? = null

    /** Comments the user expanded/collapsed by hand (auto-collapse respects these). */
    private val manualToggles = mutableSetOf<String>()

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
        val newBlocked = Prefs.blockedUsers()
        val newHideBlocked = Prefs.hideCommentsFromBlockedUsers(context)
        val newHighlightOwn = Prefs.highlightOwnUsername(context)
        val newIndent = Prefs.indentLinesEnabled(context)
        val newColorful = Prefs.indentLinesColorful(context)
        val newSpacing = Prefs.lineSpacing(context)
        val newMinHeight = Prefs.minCommentHeightDp(context)
        val newCollapseBots = Prefs.collapseBotComments(context)
        val newStickyMode = Prefs.collapseStickyMode(context)
        val newCollapseReaction = Prefs.collapseReactionGifs(context)
        val newReactionDomains = Prefs.reactionGifDomains(context)
        val newHideFew = Prefs.hideFewComments(context)
        val newMinScore = Prefs.commentMinScore(context)
        val newTapAction = Prefs.commentTapAction(context)
        val newLongClickAction = Prefs.commentLongClickAction(context)
        val newHeaderItems = Prefs.commentHeaderItems(context)
        val changed = prefsReady && (newHeaderTitle != headerTitleScale || newHeaderSub != headerSubScale ||
            newBody != bodyScale || newLinks != linksScale || newCommentHeader != commentHeaderScale ||
            newPrimary != primaryColor || newSecondary != secondaryColor ||
            newAccent != accentColor || newNewMsg != newMsgColor ||
            newBlocked != blockedUsers || newHideBlocked != hideBlockedUsers ||
            newHighlightOwn != highlightOwn || newIndent != indentEnabled ||
            newColorful != indentColorful || newSpacing != lineSpacing ||
            newMinHeight != minCommentHeightDp || newCollapseBots != collapseBots ||
            newStickyMode != collapseStickyMode || newCollapseReaction != collapseReaction ||
            newReactionDomains != reactionDomains || newHideFew != hideFew ||
            newMinScore != commentMinScore || newTapAction != commentTapAction ||
            newLongClickAction != commentLongClickAction || newHeaderItems != headerItems)
        headerTitleScale = newHeaderTitle
        headerSubScale = newHeaderSub
        bodyScale = newBody
        linksScale = newLinks
        commentHeaderScale = newCommentHeader
        primaryColor = newPrimary
        secondaryColor = newSecondary
        accentColor = newAccent
        newMsgColor = newNewMsg
        blockedUsers = newBlocked
        hideBlockedUsers = newHideBlocked
        highlightOwn = newHighlightOwn
        indentEnabled = newIndent
        indentColorful = newColorful
        lineSpacing = newSpacing
        minCommentHeightDp = newMinHeight
        collapseBots = newCollapseBots
        collapseStickyMode = newStickyMode
        collapseReaction = newCollapseReaction
        reactionDomains = newReactionDomains
        hideFew = newHideFew
        commentMinScore = newMinScore
        commentTapAction = newTapAction
        commentLongClickAction = newLongClickAction
        headerItems = newHeaderItems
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

    /** Bodies recovered from public archives for removed/deleted
     *  comments, keyed by comment name (t1_...). Wins over the live
     *  API body ("[removed]"/"[deleted]") at bind time. */
    private val recoveredBodies = mutableMapOf<String, String>()

    fun recoveredBody(name: String): String? = recoveredBodies[name]

    /** Install an archived [body] for [comment]: evict its stale HTML
     *  cache entry, uncollapse it (and reveal its children), rebind. */
    fun applyRecoveredBody(comment: RustComment, body: String) {
        recoveredBodies[comment.name] = body
        bodyHtmlCache.remove(comment.name)
        if (comment.collapsed) comment.collapsed = false
        rebuild()
        notifyDataSetChanged()
    }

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

    /**
     * Recomputes visible rows in the Rust core (`comments.visible_rows`):
     * descendants of collapsed comments and of blocked authors are hidden,
     * and preference-driven auto-collapse (bots/sticky/reaction GIFs/
     * low score) applies unless the user toggled a comment manually.
     * The reaction-GIF domain check stays here because it scans the body
     * text this adapter already owns; only the outcome crosses JNI.
     */
    fun rebuild() {
        if (allRows.isEmpty()) {
            visibleRows = emptyList()
            return
        }
        val rows = JSONArray()
        for (row in allRows) {
            when (row) {
                is RustComment -> {
                    val reactionHit = collapseReaction && reactionDomains.any { domain ->
                        domain.isNotEmpty() && domain in row.body.lowercase()
                    }
                    rows.put(
                        JSONObject()
                            .put("name", row.name)
                            .put("depth", row.depth)
                            .put("author", row.author)
                            .put("collapsed", row.collapsed)
                            .put("stickied", row.stickied)
                            .put("score", row.score)
                            .put("reactionHit", reactionHit)
                            .put("isMore", false)
                    )
                }
                is RustMore -> rows.put(
                    JSONObject()
                        .put("name", row.name)
                        .put("depth", row.depth)
                        .put("author", "")
                        .put("collapsed", false)
                        .put("stickied", false)
                        .put("score", 0)
                        .put("reactionHit", false)
                        .put("isMore", true)
                )
                else -> rows.put(
                    JSONObject()
                        .put("name", "")
                        .put("depth", 0)
                        .put("author", "")
                        .put("collapsed", false)
                        .put("stickied", false)
                        .put("score", 0)
                        .put("reactionHit", false)
                        .put("isMore", true)
                )
            }
        }
        val out = runCatching {
            RustCore.call(
                "comments.visible_rows",
                JSONObject()
                    .put("rows", rows)
                    .put("manual", JSONArray(manualToggles.toList()))
                    .put("blocked", JSONArray(blockedUsers.toList()))
                    .put("hideBlocked", hideBlockedUsers)
                    .put("collapseBots", collapseBots)
                    .put("stickyMode", collapseStickyMode)
                    .put("collapseReaction", collapseReaction)
                    .put("hideFew", hideFew)
                    .put("minScore", commentMinScore.toLong())
            )
        }.getOrNull()
        if (out == null) {
            // Rust core unavailable: show everything rather than nothing.
            visibleRows = allRows.toList()
            return
        }
        val auto = out.optJSONArray("autoCollapsed")
        if (auto != null && auto.length() > 0) {
            val names = mutableSetOf<String>()
            for (i in 0 until auto.length()) names.add(auto.optString(i))
            for (row in allRows) {
                if (row is RustComment && row.name in names) row.collapsed = true
            }
        }
        val visible = out.optJSONArray("visible")
        visibleRows = if (visible == null) {
            allRows.toList()
        } else {
            List(visible.length()) { allRows[visible.optInt(it)] }
        }
    }

    fun toggleCollapse(comment: RustComment) {
        val oldVisible = visibleRows
        val hadHeader = headerPost != null
        manualToggles.add(comment.name)
        comment.collapsed = !comment.collapsed
        rebuild()
        val changedIndex = visibleRows.indexOfFirst { it === comment }
        notifyRowsChanged(oldVisible, hadHeader, false, changedIndex)
    }

    /** Collapse the comment and every descendant (menu action). */
    fun collapseThread(comment: RustComment) {
        val oldVisible = visibleRows
        val hadHeader = headerPost != null
        var collapsing = false
        for (row in allRows) {
            val c = row as? RustComment ?: continue
            if (c === comment) {
                collapsing = true
                manualToggles.add(c.name)
                c.collapsed = true
                continue
            }
            if (collapsing && c.depth > comment.depth) {
                manualToggles.add(c.name)
                c.collapsed = true
            } else if (c.depth <= comment.depth) {
                collapsing = false
            }
        }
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
        holder.meta.text = if (headerItems == null) {
            buildString {
                append("u/").append(post.author)
                append(" • r/").append(post.subreddit)
                append(" • ").append(UiHelpers.timeAgoShort(post.createdUtc))
                append(" • ").append(UiHelpers.scoreText(post.score)).append(" points")
                if (post.linkFlairText.isNotEmpty()) append(" • ").append(post.linkFlairText)
                if (post.over18) append(" • NSFW")
                if (post.spoiler) append(" • spoiler")
                if (post.archived) append(" • archived")
            }
        } else {
            val items = headerItems!!
            val parts = mutableListOf<String>()
            if ("author" in items && post.author.isNotEmpty()) parts.add("u/${post.author}")
            if ("subreddit" in items && post.subreddit.isNotEmpty()) parts.add("r/${post.subreddit}")
            if ("age" in items) parts.add(UiHelpers.timeAgoShort(post.createdUtc))
            if ("score" in items) parts.add("${UiHelpers.scoreText(post.score)} points")
            if ("flair" in items && post.linkFlairText.isNotEmpty()) parts.add(post.linkFlairText)
            if (post.over18) parts.add("NSFW")
            if (post.spoiler) parts.add("spoiler")
            if (post.archived) parts.add("archived")
            parts.joinToString(" • ")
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
        holder.body.setLineSpacing(0f, lineSpacing)
        holder.itemView.minimumHeight =
            if (minCommentHeightDp > 0) {
                (minCommentHeightDp * context.resources.displayMetrics.density).toInt()
            } else {
                0
            }
        applyIndent(holder.indent, comment.depth, context)

        val headerArgs = JSONObject()
            .put("author", comment.author)
            .put("postAuthor", postAuthor)
            .put("authorFlairText", comment.authorFlairText)
            .put("scoreText", UiHelpers.scoreText(comment.score))
            .put("timeAgo", UiHelpers.timeAgoShort(comment.createdUtc))
            .put("edited", comment.editedUtc > 0)
            .put("stickied", comment.stickied)
            .put("distinguished", comment.distinguished)
            .put("newMsg", comment.newMsg)
            .put("subreddit", comment.subreddit)
            .put("collapsed", comment.collapsed)
        headerItems?.let { headerArgs.put("headerItems", org.json.JSONArray(it)) }
        val headerText = RustCore.callString("format.comment_header", headerArgs, "text")
        holder.header.text = headerText
        val ownHighlighted = highlightOwn && Prefs.username != null &&
            comment.author == Prefs.username
        holder.header.setTextColor(
            when {
                comment.newMsg -> newMsgColor
                ownHighlighted -> accentColor
                else -> holder.header.currentTextColor
            }
        )

        val locallyBlocked = comment.author in blockedUsers
        val effectiveBody = recoveredBodies[comment.name] ?: comment.body
        if (comment.collapsed) {
            holder.body.text = when {
                comment.collapsedReason == "BLOCKED_AUTHOR" || locallyBlocked -> "[blocked author]"
                effectiveBody.isEmpty() -> "[deleted]"
                else -> "[collapsed]"
            }
            holder.body.setTextColor(secondaryColor)
        } else if (comment.collapsedReason == "BLOCKED_AUTHOR" || locallyBlocked) {
            holder.body.text = "[comment from blocked author]"
            holder.body.setTextColor(secondaryColor)
        } else {
            UiHelpers.setBodyHtml(
                context, holder.body, bodyHtml(comment.name, effectiveBody)
            )
            holder.body.setTextColor(primaryColor)
        }

        val tapCollapses = commentTapAction != "nothing"
        holder.header.setOnClickListener {
            if (tapCollapses) toggleCollapse(comment)
        }
        // Tapping the comment text itself also collapses/expands (link
        // and inline-image spans still consume their own taps first).
        holder.body.setOnClickListener {
            if (tapCollapses) toggleCollapse(comment)
        }
        // Body text also opens the menu on long-press: with
        // LinkMovementMethod the TextView consumes touches, so the
        // root listener alone never fired over the comment text.
        holder.body.setOnLongClickListener {
            if (commentLongClickAction != "nothing") {
                callbacks.onCommentMenu(comment, holder.body)
            }
            true
        }
        holder.root.setOnLongClickListener {
            if (commentLongClickAction != "nothing") {
                callbacks.onCommentMenu(comment, holder.root)
            }
            true
        }
        holder.header.setOnLongClickListener {
            if (commentLongClickAction != "nothing") {
                callbacks.onCommentMenu(comment, holder.header)
            }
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
                    if (url != null && commentLongClickAction != "nothing") {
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
            if (depth > 0 && indentEnabled) {
                DepthLinesDrawable(depth, stepPx.toFloat(), indentColorful, secondaryColor)
            } else {
                null
            }
        indent.requestLayout()
    }
}

/**
 * One thin vertical line per nesting level, centered in its 12dp step,
 * colors cycling through a fixed palette so levels are distinguishable.
 */
private class DepthLinesDrawable(
    private val depth: Int,
    private val stepPx: Float,
    private val colorful: Boolean = true,
    private val singleColor: Int = Color.GRAY
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        if (depth <= 0) return
        val lineWidth = (stepPx * 0.18f).coerceAtLeast(1f)
        val height = bounds.height().toFloat()
        for (level in 0 until depth) {
            paint.color = if (colorful) PALETTE[level % PALETTE.size] else singleColor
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
