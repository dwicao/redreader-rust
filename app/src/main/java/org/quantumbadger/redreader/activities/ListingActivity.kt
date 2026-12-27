package org.quantumbadger.redreader.activities

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.ArchiveApi
import org.quantumbadger.redreader.CrashLog
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.LinkHandler
import org.quantumbadger.redreader.MediaSaver
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.RustComment
import org.quantumbadger.redreader.RustMore
import org.quantumbadger.redreader.RustCore
import org.quantumbadger.redreader.RustPost
import org.quantumbadger.redreader.UiHelpers
import org.quantumbadger.redreader.recoverRemovedComment
import org.quantumbadger.redreader.adapters.CommentAdapter
import org.quantumbadger.redreader.adapters.PostAdapter

/**
 * Shared post-listing scaffold (port of the original RefreshableActivity +
 * PostListingController pattern): toolbar, pull-to-refresh list, endless
 * pagination, sort menu, post tap/vote/menu handling.
 */
abstract class ListingActivity : BaseActivity(), PostAdapter.Callbacks {

    protected lateinit var toolbar: Toolbar
    protected lateinit var swipe: SwipeRefreshLayout
    protected lateinit var list: RecyclerView
    protected lateinit var progress: ProgressBar
    protected lateinit var bottomProgress: ProgressBar
    protected lateinit var emptyText: TextView

    protected val postAdapter: PostAdapter = PostAdapter(emptyList(), this)
    protected val posts: MutableList<RustPost> = mutableListOf()

    protected var commentAdapter: CommentAdapter? = null
    protected val commentRows: MutableList<Any> = mutableListOf()

    protected var sort: String = "hot"
    protected var timeFilter: String = ""
    protected var afterCursor: String? = null
    protected var loading: Boolean = false
    protected var columns: Int = 1
    private var fontScaleSnapshot: List<Float> = emptyList()
    private var chainFetchCount: Int = 0
    private val spanInvalidateHandler =
        android.os.Handler(android.os.Looper.getMainLooper())
    private val spanInvalidateRunnable = Runnable {
        (list.layoutManager as? StaggeredGridLayoutManager)?.invalidateSpanAssignments()
        list.requestLayout()
    }

    /** Debounced span reassignment: one deterministic relayout per burst. */
    private fun scheduleSpanInvalidation() {
        spanInvalidateHandler.removeCallbacks(spanInvalidateRunnable)
        spanInvalidateHandler.postDelayed(spanInvalidateRunnable, 250)
    }

