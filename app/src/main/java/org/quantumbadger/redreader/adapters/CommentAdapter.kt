package org.quantumbadger.redreader.adapters

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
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
        fun onAuthorClick(author: String)
        fun onMoreClick(more: RustMore, position: Int)
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_COMMENT = 1
        private const val TYPE_MORE = 2
    }

    var headerPost: RustPost? = null
    var postAuthor: String = ""

    /** Full flattened rows (RustComment | RustMore), in tree order. */
    var allRows: MutableList<Any> = mutableListOf()

    private var visibleRows: List<Any> = emptyList()

    init {
        rebuild()
    }

    fun setRows(rows: List<Any>, header: RustPost?) {
        headerPost = header
        postAuthor = header?.author ?: ""
        allRows = rows.toMutableList()
        rebuild()
        notifyDataSetChanged()
    }

    fun prependRows(rows: List<Any>) {
        allRows.addAll(0, rows)
        rebuild()
        notifyDataSetChanged()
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
        comment.collapsed = !comment.collapsed
        rebuild()
        notifyDataSetChanged()
    }

    fun rowAt(position: Int): Any? {
        val dataIndex = position - if (headerPost != null) 1 else 0
        return visibleRows.getOrNull(dataIndex)
    }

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
            UiHelpers.setBodyText(context, holder.selftext, post.selftext)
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
            if (post.likes == "up") Color.parseColor("#FF4500") else holder.score.currentTextColor
        )
        holder.voteDown.setTextColor(
            if (post.likes == "down") Color.parseColor("#7193FF") else holder.score.currentTextColor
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
        val indentPx = (comment.depth * 14 * context.resources.displayMetrics.density).toInt()
        holder.indent.layoutParams.width = indentPx
        holder.indent.requestLayout()

        val headerText = buildString {
            append(comment.author)
            if (comment.author == postAuthor && postAuthor.isNotEmpty()) append(" (OP)")
            if (comment.authorFlairText.isNotEmpty()) append(" • ").append(comment.authorFlairText)
            append(" • ").append(UiHelpers.scoreText(comment.score))
            append(" • ").append(UiHelpers.timeAgoShort(comment.createdUtc))
            if (comment.editedUtc > 0) append(" • edited")
            if (comment.stickied) append(" • sticky")
            if (comment.distinguished.isNotEmpty()) append(" • ").append(comment.distinguished)
            if (comment.newMsg) append(" • new")
            if (comment.collapsed) append(" • collapsed")
        }
        holder.header.text = headerText
        holder.header.setTextColor(
            if (comment.newMsg) Color.parseColor("#99DD99") else holder.header.currentTextColor
        )

        if (comment.collapsed) {
            holder.body.text = when {
                comment.collapsedReason == "BLOCKED_AUTHOR" -> "[blocked author]"
                comment.body.isEmpty() -> "[deleted]"
                else -> "[collapsed]"
            }
            holder.body.setTextColor(Color.GRAY)
        } else if (comment.collapsedReason == "BLOCKED_AUTHOR") {
            holder.body.text = "[comment from blocked author]"
            holder.body.setTextColor(Color.GRAY)
        } else {
            UiHelpers.setBodyText(context, holder.body, comment.body)
            val typed = context.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
            val primary = typed.getColor(0, Color.WHITE)
            typed.recycle()
            holder.body.setTextColor(primary)
        }

        holder.header.setOnClickListener { toggleCollapse(comment) }
        holder.root.setOnLongClickListener {
            callbacks.onCommentMenu(comment, holder.root)
            true
        }
        holder.header.setOnLongClickListener {
            callbacks.onCommentMenu(comment, holder.header)
            true
        }
    }

    private fun bindMore(holder: MoreHolder, more: RustMore, position: Int) {
        val context = holder.itemView.context
        val indentPx = (more.depth * 14 * context.resources.displayMetrics.density).toInt()
        holder.indent.layoutParams.width = indentPx
        holder.indent.requestLayout()
        holder.header.text = "Load more comments"
        holder.header.setTextColor(Color.parseColor("#99CCFF"))
        holder.body.text = "(${more.count} more)"
        holder.body.setTextColor(Color.parseColor("#99CCFF"))
        holder.root.setOnClickListener { callbacks.onMoreClick(more, position) }
    }

}
