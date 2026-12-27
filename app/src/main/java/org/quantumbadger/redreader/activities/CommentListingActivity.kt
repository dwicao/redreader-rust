package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import com.google.android.material.floatingactionbutton.FloatingActionButton
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.ArchiveApi
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.LinkHandler
import org.quantumbadger.redreader.MediaSaver
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.RustComment
import org.quantumbadger.redreader.RustMore
import org.quantumbadger.redreader.RustPost
import org.quantumbadger.redreader.UiHelpers
import org.quantumbadger.redreader.recoverRemovedComment
import org.quantumbadger.redreader.adapters.CommentAdapter

/**
 * Post detail + comment thread (port of CommentListingActivity /
 * MoreCommentsListingActivity). Comments arrive pre-flattened with depths
 * from the Rust core; "load more" rows expand via `/api/morechildren`.
 */
open class CommentListingActivity : BaseActivity(), CommentAdapter.Callbacks {

    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var list: RecyclerView
    private lateinit var progress: ProgressBar
    private lateinit var emptyText: TextView

    private val adapter = CommentAdapter(this)

    private var subreddit: String? = null
    private var postId: String = ""
    private var commentId: String? = null
    private var sort: String = "best"
    private var headerPost: RustPost? = null
    private var loadingMore: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Prefs.markPostsAsReadCached = Prefs.markPostsAsRead(this)

        subreddit = intent.getStringExtra(EXTRA_SUBREDDIT)?.takeIf { it.isNotEmpty() }
        postId = intent.getStringExtra(EXTRA_POST_ID).orEmpty()
        commentId = intent.getStringExtra(EXTRA_COMMENT_ID)?.takeIf { it.isNotEmpty() }
        sort = intent.getStringExtra(EXTRA_SORT)?.takeIf { it.isNotEmpty() }
            ?: Prefs.defaultCommentSort(this)
        // The header post is populated from the comments response itself
        // (first listing), so no parcelled model needs to be passed in.

        val toolbar: Toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        styleActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = headerPost?.subreddit?.let { "r/$it" } ?: "Comments"

        swipe = findViewById(R.id.swipe)
        list = findViewById(R.id.list)
        progress = findViewById(R.id.progress)
        emptyText = findViewById(R.id.empty_text)

        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.setHasFixedSize(true)
        if (Prefs.hideToolbarOnScroll(this)) {
            UiHelpers.attachToolbarHideOnScroll(toolbar, list)
        }

