package org.quantumbadger.redreader.adapters

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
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
        val showNsfw = Prefs.showNsfw(context)

        // Grid (compact) rows: zero horizontal gap — no side padding,
        // tight vertical padding; a thin divider under every card stays
        // as the row separator for visibility. List rows keep airy padding.
        val density = context.resources.displayMetrics.density
        if (compact) {
            holder.root.setPaddingRelative(
                0, (4 * density).toInt(), 0, (4 * density).toInt()
            )
            holder.divider.visibility = View.VISIBLE
        } else {
            holder.root.setPaddingRelative(
                (12 * density).toInt(), (10 * density).toInt(),
                (12 * density).toInt(), (10 * density).toInt()
            )
            holder.divider.visibility = View.VISIBLE
        }

        // Title with flair prefix
        val titleText = buildString {
            if (post.linkFlairText.isNotEmpty()) append("[${post.linkFlairText}] ")
            append(post.title)
        }
        holder.title.text = titleText
        if (post.isRead) {
            holder.title.setTextColor(Color.GRAY)
        } else {
            val typed = context.obtainStyledAttributes(
                intArrayOf(android.R.attr.textColorPrimary)
            )
            val primary = typed.getColor(0, Color.WHITE)
            typed.recycle()
            holder.title.setTextColor(primary)
        }

        // Self-text preview (plain text from Rust markdown conversion)
        if (!compact && post.isSelf && post.selftext.isNotEmpty()) {
            holder.selftext.visibility = View.VISIBLE
            holder.selftext.text = plainText(post.selftext)
        } else {
            holder.selftext.visibility = View.GONE
        }

        // Thumbnail / inline image preview: full-width at natural aspect
        // (wrap_content + adjustViewBounds in item_post.xml — no crop).
        // Source is picked by target width so it stays sharp instead of
        // upscaling Reddit's tiny thumbnail.
        val targetWidthPx = holder.thumb.width.takeIf { it > 0 }
            ?: context.resources.displayMetrics.widthPixels
        val imageUrl = bestImageUrl(post, targetWidthPx)
        val hideImage = post.over18 && !showNsfw || post.spoiler
        if (imageUrl.isNotEmpty() && !hideImage && !post.isSelf) {
            holder.thumbContainer.visibility = View.VISIBLE
            ImageLoader.load(context, imageUrl, holder.thumb)
            holder.thumb.setOnClickListener { callbacks.onImageClick(post) }
            // Play badge for video/GIF posts (GIFs arrive as mp4 variants).
            val showPlayBadge = post.isVideo || post.mediaVideoUrl.isNotEmpty() ||
                UiHelpers.isVideoFileUrl(post.findUrl) ||
                UiHelpers.isGifUrl(post.url) ||
                UiHelpers.isGifUrl(post.findUrl)
            holder.playBadge.visibility = if (showPlayBadge) View.VISIBLE else View.GONE
            // Gallery position badge [1/n] at the thumbnail's bottom-right.
            val galleryCount = UiHelpers.galleryUrls(post).size
            if (galleryCount > 1) {
                holder.galleryBadge.text = UiHelpers.galleryIndicator(0, galleryCount)
                holder.galleryBadge.visibility = View.VISIBLE
            } else {
                holder.galleryBadge.visibility = View.GONE
            }
        } else {
            holder.thumbContainer.visibility = View.GONE
            holder.thumb.tag = null
        }

        // Subtitle: author • subreddit • age • domain • flags
        holder.subtitle.text = buildString {
            append("u/").append(post.author)
            append(" • r/").append(post.subreddit)
            append(" • ").append(UiHelpers.timeAgoShort(post.createdUtc))
            if (post.domain.isNotEmpty() && !post.isSelf) append(" • ").append(post.domain)
            if (post.stickied) append(" • stickied")
            if (post.over18) append(" • NSFW")
            if (post.spoiler) append(" • spoiler")
            if (post.archived) append(" • archived")
            if (post.saved) append(" • saved")
            if (post.hidden) append(" • hidden")
            if (post.distinguished.isNotEmpty()) append(" • ").append(post.distinguished)
            if (post.authorFlairText.isNotEmpty()) append(" • ").append(post.authorFlairText)
        }
        holder.subtitle.setOnClickListener { callbacks.onAuthorClick(post.author) }

        // Vote state colours (up = orangered, down = periwinkle)
        holder.voteUp.setTextColor(
            if (post.likes == "up") Color.parseColor("#FF4500")
            else holder.scoreText.currentTextColor
        )
        holder.voteDown.setTextColor(
            if (post.likes == "down") Color.parseColor("#7193FF")
            else holder.scoreText.currentTextColor
        )
        holder.scoreText.text = UiHelpers.scoreText(post.score)
        holder.commentsText.text = "${UiHelpers.scoreText(post.numComments.toLong())} comments"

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

    /**
     * Sharpest sensible source for [targetWidthPx]: gallery item, else the
     * smallest preview resolution at least as wide as the target (else the
     * largest), else the full preview, else Reddit's small thumbnail.
     */
    private fun bestImageUrl(post: RustPost, targetWidthPx: Int): String {
        if (post.isGallery) return post.galleryItems.firstOrNull()?.url ?: ""
        val details = post.previewResolutionDetails
        if (details.isNotEmpty()) {
            details.firstOrNull { it.width >= targetWidthPx }?.let { return it.url }
            details.lastOrNull()?.let { return it.url }
        }
        if (post.previewSource.isNotEmpty()) return post.previewSource
        return post.thumbnail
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
        val plainTextCache = object : LinkedHashMap<Int, String>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>): Boolean =
                size > 128
        }
    }
}
