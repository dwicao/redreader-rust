package org.quantumbadger.redreader.activities

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject
import org.quantumbadger.redreader.AccountManager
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
        list = findViewById(R.id.list)
        progress = findViewById(R.id.progress)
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
        UiHelpers.attachToolbarHideOnScroll(toolbar, list)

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
                val last = manager.findLastVisibleItemPositions(null).maxOrNull() ?: -1
                val first = manager.findFirstVisibleItemPositions(null)
                    .filter { it >= 0 }.minOrNull() ?: last
                lastVisible = last
                visibleCount = if (last >= first) last - first + 1 else 0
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
        // load, otherwise the SwipeRefresh spinner.
        if (posts.isEmpty() && commentRows.isEmpty()) {
            progress.visibility = View.VISIBLE
        } else {
            swipe.isRefreshing = showRefresh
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
                    nextAfter to pagePosts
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
                list.post { maybeLoadNextPage(list, fromChain = true) }
            },
            onError = { e ->
                emptyText.visibility = if (posts.isEmpty() && commentRows.isEmpty()) View.VISIBLE else View.GONE
                emptyText.text = e.message ?: "Failed to load"
            },
            onFinally = {
                loading = false
                swipe.isRefreshing = false
                progress.visibility = View.GONE
            }
        )
    }

    private fun applyReadFlags(pagePosts: List<RustPost>) {
        if (!Prefs.hideReadPosts(this)) {
            val readIds = Prefs.readPostIds()
            pagePosts.forEach { it.isRead = it.id in readIds }
        }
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
        }
        onListingMenu(menu)
        return true
    }

    /** Sort choices with the current one checked; shared by overflow + home selector. */
    protected fun buildSortMenuItems(menu: Menu) {
        menu.setGroupCheckable(8, true, true)
        listOf("best", "hot", "new", "rising", "controversial", "top", "gilded")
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
            in MENU_TYPE_BASE until MENU_TYPE_BASE + 16 -> {
                val values = listOf("all", "text", "image", "multi", "video", "gif", "link")
                Prefs.postTypeFilter = values.getOrNull(item.itemId - MENU_TYPE_BASE) ?: "all"
                refreshTitle()
                loadInitial(fresh = true)
                true
            }
            in MENU_SORT_BASE until MENU_SORT_BASE + 16 -> {
                val values = listOf("best", "hot", "new", "rising", "controversial", "top", "gilded")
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
        startActivity(
            CommentListingActivity.intent(
                this, post.subreddit.ifEmpty { null }, post.id, null,
                commentSortFor(post), post
            )
        )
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
            "confidence", "top", "new", "controversial", "old", "random", "qa", "live", "gilded"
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
            post.mediaVideoUrl.isNotEmpty() || post.isVideo ||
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
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> onPostClick(post)
                2 -> LinkHandler.open(this, post.findUrl)
                3 -> startActivity(AlbumListingActivity.intent(this, post = post))
                4 -> openImage(post)
                5 -> toggleSave(post)
                6 -> hidePost(post)
                7 -> UiHelpers.shareText(this, "https://www.reddit.com${post.permalink}")
                8 -> UiHelpers.copyToClipboard(this, "link", "https://www.reddit.com${post.permalink}")
                9 -> UiHelpers.copyToClipboard(this, "title", post.title)
                10 -> voteOnPost(post, 1)
                11 -> voteOnPost(post, -1)
                12 -> onSubredditClick(post.subreddit)
                13 -> openUserPosts(post.author)
                14 -> saveMedia(post)
                15 -> goToSubreddit(post.subreddit)
            }
            true
        }
        popup.show()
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
        startActivity(PostListingActivity.userIntent(this, "user_posts", author, Prefs.defaultPostSort(this).first))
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
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> UiHelpers.copyToClipboard(this, "comment", comment.body)
                2 -> LinkHandler.open(
                    this,
                    if (comment.context.startsWith("http")) comment.context
                    else "https://www.reddit.com${comment.context}"
                )
                3 -> openUserPosts(comment.author)
            }
            true
        }
        popup.show()
    }

    companion object {
        const val MENU_REFRESH = 1001
        const val MENU_SORT = 1002
        const val MENU_SORT_BASE = 1100
        const val MENU_TYPE = 1003
        const val MENU_TYPE_BASE = 1200
    }
}