    override fun onDestroy() {
        spanInvalidateHandler.removeCallbacks(spanInvalidateRunnable)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Prefs.markPostsAsReadCached = Prefs.markPostsAsRead(this)

        val initial = initialSort()
        sort = initial.first
        timeFilter = initial.second

        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        styleActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(returnShowsUp())
        supportActionBar?.title = defaultTitle()

        swipe = findViewById(R.id.swipe)
        swipe.isEnabled = Prefs.swipeRefreshEnabled(this)
        list = findViewById(R.id.list)
        progress = findViewById(R.id.progress)
        bottomProgress = findViewById(R.id.bottom_progress)
        emptyText = findViewById(R.id.empty_text)

        columns = Prefs.postLayoutColumns(this)
        postAdapter.compact = columns > 1 && !useCommentsAdapter()
        postAdapter.spanCount = columns.coerceAtLeast(1)
        fontScaleSnapshot = Prefs.allFontScales(this)
        // Staggered grid for multi-column: each column stacks independently
        // with no row-alignment gap under shorter cards.
        list.layoutManager = if (columns > 1 && !useCommentsAdapter()) {
            StaggeredGridLayoutManager(
                columns, StaggeredGridLayoutManager.VERTICAL
            )
        } else {
            LinearLayoutManager(this)
        }
        if (useCommentsAdapter()) {
            val adapter = CommentAdapter(object : CommentAdapter.Callbacks {
                override fun onHeaderVote(post: RustPost, dir: Int) = voteOnPost(post, dir)
                override fun onHeaderReply(post: RustPost) {
                    if (requireLogin()) {
                        startActivity(
                            CommentReplyActivity.intent(this@ListingActivity, post.name)
                        )
                    }
                }
                override fun onHeaderLink(post: RustPost) = LinkHandler.open(this@ListingActivity, post.findUrl)
                override fun onHeaderImage(post: RustPost) = openImage(post)
                override fun onCommentMenu(comment: RustComment, anchor: View) =
                    showUserCommentMenu(comment, anchor)
                override fun onCommentMediaMenu(url: String, anchor: View) =
                    showCommentMediaMenu(url, anchor)
                override fun onCollapseThread(comment: RustComment) {
                    commentAdapter?.collapseThread(comment)
                }
                override fun onAuthorClick(author: String) = openUserPosts(author)
                override fun onMoreClick(more: RustMore, position: Int) {
                    UiHelpers.toast(this@ListingActivity, "Load more is available in the post view")
                }
            })
            commentAdapter = adapter
            list.adapter = adapter
        } else {
            list.adapter = postAdapter
        }
        list.setHasFixedSize(true)

        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy != 0) chainFetchCount = 0
                if (dy > 0 && Prefs.markReadOnScroll(this@ListingActivity)) {
                    markReadOnScroll(recyclerView)
                }
                maybeLoadNextPage(recyclerView)
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                // Re-check when scrolling settles, in case a page finished
                // loading while the list was already within the threshold.
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    maybeLoadNextPage(recyclerView)
                }
            }
        })
        if (Prefs.hideToolbarOnScroll(this)) {
            UiHelpers.attachToolbarHideOnScroll(toolbar, list)
        }

        swipe.setOnRefreshListener { loadInitial(fresh = true) }
        loadInitial(fresh = false)
    }

    override fun onResume() {
        super.onResume()
        // Refresh adapter prefs/theme snapshots (font scales, colours).
        val prefsChanged = postAdapter.refreshPrefs(this) ||
            (commentAdapter?.refreshPrefs(this) == true)
        // Re-apply font scales changed in Settings while this screen was away.
        val newFontScales = Prefs.allFontScales(this)
        if (newFontScales != fontScaleSnapshot || prefsChanged) {
            fontScaleSnapshot = newFontScales
            postAdapter.notifyDataSetChanged()
            commentAdapter?.rebuild()
            commentAdapter?.notifyDataSetChanged()
        }
        // Re-apply the post-layout preference when returning from Settings.
        val newColumns = Prefs.postLayoutColumns(this)
        if (newColumns != columns && !useCommentsAdapter()) {
            columns = newColumns
            postAdapter.compact = columns > 1
            postAdapter.spanCount = columns.coerceAtLeast(1)
            list.layoutManager = if (columns > 1) {
                StaggeredGridLayoutManager(
                    columns, StaggeredGridLayoutManager.VERTICAL
                )
            } else {
                LinearLayoutManager(this)
            }
            postAdapter.notifyDataSetChanged()
        }
    }

    protected open fun returnShowsUp(): Boolean = false

    protected open fun initialSort(): Pair<String, String> = Prefs.defaultPostSort(this)

    protected open fun useCommentsAdapter(): Boolean = false

    protected abstract fun buildListingArgs(after: String, count: Int): JSONObject

    protected abstract fun defaultTitle(): String

    /** Hook for subclasses to refresh the toolbar title. */
    protected open fun refreshTitle() {
        supportActionBar?.title = defaultTitle()
    }

    // --- loading -------------------------------------------------------------

    protected fun loadInitial(fresh: Boolean) {
        chainFetchCount = 0
        afterCursor = null
        posts.clear()
        commentRows.clear()
        postAdapter.posts = posts
        postAdapter.notifyDataSetChanged()
        commentAdapter?.allRows = commentRows
        commentAdapter?.notifyDataSetChanged()
        loadPage(fresh, showRefresh = true)
    }

    protected fun loadNextPage() {
        if (afterCursor == null || loading) return
        loadPage(fresh = false, showRefresh = false)
    }

    /**
     * Prefetch the next page once the items remaining after the last
     * visible one drop below the threshold (see
     * [UiHelpers.shouldLoadNextPage]) — well before the physical bottom,
     * so a fast fling never outruns the request. Also re-checked after
     * every append (chain-fill for short/filtered pages).
     */
    private fun maybeLoadNextPage(recyclerView: RecyclerView, fromChain: Boolean = false) {
        // Read the current manager (may have been swapped by the
        // post-layout preference in onResume).
        val manager = recyclerView.layoutManager ?: return
        val total = manager.itemCount
        val lastVisible: Int
        val visibleCount: Int
        when (manager) {
            is StaggeredGridLayoutManager -> {
                val lasts = manager.findLastVisibleItemPositions(null)
                val firsts = manager.findFirstVisibleItemPositions(null)
                lastVisible = lasts.maxOrNull() ?: -1
                // Per-span visible sum: a global first..last span overcounts
                // badly when one column lags behind another (very tall
                // items), inflating the prefetch threshold.
                var count = 0
                for (i in lasts.indices) {
                    val l = lasts[i]
                    val f = firsts.getOrElse(i) { -1 }
                    if (f >= 0 && l >= f) count += l - f + 1
                }
                visibleCount = count
            }
            is LinearLayoutManager -> {
                val last = manager.findLastVisibleItemPosition()
                val first = manager.findFirstVisibleItemPosition()
                lastVisible = last
                visibleCount = if (first >= 0 && last >= first) last - first + 1 else 0
            }
            else -> return
        }
        // Gate (loading/cursor/chain-cap/prefetch) is decided in Rust.
        val gate = RustCore.call(
            "listing.chain_gate",
            JSONObject()
                .put("loading", loading)
                .put("hasAfter", afterCursor != null)
                .put("fromChain", fromChain)
                .put("chainCount", chainFetchCount)
                .put("total", total)
                .put("lastVisible", lastVisible)
                .put("visibleCount", visibleCount)
        )
        chainFetchCount = gate.optInt("chainCount", chainFetchCount)
        if (gate.optBoolean("load")) loadNextPage()
    }

    private fun loadPage(fresh: Boolean, showRefresh: Boolean) {
        if (loading) return
        loading = true
        // Single indicator at a time: center progress on an empty first
        // load, the SwipeRefresh spinner on an explicit refresh, and the
        // slim bottom bar while a follow-up page loads.
        if (posts.isEmpty() && commentRows.isEmpty()) {
            progress.visibility = View.VISIBLE
        } else {
            swipe.isRefreshing = showRefresh
            bottomProgress.visibility = if (showRefresh) View.GONE else View.VISIBLE
        }
        val after = afterCursor ?: ""
        val count = if (useCommentsAdapter()) commentRows.size else posts.size
        val args = buildListingArgs(after, count)
        apiCall(
            block = {
                if (useCommentsAdapter()) {
                    val parsed = RedditApi.fetchListing(this, args, fresh)
                    parsed.after to parsed.commentRows
                } else if (isLocalSavedMode()) {
                    val local = Prefs.localSavedPosts()
                    applyReadFlags(local)
                    "" to local
                } else {
                    val (pagePosts, nextAfter) = RedditApi.fetchPostListing(this, args, fresh)
                    applyReadFlags(pagePosts)
                    nextAfter to UiHelpers.visiblePosts(pagePosts, Prefs.hideReadPosts(this))
                }
            },
            ui = { result ->
                val nextAfter = result.first as String
                afterCursor = nextAfter.takeIf { it.isNotEmpty() }
                if (useCommentsAdapter()) {
                    @Suppress("UNCHECKED_CAST")
                    val rows = result.second as List<Any>
                    val adapter = commentAdapter
                    val oldVisible = adapter?.itemCount ?: 0
                    commentRows.addAll(rows)
                    CrashLog.log(
                        "Listing",
                        "page ok kind=comments got=${rows.size} " +
                            "total=${commentRows.size} after=${afterCursor != null}"
                    )
                    adapter?.allRows = commentRows
                    adapter?.rebuild()
                    val newVisible = adapter?.itemCount ?: 0
                    // Range-insert only: visible rows are never rebound, so
                    // appending causes no flicker or position churn.
                    when {
                        newVisible > oldVisible ->
                            adapter?.notifyItemRangeInserted(oldVisible, newVisible - oldVisible)
                        newVisible != oldVisible ->
                            adapter?.notifyDataSetChanged()
                    }
                    emptyText.visibility = if (commentRows.isEmpty()) View.VISIBLE else View.GONE
                    emptyText.text = "No comments found"
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val pagePosts = result.second as List<RustPost>
                    val oldSize = posts.size
                    posts.addAll(pagePosts)
                    postAdapter.posts = posts
                    // Range-insert only (no full rebind): existing cards keep
                    // their holders, images and staggered-grid positions.
                    if (pagePosts.isNotEmpty()) {
                        postAdapter.notifyItemRangeInserted(oldSize, pagePosts.size)
                    }
                    CrashLog.log(
                        "Listing",
                        "page ok kind=posts got=${pagePosts.size} " +
                            "total=${posts.size} after=${afterCursor != null}"
                    )
                    // Deterministic span reassignment (debounced): with
                    // pre-sized thumbs, heights are stable, so recomputing
                    // spans yields the same columns (posts never swap sides)
                    // while discarding stale span ends (blank holes) —
                    // once per burst, not once per page.
                    scheduleSpanInvalidation()
                    emptyText.visibility = if (posts.isEmpty()) View.VISIBLE else View.GONE
                    emptyText.text = "No posts found"
                }
                // Chain-fill: if the viewport is still within the prefetch
                // threshold (short/filtered page), fetch the next page now.
                // Wait for the next layout pass so last-visible positions
                // reflect the appended page (a bare post() can run before
                // layout with stale/-1 positions and miss the trigger).
                list.doOnLayout { maybeLoadNextPage(list, fromChain = true) }
            },
            onError = { e ->
                CrashLog.log(
                    "Listing",
                    "page failed after=${afterCursor != null} " +
                        "total=${posts.size + commentRows.size} error=${e.message}",
                    e
                )
                emptyText.visibility = if (posts.isEmpty() && commentRows.isEmpty()) View.VISIBLE else View.GONE
                emptyText.text = e.message ?: "Failed to load"
            },
            onFinally = {
                loading = false
                swipe.isRefreshing = false
                progress.visibility = View.GONE
                bottomProgress.visibility = View.GONE
            }
        )
    }

    private fun applyReadFlags(pagePosts: List<RustPost>) {
        // Always flag read state: the hide-read-posts preference needs
        // it to filter (see UiHelpers.visiblePosts), and the title
        // colouring uses it when read posts stay visible.
        val readIds = Prefs.readPostIds()
        pagePosts.forEach { it.isRead = it.id in readIds }
    }

    // --- options menu --------------------------------------------------------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_REFRESH, 0, "Refresh")
        if (sortMenuEnabled()) {
            val sortMenu = menu.addSubMenu(0, MENU_SORT, 1, "Sort")
            buildSortMenuItems(sortMenu)
            // Post-type filter submenu (Text/Image/Video/GIF/Link), applied
            // Rust-side by classify_post; check state refreshed per open.
            val typeMenu = menu.addSubMenu(0, MENU_TYPE, 2, "Filter type")
            buildFilterMenuItems(typeMenu)
            // Hide/Unhide read posts quick toggle (same preference as
            // Settings); check state refreshed per open.
            menu.add(0, MENU_HIDE_READ, 3, "Hide read posts").apply {
                isCheckable = true
                isChecked = Prefs.hideReadPosts(this@ListingActivity)
            }
        }
        onListingMenu(menu)
        return true
    }

    /** Sort choices with the current one checked; shared by overflow + home selector. */
    protected fun buildSortMenuItems(menu: Menu) {
        menu.setGroupCheckable(8, true, true)
        listOf("best", "hot", "new", "rising", "controversial", "top")
            .forEachIndexed { index, value ->
                menu.add(8, MENU_SORT_BASE + index, 0, value.replaceFirstChar { it.uppercase() })
                    .isChecked = sort == value
            }
    }

    /** Post-type filter choices; shared by overflow menu and home selector. */
    protected fun buildFilterMenuItems(menu: Menu) {
        menu.setGroupCheckable(7, true, true)
        listOf("all", "text", "image", "multi", "video", "gif", "link")
            .forEachIndexed { index, value ->
                menu.add(7, MENU_TYPE_BASE + index, 0, value.replaceFirstChar { it.uppercase() })
                    .isChecked = Prefs.postTypeFilter == value
            }
    }

    protected open fun sortMenuEnabled(): Boolean = true

    protected open fun onListingMenu(menu: Menu) {}

    protected open fun onListingMenuItem(item: MenuItem): Boolean = false

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            MENU_REFRESH -> {
                loadInitial(fresh = true)
                true
            }
            MENU_HIDE_READ -> {
                Prefs.setHideReadPosts(this, !Prefs.hideReadPosts(this))
                invalidateOptionsMenu()
                loadInitial(fresh = false)
                true
            }
            in MENU_TYPE_BASE until MENU_TYPE_BASE + 16 -> {
                val values = listOf("all", "text", "image", "multi", "video", "gif", "link")
                Prefs.postTypeFilter = values.getOrNull(item.itemId - MENU_TYPE_BASE) ?: "all"
                refreshTitle()
                loadInitial(fresh = true)
                true
            }
            in MENU_SORT_BASE until MENU_SORT_BASE + 16 -> {
                val values = listOf("best", "hot", "new", "rising", "controversial", "top")
                val chosen = values.getOrNull(item.itemId - MENU_SORT_BASE) ?: "hot"
                if (chosen == "top" || chosen == "controversial") {
                    showTimeFilterDialog(chosen)
                } else {
                    sort = chosen
                    timeFilter = ""
                    refreshTitle()
                    loadInitial(fresh = true)
                }
                true
            }
            else -> onListingMenuItem(item) || super.onOptionsItemSelected(item)
        }
    }

    protected fun showTimeFilterDialog(baseSort: String) {
        val options = listOf("hour", "day", "week", "month", "year", "all")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Time filter")
            .setItems(options.toTypedArray()) { _, which ->
                sort = baseSort
                timeFilter = options[which]
                refreshTitle()
                loadInitial(fresh = true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // --- PostAdapter callbacks ----------------------------------------------

    override fun onPostClick(post: RustPost) {
        markRead(post)
        // Post tap action (Settings -> Behaviour): "link" opens the post
        // URL; everything else (incl. unset) opens the comments.
        if (Prefs.postTapAction(this) == "link" && !post.isSelf && post.findUrl.isNotEmpty()) {
            LinkHandler.open(this, post.findUrl)
        } else {
            openComments(post)
        }
    }

    private fun openComments(post: RustPost) {
        startActivity(
            CommentListingActivity.intent(
                this, post.subreddit.ifEmpty { null }, post.id, null,
                commentSortFor(post), post
            )
        )
    }

    override fun onImageClick(post: RustPost) = openImage(post)

    override fun onCommentsClick(post: RustPost) {
        markRead(post)
        openComments(post)
    }

    /** Mark every post scrolled past the first visible row as read. */
    private fun markReadOnScroll(recyclerView: RecyclerView) {
        if (useCommentsAdapter()) return
        val manager = recyclerView.layoutManager ?: return
        val first = when (manager) {
            is androidx.recyclerview.widget.LinearLayoutManager ->
                manager.findFirstVisibleItemPosition()
            is androidx.recyclerview.widget.StaggeredGridLayoutManager ->
                manager.findFirstVisibleItemPositions(null)
                    .filter { it >= 0 }.minOrNull() ?: -1
            else -> -1
        }
        if (first <= 0) return
        val prevFlag = Prefs.markPostsAsReadCached
        Prefs.markPostsAsReadCached = true
        var changed = false
        val limit = minOf(first, posts.size)
        for (i in 0 until limit) {
            val post = posts[i]
            if (!post.isRead) {
                post.isRead = true
                Prefs.markPostRead(post.id)
                changed = true
            }
        }
        Prefs.markPostsAsReadCached = prevFlag
        if (changed) postAdapter.notifyItemRangeChanged(0, limit)
    }

    override fun onVote(post: RustPost, dir: Int) = voteOnPost(post, dir)

    override fun onPostMenu(post: RustPost, anchor: View) = showPostMenu(post, anchor)

    override fun onAuthorClick(author: String) = openUserPosts(author)

    override fun onSubredditClick(subreddit: String) {
        startActivity(SubredditAboutActivity.intent(this, subreddit))
    }

    /** Open this subreddit's own post listing (the long-press menu entry). */
    protected fun goToSubreddit(subreddit: String) {
        if (subreddit.isEmpty()) return
        val initial = Prefs.defaultPostSort(this)
        startActivity(
            PostListingActivity.subredditIntent(this, subreddit, initial.first, initial.second)
        )
    }

    // --- shared post actions --------------------------------------------------

    protected fun markRead(post: RustPost) {
        if (Prefs.markPostsAsRead(this)) {
            Prefs.markPostRead(post.id)
            if (!post.isRead) {
                post.isRead = true
                val index = posts.indexOf(post)
                if (index >= 0) postAdapter.notifyItemChanged(index)
            }
        }
    }

    protected fun commentSortFor(post: RustPost): String {
        val suggestedEnabled = Prefs.prefs.getBoolean(
            getString(R.string.pref_behaviour_suggested_commentsort_key), false
        )
        val commentSorts = listOf(
            "confidence", "top", "new", "controversial", "old", "random", "qa", "live"
        )
        return if (suggestedEnabled && post.suggestedSort in commentSorts) {
            post.suggestedSort
        } else {
            Prefs.defaultCommentSort(this)
        }
    }

    protected fun openImage(post: RustPost) {
        when {
            // Gallery opens the sliding viewer directly (grid stays in the
            // post menu as "View gallery").
            post.isGallery -> startActivity(
                ImageViewActivity.galleryIntent(
                    this, UiHelpers.galleryUrls(post), 0, post.title
                )
            )
            // Videos and GIFs (Reddit serves GIFs as mp4 variants) play in
            // the in-app viewer (HTML5 WebView), not the browser.
            post.mediaVideoUrl.isNotEmpty() || post.mediaDashUrl.isNotEmpty() ||
                post.isVideo ||
                UiHelpers.isVideoFileUrl(post.findUrl) ||
                UiHelpers.isGifUrl(post.findUrl) -> {
                startActivity(
                    ImageViewActivity.intent(this, post.findUrl, post.title, post.mediaDashUrl)
                )
            }
            else -> {
                // HD source from the Rust core (preview source / direct
                // post URL), never the small thumbnail.
                val url = post.fullImageUrl.ifEmpty { post.displayImageUrl }
                    .ifEmpty { post.findUrl }
                startActivity(ImageViewActivity.intent(this, url, post.title))
            }
        }
    }

    protected fun voteOnPost(post: RustPost, dir: Int) {
        if (!requireLogin()) return
        val oldLikes = post.likes
        val oldScore = post.score
        val newLikes = when (dir) {
            1 -> "up"
            -1 -> "down"
            else -> "none"
        }
        val delta = when {
            oldLikes == newLikes -> 0L
            else -> {
                var d = 0L
                if (oldLikes == "up") d -= 1
                if (oldLikes == "down") d += 1
                if (newLikes == "up") d += 1
                if (newLikes == "down") d -= 1
                d
            }
        }
        val updated = post.copy(likes = newLikes, score = post.score + delta)
        updated.isRead = post.isRead
        val index = posts.indexOf(post)
        if (index >= 0) {
            posts[index] = updated
            postAdapter.posts = posts
            postAdapter.notifyItemChanged(index)
        }
        apiCall(
            block = { RedditApi.vote(this, post.name, dir); Unit },
            ui = { },
            onError = { e ->
                if (index >= 0) {
                    posts[index] = post.copy(likes = oldLikes, score = oldScore)
                    postAdapter.posts = posts
                    postAdapter.notifyItemChanged(index)
                }
                UiHelpers.toast(this, e.message ?: "Vote failed")
            }
        )
    }

    protected fun showPostMenu(post: RustPost, anchor: View) {
        val popup = UiHelpers.popupMenu(this, anchor)
        val menu = popup.menu
        menu.add(0, 1, 0, "Open comments")
        if (!post.isSelf && post.findUrl.isNotEmpty()) {
            menu.add(0, 2, 0, "Open link")
        }
        if (post.isGallery) {
            menu.add(0, 3, 0, "View gallery")
        } else if (post.displayImageUrl.isNotEmpty() && !post.isSelf) {
            menu.add(0, 4, 0, "View image")
        }
        if (savableMediaUrl(post).isNotEmpty()) {
            menu.add(0, 14, 4, "Save media")
        }
        menu.add(0, 5, 0, if (post.saved) "Unsave" else "Save")
        menu.add(0, 6, 0, "Hide post")
        menu.add(0, 7, 0, "Share")
        menu.add(0, 8, 0, "Copy link")
        menu.add(0, 9, 0, "Copy title")
        menu.add(0, 10, 0, "Vote up")
        menu.add(0, 11, 0, "Vote down")
        menu.add(0, 12, 0, "r/${post.subreddit} (about)")
        if (post.subreddit.isNotEmpty()) {
            menu.add(0, 15, 0, "Go to subreddit")
        }
        if (post.author.isNotEmpty() && post.author != "[deleted]") {
            menu.add(0, 13, 0, "u/${post.author} (posts)")
            val blocked = post.author in Prefs.blockedUsers()
            menu.add(0, 18, 0, if (blocked) "Unblock u/${post.author}" else "Block u/${post.author}")
            if (AccountManager.isLoggedIn()) {
                menu.add(0, 26, 0, "Message u/${post.author}")
            }
        }
        menu.add(0, 16, 0, if (post.isRead) "Mark unread" else "Mark read")
        menu.add(0, 17, 0, "Report")
        if (post.subreddit.isNotEmpty()) {
            val fav = post.subreddit in Prefs.favouriteSubreddits()
            menu.add(0, 19, 0, if (fav) "Remove r/${post.subreddit} favourite" else "Favourite r/${post.subreddit}")
            menu.add(0, 20, 0, "Subscribe/Unsubscribe r/${post.subreddit}")
            val subBlocked = post.subreddit in Prefs.blockedSubreddits()
            menu.add(
                0, 22, 0,
                if (subBlocked) "Unblock r/${post.subreddit}" else "Block r/${post.subreddit}"
            )
        }
        if (post.crosspostParent.isNotEmpty()) {
            menu.add(0, 25, 0, "Open original post")
        }
        val ownPost = Prefs.username != null && post.author == Prefs.username
        if (ownPost && post.isSelf) {
            menu.add(0, 21, 0, "Edit post")
        }
        if (ownPost) {
            menu.add(0, 23, 0, "Delete post")
        }
        menu.add(0, 24, 0, "Properties")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> onPostClick(post)
                2 -> LinkHandler.open(this, post.findUrl)
                3 -> startActivity(AlbumListingActivity.intent(this, post = post))
                4 -> openImage(post)
                5 -> toggleSave(post)
                6 -> hidePost(post)
                7 -> UiHelpers.shareText(this, shareTextForPost(post))
                8 -> UiHelpers.copyToClipboard(this, "link", postPermalinkUrl(post))
                9 -> UiHelpers.copyToClipboard(this, "title", post.title)
                10 -> voteOnPost(post, 1)
                11 -> voteOnPost(post, -1)
                12 -> onSubredditClick(post.subreddit)
                13 -> openUserPosts(post.author)
                14 -> saveMedia(post)
                15 -> goToSubreddit(post.subreddit)
                16 -> togglePostRead(post)
                17 -> reportThing(post.name)
                18 -> UiHelpers.toggleBlockedUser(this, post.author) { refreshComments() }
                19 -> toggleFavouriteSubreddit(post.subreddit)
                20 -> toggleSubscription(post.subreddit)
                21 -> editOwnPost(post)
                22 -> toggleBlockedSubreddit(post.subreddit)
                23 -> deleteOwnPost(post)
                24 -> showPostProperties(post)
                25 -> LinkHandler.open(
                    this,
                    "https://www.reddit.com/comments/${post.crosspostParent.removePrefix("t3_")}"
                )
                26 -> startActivity(
                    PMSendActivity.intent(this, to = post.author, subject = "", message = "")
                )
            }
            true
        }
        popup.show()
    }

    private fun refreshComments() {
        commentAdapter?.refreshPrefs(this)
        commentAdapter?.rebuild()
        commentAdapter?.notifyDataSetChanged()
    }

    /** Permalink honoring the sharing-domain preference. */
    protected fun postPermalinkUrl(post: RustPost): String {
        val host = when (Prefs.sharingDomain(this)) {
            "old_reddit" -> "old.reddit.com"
            "np_reddit" -> "np.reddit.com"
            "short_reddit" -> return "https://redd.it/${post.id}"
            else -> "www.reddit.com"
        }
        return "https://$host${post.permalink}"
    }

    private fun shareTextForPost(post: RustPost): String {
        val link = postPermalinkUrl(post)
        val desc = post.selftextPlain.trim()
        return if (Prefs.sharingIncludeDesc(this) && desc.isNotEmpty()) {
            "${post.title}\n\n$desc\n\n$link"
        } else {
            link
        }
    }

    private fun togglePostRead(post: RustPost) {
        val index = posts.indexOf(post)
        if (post.isRead) {
            Prefs.markPostUnread(post.id)
            post.isRead = false
        } else {
            val prevFlag = Prefs.markPostsAsReadCached
            Prefs.markPostsAsReadCached = true
            Prefs.markPostRead(post.id)
            Prefs.markPostsAsReadCached = prevFlag
            post.isRead = true
        }
        if (index >= 0) postAdapter.notifyItemChanged(index)
    }

    protected fun reportThing(fullname: String) {
        if (!requireLogin()) return
        UiHelpers.showReportDialog(this, fullname) { reason ->
            apiCall(
                block = { RedditApi.report(this, fullname, reason); Unit },
                ui = { UiHelpers.toast(this, "Reported") },
                onError = { e -> UiHelpers.toast(this, e.message ?: "Report failed") }
            )
        }
    }

    private fun toggleFavouriteSubreddit(subreddit: String) {
        if (subreddit.isEmpty()) return
        val favourites = Prefs.favouriteSubreddits()
        if (subreddit in favourites) {
            favourites.remove(subreddit)
            UiHelpers.toast(this, "Removed r/$subreddit from favourites")
        } else {
            favourites.add(subreddit)
            UiHelpers.toast(this, "Added r/$subreddit to favourites")
        }
        Prefs.setFavouriteSubreddits(favourites)
    }

    private fun toggleSubscription(subreddit: String) {
        if (subreddit.isEmpty()) return
        if (!requireLogin()) return
        apiCall(
            block = {
                val about = RedditApi.fetchSubredditAbout(this, subreddit)
                RedditApi.subscribe(this, about.name, !about.subscriber)
                about.subscriber
            },
            ui = { wasSubscribed ->
                UiHelpers.toast(
                    this,
                    if (wasSubscribed) "Unsubscribed from r/$subreddit"
                    else "Subscribed to r/$subreddit"
                )
            },
            onError = { e -> UiHelpers.toast(this, e.message ?: "Subscription failed") }
        )
    }

    private fun toggleBlockedSubreddit(subreddit: String) {
        if (subreddit.isEmpty()) return
        val blocked = subreddit !in Prefs.blockedSubreddits()
        Prefs.setBlockedSubreddit(subreddit, blocked)
        UiHelpers.toast(
            this,
            if (blocked) "Blocked r/$subreddit" else "Unblocked r/$subreddit"
        )
        loadInitial(fresh = true)
    }

    private fun editOwnPost(post: RustPost) {
        val input = android.widget.EditText(this).apply {
            setText(post.selftext)
            setSelection(text.length)
            minLines = 5
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Edit post")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val newText = input.text.toString()
                apiCall(
                    block = { RedditApi.editThing(this, post.name, newText); Unit },
                    ui = {
                        val index = posts.indexOf(post)
                        if (index >= 0) {
                            val updated = post.copy(selftext = newText)
                            updated.isRead = post.isRead
                            posts[index] = updated
                            postAdapter.posts = posts
                            postAdapter.notifyItemChanged(index)
                        }
                        UiHelpers.toast(this, "Post edited")
                    },
                    onError = { e -> UiHelpers.toast(this, e.message ?: "Edit failed") }
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteOwnPost(post: RustPost) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Delete post")
            .setMessage("Delete this post permanently?")
            .setPositiveButton("Delete") { _, _ ->
                apiCall(
                    block = { RedditApi.deleteThing(this, post.name); Unit },
                    ui = {
                        val index = posts.indexOf(post)
                        if (index >= 0) {
                            posts.removeAt(index)
                            postAdapter.posts = posts
                            postAdapter.notifyItemRemoved(index)
                        }
                        UiHelpers.toast(this, "Post deleted")
                    },
                    onError = { e -> UiHelpers.toast(this, e.message ?: "Delete failed") }
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showPostProperties(post: RustPost) {
        UiHelpers.showPropertiesDialog(
            this, "Post properties",
            listOf(
                "Name" to post.name,
                "ID" to post.id,
                "Subreddit" to post.subreddit,
                "Author" to post.author,
                "Domain" to post.domain,
                "Score" to post.score.toString(),
                "Comments" to post.numComments.toString(),
                "Upvote ratio" to post.upvoteRatio.toString(),
                "Flair" to post.linkFlairText,
                "Author flair" to post.authorFlairText,
                "Created" to "${post.createdUtc} (${UiHelpers.timeAgoShort(post.createdUtc)} ago)",
                "Permalink" to post.permalink,
                "URL" to post.findUrl,
                "Hint" to post.postHint,
                "Flags" to listOf(
                    if (post.over18) "NSFW" else "",
                    if (post.spoiler) "spoiler" else "",
                    if (post.stickied) "stickied" else "",
                    if (post.archived) "archived" else "",
                    if (post.saved) "saved" else "",
                    if (post.hidden) "hidden" else "",
                    if (post.isRead) "read" else ""
                ).filter { it.isNotEmpty() }.joinToString(", "),
                "Crosspost parent" to post.crosspostParent,
                "Gilded" to post.gilded.toString()
            )
        )
    }

    /** Best single media URL to save for [post] ("" = nothing savable). */
    protected fun savableMediaUrl(post: RustPost): String = when {
        post.isGallery -> post.galleryItems.firstOrNull { it.url.isNotEmpty() }?.url ?: ""
        post.mediaVideoUrl.isNotEmpty() -> post.mediaVideoUrl
        post.isSelf -> ""
        else -> post.fullImageUrl.ifEmpty { post.displayImageUrl }
    }

    /** Download the post's media into the gallery (Pictures/Movies/RedReader). */
    protected fun saveMedia(post: RustPost) = saveMediaFromUrl(savableMediaUrl(post))

    /** Download [url] (post media or a comment's inline image/GIF) to the gallery. */
    protected fun saveMediaFromUrl(url: String) {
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

    /** Local-saved listing mode (logged-out Saved posts); see PostListingActivity. */
    protected open fun isLocalSavedMode(): Boolean = false

    protected fun toggleSave(post: RustPost) {
        val unsave = post.saved
        val index = posts.indexOf(post)
        val updated = post.copy(saved = !unsave)
        updated.isRead = post.isRead
        if (index >= 0) {
            posts[index] = updated
            postAdapter.posts = posts
            postAdapter.notifyItemChanged(index)
        }
        // Always mirror locally so Saved works without an account;
        // the Reddit API call only happens when logged in.
        Prefs.setLocalSavedPost(updated, !unsave)
        if (AccountManager.isLoggedIn()) {
            apiCall(
                block = { RedditApi.save(this, post.name, unsave); Unit },
                ui = { UiHelpers.toast(this, if (unsave) "Unsaved" else "Saved") },
                onError = { e -> UiHelpers.toast(this, e.message ?: "Save failed") }
            )
        } else {
            UiHelpers.toast(this, if (unsave) "Removed from local saves" else "Saved locally")
        }
    }

    protected fun hidePost(post: RustPost) {
        Prefs.hidePost(post.id)
        val index = posts.indexOf(post)
        if (index >= 0) {
            posts.removeAt(index)
            postAdapter.posts = posts
            postAdapter.notifyItemRemoved(index)
        }
        if (AccountManager.isLoggedIn()) {
            apiCall(
                block = { RedditApi.hide(this, post.name); Unit },
                ui = { },
                onError = { }
            )
        }
        UiHelpers.toast(this, "Post hidden")
    }

    protected fun openUserPosts(author: String) {
        if (author.isEmpty() || author == "[deleted]") return
        startActivity(PostListingActivity.userIntent(this, "user_posts", author, Prefs.userPostSort(this).first))
    }

    protected fun requireLogin(): Boolean {
        if (AccountManager.isLoggedIn()) return true
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Log in required")
            .setMessage("You need to log in to Reddit to do that.")
            .setPositiveButton("Log in") { _, _ ->
                startActivity(android.content.Intent(this, OAuthLoginActivity::class.java))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        return false
    }

    /** Menu for a long-press on an inline image/GIF inside a comment. */
    private fun showCommentMediaMenu(url: String, anchor: View) =
        UiHelpers.showInlineMediaMenu(this, anchor, url) { saveMediaFromUrl(url) }

    private fun showUserCommentMenu(comment: RustComment, anchor: View) {
        val popup = UiHelpers.popupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Copy text")
        if (comment.context.isNotEmpty()) popup.menu.add(0, 2, 0, "Open context")
        popup.menu.add(0, 3, 0, "u/${comment.author} (posts)")
        popup.menu.add(0, 4, 0, "Share")
        popup.menu.add(0, 5, 0, "Report")
        popup.menu.add(0, 6, 0, "Collapse thread")
        popup.menu.add(0, 7, 0, "Properties")
        if (ArchiveApi.isRemovedBody(comment.body) &&
            commentAdapter?.recoveredBody(comment.name) == null
        ) {
            popup.menu.add(0, 10, 0, "Recover from archive")
        }
        if (comment.author.isNotEmpty() && comment.author != "[deleted]") {
            val blocked = comment.author in Prefs.blockedUsers()
            popup.menu.add(
                0, 8, 0,
                if (blocked) "Unblock u/${comment.author}" else "Block u/${comment.author}"
            )
            popup.menu.add(0, 9, 0, "u/${comment.author} (profile)")
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> UiHelpers.copyToClipboard(
                    this, "comment",
                    commentAdapter?.recoveredBody(comment.name) ?: comment.body
                )
                2 -> LinkHandler.open(
                    this,
                    if (comment.context.startsWith("http")) comment.context
                    else "https://www.reddit.com${comment.context}"
                )
                3 -> openUserPosts(comment.author)
                4 -> UiHelpers.shareText(
                    this,
                    if (comment.context.startsWith("http")) comment.context
                    else "https://www.reddit.com${comment.context}"
                )
                5 -> reportThing(comment.name)
                6 -> commentAdapter?.collapseThread(comment)
                7 -> showCommentProperties(comment)
                10 -> recoverRemovedComment(comment) { recovered ->
                    commentAdapter?.applyRecoveredBody(comment, recovered.body)
                    UiHelpers.toast(this, "Recovered from ${recovered.source}")
                }
                8 -> UiHelpers.toggleBlockedUser(this, comment.author) { refreshComments() }
                9 -> UiHelpers.showUserProfileDialog(this, comment.author)
            }
            true
        }
        popup.show()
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
                "Edited" to comment.editedUtc.toString(),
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

    companion object {
        const val MENU_REFRESH = 1001
        const val MENU_SORT = 1002
        const val MENU_SORT_BASE = 1100
        const val MENU_TYPE = 1003
        const val MENU_TYPE_BASE = 1200
        const val MENU_HIDE_READ = 1004
    }
}