        val fab: FloatingActionButton = findViewById(R.id.main_comment_fab)
        fab.visibility =
            if (Prefs.commentsFloatingToolbar(this)) View.VISIBLE else View.GONE
        fab.setOnClickListener { jumpToMainComment(forward = true) }
        fab.setOnLongClickListener {
            jumpToMainComment(forward = false)
            true
        }
        if (headerPost != null) {
            adapter.setRows(emptyList(), headerPost)
        }
        swipe.setOnRefreshListener { load(fresh = true) }
        load(fresh = false)
    }

    override fun onResume() {
        super.onResume()
        // Refresh the adapter's prefs/theme snapshot after Settings trips.
        if (adapter.refreshPrefs(this)) {
            adapter.rebuild()
            adapter.notifyDataSetChanged()
        }
    }

    /** FAB tap/long-press: jump between depth-0 (main) comments. */
    private fun jumpToMainComment(forward: Boolean) {
        val lm = list.layoutManager as? LinearLayoutManager ?: return
        val headerOffset = if (adapter.headerPost != null) 1 else 0
        val firstVisible = lm.findFirstVisibleItemPosition()
        val fromData = if (firstVisible == RecyclerView.NO_POSITION) {
            -1
        } else {
            (firstVisible - headerOffset).coerceAtLeast(-1)
        }
        val targetData = UiHelpers.adjacentMainComment(
            adapter.visibleDepths(), fromData, forward
        )
        if (targetData == null) {
            UiHelpers.toast(
                this,
                if (forward) "No more main comments below" else "No more main comments above"
            )
            return
        }
        lm.scrollToPositionWithOffset(targetData + headerOffset, 0)
    }

    private fun load(fresh: Boolean) {
        // Single indicator only: the SwipeRefresh spinner (the layout
        // ProgressBar stays gone on this screen).
        swipe.isRefreshing = true
        apiCall(
            block = {
                RedditApi.fetchComments(
                    context = this,
                    subreddit = subreddit,
                    postId = postId,
                    commentId = commentId,
                    sort = sort,
                    contextLines = if (commentId != null) 3 else 0,
                    fresh = fresh
                )
            },
            ui = { (post, rows) ->
                if (post != null) {
                    headerPost = post
                    Prefs.markPostRead(post.id)
                    post.isRead = true
                    supportActionBar?.title =
                        if (post.subreddit.isNotEmpty()) "r/${post.subreddit}" else "Comments"
                }
                adapter.setRows(rows, headerPost)
                emptyText.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
                emptyText.text = "No comments"
            },
            onError = { e ->
                emptyText.visibility = View.VISIBLE
                emptyText.text = e.message ?: "Failed to load comments"
            },
            onFinally = {
                swipe.isRefreshing = false
            }
        )
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val sortMenu = menu.addSubMenu(0, MENU_SORT_ROOT, 0, "Sort comments")
        val sorts = listOf("best", "confidence", "top", "new", "controversial", "old", "qa")
        sorts.forEachIndexed { index, value ->
            sortMenu.add(0, MENU_SORT_BASE + index, 0, value.replaceFirstChar { it.uppercase() })
        }
        menu.add(0, MENU_REFRESH, 1, "Refresh")
        menu.add(0, MENU_OPEN_BROWSER, 2, "Open in browser")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            MENU_REFRESH -> {
                load(fresh = true)
                true
            }
            MENU_OPEN_BROWSER -> {
                val post = headerPost
                if (post != null) {
                    UiHelpers.openExternal(this, "https://www.reddit.com${post.permalink}")
                }
                true
            }
            in MENU_SORT_BASE until MENU_SORT_BASE + 16 -> {
                val sorts = listOf("best", "confidence", "top", "new", "controversial", "old", "qa")
                val chosen = sorts.getOrNull(item.itemId - MENU_SORT_BASE)
                if (chosen != null) {
                    sort = chosen
                    load(fresh = true)
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    // --- CommentAdapter callbacks -------------------------------------------

    override fun onHeaderVote(post: RustPost, dir: Int) {
        if (!requireLogin()) return
        val oldLikes = post.likes
        val newLikes = when (dir) {
            1 -> "up"
            -1 -> "down"
            else -> "none"
        }
        var delta = 0L
        if (oldLikes == "up" && newLikes != "up") delta -= 1
        if (oldLikes == "down" && newLikes != "down") delta += 1
        if (newLikes == "up" && oldLikes != "up") delta += 1
        if (newLikes == "down" && oldLikes != "down") delta -= 1
        val updated = post.copy(likes = newLikes, score = post.score + delta)
        updated.isRead = post.isRead
        headerPost = updated
        adapter.headerPost = updated
        adapter.notifyItemChanged(0)
        apiCall(
            block = { RedditApi.vote(this, post.name, dir); Unit },
            ui = { },
            onError = { e ->
                headerPost = post
                adapter.headerPost = post
                adapter.notifyItemChanged(0)
                UiHelpers.toast(this, e.message ?: "Vote failed")
            }
        )
    }

    override fun onHeaderReply(post: RustPost) {
        if (!requireLogin()) return
        startActivity(CommentReplyActivity.intent(this, post.name))
    }

    override fun onHeaderLink(post: RustPost) {
        LinkHandler.open(this, post.findUrl)
    }

    override fun onHeaderImage(post: RustPost) {
        when {
            post.isGallery -> startActivity(
                ImageViewActivity.galleryIntent(
                    this, UiHelpers.galleryUrls(post), 0, post.title
                )
            )
            // Videos/GIFs play in the in-app viewer, not the browser.
            post.mediaVideoUrl.isNotEmpty() || post.mediaDashUrl.isNotEmpty() ||
                post.isVideo ||
                UiHelpers.isVideoFileUrl(post.findUrl) ||
                UiHelpers.isGifUrl(post.findUrl) ->
                startActivity(
                    ImageViewActivity.intent(this, post.findUrl, post.title, post.mediaDashUrl)
                )
            else -> startActivity(
                ImageViewActivity.intent(
                    this,
                    post.fullImageUrl.ifEmpty { post.displayImageUrl }.ifEmpty { post.findUrl },
                    post.title
                )
            )
        }
    }

    override fun onCommentMenu(comment: RustComment, anchor: View) {
        val popup = UiHelpers.popupMenu(this, anchor)
        val menu = popup.menu
        menu.add(0, 1, 0, "Reply")
        val mine = AccountManager.isLoggedIn() && comment.author == Prefs.username
        if (mine) {
            menu.add(0, 2, 0, "Edit")
            menu.add(0, 3, 0, "Delete")
        }
        menu.add(0, 4, 0, "Copy text")
        menu.add(0, 5, 0, "Vote up")
        menu.add(0, 6, 0, "Vote down")
        menu.add(0, 7, 0, if (comment.saved) "Unsave" else "Save")
        if (comment.context.isNotEmpty()) menu.add(0, 8, 0, "Open context")
        if (comment.author.isNotEmpty() && comment.author != "[deleted]") {
            menu.add(0, 9, 0, "u/${comment.author} (posts)")
            val blocked = comment.author in Prefs.blockedUsers()
            menu.add(
                0, 14, 0,
                if (blocked) "Unblock u/${comment.author}" else "Block u/${comment.author}"
            )
            menu.add(0, 15, 0, "u/${comment.author} (profile)")
        }
        menu.add(0, 10, 0, "Share")
        menu.add(0, 11, 0, "Report")
        menu.add(0, 12, 0, "Collapse thread")
        menu.add(0, 13, 0, "Properties")
        if (ArchiveApi.isRemovedBody(comment.body) &&
            adapter.recoveredBody(comment.name) == null
        ) {
            menu.add(0, 16, 0, "Recover from archive")
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> if (requireLogin()) {
                    startActivity(CommentReplyActivity.intent(this, comment.name))
                }
                2 -> startActivity(
                    CommentEditActivity.intent(this, comment.name, comment.body)
                )
                3 -> deleteComment(comment)
                4 -> UiHelpers.copyToClipboard(
                    this, "comment",
                    adapter.recoveredBody(comment.name) ?: comment.body
                )
                5 -> voteOnComment(comment, 1)
                6 -> voteOnComment(comment, -1)
                7 -> toggleSaveComment(comment)
                8 -> LinkHandler.open(
                    this,
                    if (comment.context.startsWith("http")) comment.context
                    else "https://www.reddit.com${comment.context}"
                )
                9 -> startActivity(
                    PostListingActivity.userIntent(
                        this, "user_posts", comment.author, Prefs.userPostSort(this).first
                    )
                )
                10 -> UiHelpers.shareText(
                    this,
                    if (comment.context.startsWith("http")) comment.context
                    else "https://www.reddit.com${comment.context}"
                )
                11 -> reportComment(comment)
                12 -> adapter.collapseThread(comment)
                13 -> showCommentProperties(comment)
                16 -> recoverRemovedComment(comment) { recovered ->
                    adapter.applyRecoveredBody(comment, recovered.body)
                    UiHelpers.toast(this, "Recovered from ${recovered.source}")
                }
                14 -> UiHelpers.toggleBlockedUser(this, comment.author) { refreshAdapterComments() }
                15 -> UiHelpers.showUserProfileDialog(this, comment.author)
            }
            true
        }
        popup.show()
    }

    override fun onCommentMediaMenu(url: String, anchor: View) =
        UiHelpers.showInlineMediaMenu(this, anchor, url) { saveInlineMedia(url) }

    override fun onCollapseThread(comment: RustComment) {
        adapter.collapseThread(comment)
    }

    private fun refreshAdapterComments() {
        adapter.refreshPrefs(this)
        adapter.rebuild()
        adapter.notifyDataSetChanged()
    }

    private fun reportComment(comment: RustComment) {
        if (!requireLogin()) return
        UiHelpers.showReportDialog(this, comment.name) { reason ->
            apiCall(
                block = { RedditApi.report(this, comment.name, reason); Unit },
                ui = { UiHelpers.toast(this, "Reported") },
                onError = { e -> UiHelpers.toast(this, e.message ?: "Report failed") }
            )
        }
    }

    private fun showCommentProperties(comment: RustComment) {
        UiHelpers.showPropertiesDialog(
            this, "Comment properties",
            listOf(
                "Name" to comment.name,
                "ID" to comment.id,
                "Author" to comment.author,
                "Subreddit" to comment.subreddit,
                "Score" to comment.score.toString(),
                "Likes" to comment.likes,
                "Created" to "${comment.createdUtc} (${UiHelpers.timeAgoShort(comment.createdUtc)} ago)",
                "Depth" to comment.depth.toString(),
                "Parent" to comment.parentId,
                "Link" to comment.linkId,
                "Context" to comment.context,
                "Flair" to comment.authorFlairText,
                "Flags" to listOf(
                    if (comment.stickied) "stickied" else "",
                    if (comment.saved) "saved" else "",
                    if (comment.collapsed) "collapsed" else "",
                    if (comment.collapsedReason.isNotEmpty()) comment.collapsedReason else ""
                ).filter { it.isNotEmpty() }.joinToString(", "),
                "Body chars" to comment.body.length.toString()
            )
        )
    }

    /** Download a comment's inline image/GIF into the gallery. */
    private fun saveInlineMedia(url: String) {
        if (url.isEmpty()) {
            UiHelpers.toast(this, "No media to save")
            return
        }
        UiHelpers.toast(this, "Saving media…")
        apiCall(
            block = { MediaSaver.saveFromUrl(this, url) },
            ui = { ok ->
                UiHelpers.toast(
                    this,
                    if (ok) "Saved to gallery (RedReader)" else "Save failed (see Download/redreader-rust log)"
                )
            },
            onError = { e -> UiHelpers.toast(this, e.message ?: "Save failed") }
        )
    }

    override fun onAuthorClick(author: String) {
        if (author.isNotEmpty() && author != "[deleted]") {
            startActivity(PostListingActivity.userIntent(this, "user_posts", author, "new"))
        }
    }

    override fun onMoreClick(more: RustMore, position: Int) {
        if (loadingMore) return
        val post = headerPost ?: return
        loadingMore = true
        UiHelpers.toast(this, "Loading more comments…")
        apiCall(
            block = {
                val rows = RedditApi.fetchMoreComments(
                    this, post.name, more.children, sort
                )
                // Offset depths: fetched top-level rows are depth 0 in Rust
                // relative terms; they belong at the "more" row's depth.
                rows.map { row ->
                    when (row) {
                        is RustComment -> row.copy(depth = row.depth + more.depth)
                        is RustMore -> row.copy(depth = row.depth + more.depth)
                        else -> row
                    }
                }
            },
            ui = { fetched ->
                loadingMore = false
                val dataIndex = position - if (adapter.headerPost != null) 1 else 0
                val insertAt = adapter.allRows.indexOf(more).takeIf { it >= 0 } ?: dataIndex
                if (insertAt >= 0 && insertAt < adapter.allRows.size) {
                    adapter.allRows.removeAt(insertAt)
                    adapter.allRows.addAll(insertAt.coerceAtMost(adapter.allRows.size), fetched)
                } else {
                    adapter.allRows.addAll(fetched)
                }
                adapter.rebuild()
                adapter.notifyDataSetChanged()
            },
            onError = { e ->
                loadingMore = false
                UiHelpers.toast(this, e.message ?: "Failed to load more comments")
            }
        )
    }

    private fun voteOnComment(comment: RustComment, dir: Int) {
        if (!requireLogin()) return
        apiCall(
            block = { RedditApi.vote(this, comment.name, dir); Unit },
            ui = { UiHelpers.toast(this, "Vote recorded") },
            onError = { e -> UiHelpers.toast(this, e.message ?: "Vote failed") }
        )
    }

    private fun toggleSaveComment(comment: RustComment) {
        if (!requireLogin()) return
        apiCall(
            block = { RedditApi.save(this, comment.name, comment.saved); Unit },
            ui = { UiHelpers.toast(this, if (comment.saved) "Unsaved" else "Saved") },
            onError = { e -> UiHelpers.toast(this, e.message ?: "Save failed") }
        )
    }

    private fun deleteComment(comment: RustComment) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Delete comment?")
            .setPositiveButton("Delete") { _, _ ->
                apiCall(
                    block = { RedditApi.deleteThing(this, comment.name); Unit },
                    ui = {
                        UiHelpers.toast(this, "Comment deleted")
                        load(fresh = true)
                    },
                    onError = { e -> UiHelpers.toast(this, e.message ?: "Delete failed") }
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun requireLogin(): Boolean {
        if (AccountManager.isLoggedIn()) return true
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Log in required")
            .setMessage("You need to log in to Reddit to do that.")
            .setPositiveButton("Log in") { _, _ ->
                startActivity(Intent(this, OAuthLoginActivity::class.java))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        return false
    }

    companion object {
        private const val MENU_SORT_ROOT = 4001
        private const val MENU_SORT_BASE = 4100
        private const val MENU_REFRESH = 4002
        private const val MENU_OPEN_BROWSER = 4003

        const val EXTRA_SUBREDDIT = "subreddit"
        const val EXTRA_POST_ID = "postId"
        const val EXTRA_COMMENT_ID = "commentId"
        const val EXTRA_SORT = "sort"
        const val EXTRA_POST = "post"

        fun intent(
            context: Context,
            subreddit: String?,
            postId: String,
            commentId: String?,
            sort: String?,
            postJson: RustPost?
        ): Intent = Intent(context, CommentListingActivity::class.java).apply {
            putExtra(EXTRA_SUBREDDIT, subreddit ?: "")
            putExtra(EXTRA_POST_ID, postId)
            putExtra(EXTRA_COMMENT_ID, commentId ?: "")
            putExtra(EXTRA_SORT, sort ?: "")
            // postJson is accepted for call-site parity with the original
            // app; the header is re-fetched from the comments response.
        }
    }
}
