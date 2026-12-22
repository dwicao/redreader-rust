package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONObject
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.CrashLog
import org.quantumbadger.redreader.MediaSaver
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.RustCore
import org.quantumbadger.redreader.RustPost
import org.quantumbadger.redreader.UiHelpers
import kotlin.math.hypot

/**
 * Infinity Mode: fullscreen vertical video feed (TikTok/Shorts style)
 * over the currently selected feed + sort, filtered to video posts.
 * One ExoPlayer instance is re-attached to the visible page's
 * PlayerView as paging settles; videos autoplay and loop until swiped
 * away. Overlay rail (vote/comments/share) and caption block follow
 * the Shorts/TikTok layout: actions over the picture's right edge,
 * title/author/subreddit along the bottom.
 */
class InfinityActivity : BaseActivity() {

    private lateinit var recyclerView: RecyclerView
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var snapHelper: PagerSnapHelper
    private lateinit var loadingBar: ProgressBar
    private lateinit var emptyText: TextView
    private lateinit var backButton: ImageButton
    private lateinit var railToggleButton: ImageButton
    private var railVisible = false
    private lateinit var sortButton: TextView
    private lateinit var feedButton: TextView
    private val adapter = VideoAdapter()

    private var exoPlayer: ExoPlayer? = null
    private var currentPlayerView: PlayerView? = null
    private var currentPos = 0
    private var muted = false
    private var resumeOnReturn = false
    private var standbyPlayer: ExoPlayer? = null
    private var standbyPos = -1
    private var activeReady = false
    private val handler = Handler(Looper.getMainLooper())
    private var scrubbing = false

    private val items = mutableListOf<RustPost>()
    private var afterCursor: String? = null
    private var fetchedCount = 0
    private var loadingBatch = false
    private var loadToken = 0
    private var exhausted = false

    private data class VoteUi(val likes: String, val score: Long)
    private val voteState = mutableMapOf<String, VoteUi>()
    private val savedState = mutableMapOf<String, Boolean>()
    private val localSavedNames: Set<String> by lazy {
        Prefs.localSavedPosts().map { it.name }.toSet()
    }

    private var feedKind: String = "frontpage"
    private var feedSubreddit: String = ""
    private var sort: String = "hot"
    private var timeFilter: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_infinity)
        supportActionBar?.hide()
        feedKind = intent.getStringExtra(EXTRA_KIND) ?: "frontpage"
        feedSubreddit = intent.getStringExtra(EXTRA_SUBREDDIT) ?: ""
        sort = intent.getStringExtra(EXTRA_SORT) ?: "hot"
        timeFilter = intent.getStringExtra(EXTRA_TIME_FILTER) ?: ""
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

        recyclerView = findViewById(R.id.list)
        loadingBar = findViewById(R.id.loading)
        emptyText = findViewById(R.id.empty_text)
        backButton = findViewById(R.id.back_button)
        backButton.setOnClickListener { finish() }
        muted = Prefs.infinityMuted(this)
        railVisible = Prefs.infinityRailVisible(this)
        railToggleButton = findViewById(R.id.rail_toggle_button)
        applyRailTheme(railToggleButton)
        railToggleButton.setOnClickListener { toggleRailVisible() }
        sortButton = findViewById(R.id.sort_button)
        updateSortLabel()
        sortButton.setOnClickListener { showSortDialog() }
        feedButton = findViewById(R.id.feed_button)
        updateFeedLabel()
        feedButton.setOnClickListener { showFeedDialog() }
        applyTopTheme()

        layoutManager = LinearLayoutManager(this, LinearLayoutManager.VERTICAL, false)
        recyclerView.layoutManager = layoutManager
        recyclerView.adapter = adapter
        snapHelper = PagerSnapHelper()
        snapHelper.attachToRecyclerView(recyclerView)
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) return
                val snapView = snapHelper.findSnapView(layoutManager) ?: return
                val pos = layoutManager.getPosition(snapView)
                if (pos >= 0 && pos != currentPos) attachToPosition(pos)
                maybePaginate(pos)
            }
        })

        exoPlayer = buildPlayer()
        standbyPlayer = buildPlayer()
        loadBatch(first = true)
    }

    private fun buildPlayer(): ExoPlayer =
        ExoPlayer.Builder(this).build().also { player ->
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.addListener(makePlayerListener(player))
        }

    private fun buildArgs(after: String, count: Int): JSONObject =
        RustCore.call(
            "url.listing_args",
            JSONObject()
                .put("mode", feedKind)
                .put("subreddit", feedSubreddit)
                .put("sort", sort)
                .put("timeFilter", timeFilter)
                .put("after", after)
                .put("count", count)
                .put("limit", Prefs.postCount())
        ).optJSONObject("args") ?: JSONObject()

    /** Serde JSON parse failures (e.g. an HTML error page where JSON was
     *  expected) mean "nothing usable here", not a user-facing error. */
    private fun isParseErrorMessage(msg: String?): Boolean {
        if (msg == null) return false
        val markers = listOf(
            "expected value", "EOF", "trailing characters", "key must be",
            "control character", "expected ident"
        )
        return markers.any { msg.contains(it, ignoreCase = true) }
    }

    /** Fetch listing pages until at least 8 videos are collected (or the
     *  listing ends); video density varies wildly per subreddit. */
    private fun loadBatch(first: Boolean) {
        if (loadingBatch || exhausted) return
        val token = ++loadToken
        loadingBatch = true
        loadingBar.visibility = View.VISIBLE
        apiCall(
            block = {
                val collected = mutableListOf<RustPost>()
                var cursor = afterCursor
                var guard = 0
                var pageError: String? = null
                while (collected.size < 8 && guard < 4) {
                    try {
                        val args = buildArgs(cursor ?: "", fetchedCount)
                        val pagePosts: List<RustPost>
                        val pageAfter: String
                        if (feedKind == "combination") {
                            val (posts, after) = RedditApi.fetchPostListing(
                                this@InfinityActivity, args,
                                fresh = first && guard == 0
                            )
                            pagePosts = posts
                            pageAfter = after
                        } else {
                            val parsed = RedditApi.fetchListing(
                                this@InfinityActivity, args,
                                fresh = first && guard == 0
                            )
                            pagePosts = parsed.posts
                            pageAfter = parsed.after
                        }
                        guard++
                        val readIds = Prefs.readPostIds()
                        pagePosts.forEach { it.isRead = it.id in readIds }
                        val visible = UiHelpers.visiblePosts(
                            pagePosts, Prefs.hideReadPosts(this@InfinityActivity)
                        )
                        collected.addAll(visible.filter { UiHelpers.isInfinityVideo(it) })
                        fetchedCount += pagePosts.size
                        cursor = pageAfter.ifEmpty { null }
                        if (cursor == null) break
                    } catch (e: Exception) {
                        CrashLog.log(
                            "InfinityActivity",
                            "loadBatch page failed feed=$feedKind cursor=$cursor",
                            e
                        )
                        pageError = e.message ?: e.javaClass.simpleName
                        cursor = null
                        break
                    }
                }
                Triple(collected, cursor, pageError)
            },
            ui = { (videos, cursor, pageError) ->
                if (token != loadToken) return@apiCall
                loadingBatch = false
                loadingBar.visibility = View.GONE
                afterCursor = cursor
                if (cursor == null) exhausted = true
                if (videos.isNotEmpty()) {
                    val start = items.size
                    items.addAll(videos)
                    if (start == 0) adapter.notifyDataSetChanged()
                    else adapter.notifyItemRangeInserted(start, videos.size)
                }
                emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                if (first && items.isNotEmpty()) {
                    recyclerView.post { attachToPosition(0) }
                }
                if (pageError != null && items.isEmpty() && !isParseErrorMessage(pageError)) {
                    UiHelpers.toast(this, "Failed to load videos: $pageError")
                }
            },
            onError = { e ->
                if (token != loadToken) return@apiCall
                loadingBatch = false
                loadingBar.visibility = View.GONE
                if (!isParseErrorMessage(e.message)) {
                    UiHelpers.toast(this, "Failed to load videos: ${e.message}")
                }
            }
        )
    }

    private fun maybePaginate(pos: Int) {
        if (pos >= items.size - 3) loadBatch(first = false)
    }

    private fun currentHolder(): VideoHolder? =
        recyclerView.findViewHolderForAdapterPosition(currentPos) as? VideoHolder

    private fun attachToPosition(pos: Int) {
        if (pos !in items.indices) return
        val holder = recyclerView.findViewHolderForAdapterPosition(pos) as? VideoHolder
        if (holder == null) {
            // Not laid out yet (initial attach): retry next frame.
            recyclerView.post { attachToPosition(pos) }
            return
        }
        val current = exoPlayer ?: return
        if (holder.playerView === currentPlayerView && pos == currentPos) return
        currentPlayerView?.player = null
        currentPlayerView = holder.playerView
        currentPos = pos
        val post = items[pos]
        val standby = standbyPlayer
        val swapped = standby != null && standbyPos == pos
        var player = current
        if (swapped) {
            player = standby!!
            standbyPlayer = current
            standbyPos = -1
            exoPlayer = player
        }
        holder.playerView.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.CENTER
        )
        holder.playerView.player = player
        if (!swapped) {
            player.setMediaItem(mediaItemFor(post))
            player.prepare()
        } else if (player.playbackState == Player.STATE_IDLE) {
            player.prepare()
        }
        player.volume = if (muted) 0f else 1f
        player.playWhenReady = true
        activeReady = player.playbackState == Player.STATE_READY
        CrashLog.log(
            "InfinityActivity",
            "attach pos=$pos swapped=$swapped state=${player.playbackState} " +
                "standbyPos=$standbyPos"
        )
        holder.progress.visibility =
            if (player.playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
        holder.pauseIcon.visibility = View.GONE
        updateKeepScreen()
        post.isRead = true
        Prefs.markPostRead(post.id)
        startProgressUpdater()
        if (activeReady) maybePrepareNext()
    }

    private fun mediaItemFor(post: RustPost): MediaItem =
        if (post.mediaDashUrl.isNotEmpty()) {
            MediaItem.Builder().setUri(post.mediaDashUrl)
                .setMimeType(MimeTypes.APPLICATION_MPD).build()
        } else {
            MediaItem.Builder().setUri(post.mediaVideoUrl.ifEmpty { post.findUrl }).build()
        }

    /** Once the active video is ready, buffer the next one on the
     *  standby player so swiping to it starts instantly. */
    private fun maybePrepareNext() {
        if (!activeReady) return
        val nextPos = currentPos + 1
        if (nextPos !in items.indices) return
        if (standbyPos == nextPos) return
        val standby = standbyPlayer ?: return
        standby.setMediaItem(mediaItemFor(items[nextPos]))
        standby.volume = if (muted) 0f else 1f
        standby.playWhenReady = false
        standby.prepare()
        standbyPos = nextPos
    }

    private fun updateKeepScreen() {
        val player = exoPlayer ?: return
        if (UiHelpers.videoKeepScreenOn(player.playWhenReady, player.playbackState)) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /** Keeps the bottom seek slider tracking the attached player. */
    private val progressUpdater = object : Runnable {
        override fun run() {
            val player = exoPlayer
            val holder = currentHolder()
            if (player != null && holder != null && !scrubbing) {
                val duration = player.duration
                if (duration > 0) {
                    val maxMs = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    holder.seekBar.max = maxMs
                    holder.seekBar.progress =
                        player.currentPosition.coerceIn(0, duration).toInt()
                }
            }
            handler.postDelayed(this, 250)
        }
    }

    private fun startProgressUpdater() {
        handler.removeCallbacks(progressUpdater)
        handler.postDelayed(progressUpdater, 250)
    }

    private fun stopProgressUpdater() {
        handler.removeCallbacks(progressUpdater)
    }

    /** Per-player listener: only the active player's events may touch
     *  the UI; READY on the active player triggers standby preloading. */
    private fun makePlayerListener(owner: ExoPlayer): Player.Listener =
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (owner !== exoPlayer) return
                val holder = currentHolder()
                holder?.progress?.visibility =
                    if (playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (playbackState == Player.STATE_READY) {
                    activeReady = true
                    maybePrepareNext()
                }
                updateKeepScreen()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (owner !== exoPlayer) return
                val holder = currentHolder()
                holder?.pauseIcon?.visibility =
                    if (isPlaying) View.GONE else View.VISIBLE
                updateKeepScreen()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (owner !== exoPlayer) {
                    standbyPos = -1
                    CrashLog.log("InfinityActivity", "standby playback error", error)
                    return
                }
                CrashLog.log("InfinityActivity", "playback error at $currentPos", error)
                currentHolder()?.progress?.visibility = View.GONE
                val next = currentPos + 1
                if (next < items.size) {
                    recyclerView.smoothScrollToPosition(next)
                }
            }
        }

    private fun voteStateFor(post: RustPost): VoteUi =
        voteState.getOrPut(post.name) { VoteUi(post.likes, post.score) }

    /** Rail/top icons are drawn semi-transparent over the video:
     *  light glyphs on dark theme, dark glyphs on light theme. */
    private fun themeIconTint(): PorterDuffColorFilter =
        PorterDuffColorFilter(
            if (Prefs.isDarkTheme(this)) Color.argb(205, 255, 255, 255)
            else Color.argb(205, 0, 0, 0),
            PorterDuff.Mode.SRC_IN
        )

    private fun ringBackground(): Int =
        if (Prefs.isDarkTheme(this)) R.drawable.bg_rail_chip_dark
        else R.drawable.bg_rail_chip_light

    private fun pillBackground(): Int =
        if (Prefs.isDarkTheme(this)) R.drawable.bg_infinity_top_chip_dark
        else R.drawable.bg_infinity_top_chip_light

    private fun applyRailTheme(button: ImageButton) {
        button.colorFilter = themeIconTint()
        button.setBackgroundResource(ringBackground())
    }

    /** Top controls (back/feed/sort) are plain themed glyphs/text over
     *  the video with a contrasting text shadow for legibility. */
    private fun applyTopTheme() {
        val dark = Prefs.isDarkTheme(this)
        backButton.colorFilter = themeIconTint()
        backButton.setBackgroundResource(ringBackground())
        feedButton.setBackgroundResource(pillBackground())
        sortButton.setBackgroundResource(pillBackground())
        val textColor = if (dark) Color.WHITE else Color.parseColor("#DE000000")
        feedButton.setTextColor(textColor)
        sortButton.setTextColor(textColor)
        val shadowColor = if (dark) Color.BLACK else Color.WHITE
        feedButton.setShadowLayer(4f, 0f, 1f, shadowColor)
        sortButton.setShadowLayer(4f, 0f, 1f, shadowColor)
    }

    private fun toggleMute() {
        muted = !muted
        Prefs.setInfinityMuted(this, muted)
        exoPlayer?.volume = if (muted) 0f else 1f
        currentHolder()?.let { applyMuteIcon(it) }
    }

    private fun applyMuteIcon(holder: VideoHolder) {
        holder.muteButton.setImageResource(
            if (muted) R.drawable.ic_volume_off_white_24dp
            else R.drawable.ic_volume_up_white_24dp
        )
    }

    private fun toggleRailVisible() {
        railVisible = !railVisible
        Prefs.setInfinityRailVisible(this, railVisible)
        val first = layoutManager.findFirstVisibleItemPosition()
        val last = layoutManager.findLastVisibleItemPosition()
        for (pos in first..last) {
            val holder =
                recyclerView.findViewHolderForAdapterPosition(pos) as? VideoHolder
            holder?.railContainer?.visibility =
                if (railVisible) View.VISIBLE else View.GONE
        }
    }

    private fun applyVoteUi(holder: VideoHolder) {
        val post = holder.boundPost ?: return
        val state = voteStateFor(post)
        holder.upvoteButton.setImageResource(
            if (state.likes == "up") R.drawable.arrow_up_bold_orangered
            else R.drawable.arrow_up_bold_dark
        )
        holder.upvoteButton.colorFilter =
            if (state.likes == "up") null else themeIconTint()
        holder.downvoteButton.setImageResource(
            if (state.likes == "down") R.drawable.arrow_down_bold_periwinkle
            else R.drawable.arrow_down_bold_dark
        )
        holder.downvoteButton.colorFilter =
            if (state.likes == "down") null else themeIconTint()
        holder.upvoteCount.text = UiHelpers.scoreText(state.score)
        holder.countsText.text = countsLabel(state.score, post.numComments)
    }

    private fun countsLabel(score: Long, numComments: Int): String =
        "${UiHelpers.scoreText(score)} upvotes \u2022 " +
            "${UiHelpers.scoreText(numComments.toLong())} comments"

    private fun vote(post: RustPost, tappedDir: Int) {
        if (!AccountManager.isLoggedIn()) {
            UiHelpers.toast(this, "Login required to vote")
            return
        }
        val before = voteStateFor(post)
        val newDir = UiHelpers.voteToggle(before.likes, tappedDir)
        val updated = VoteUi(
            likes = when (newDir) {
                1 -> "up"
                -1 -> "down"
                else -> "none"
            },
            score = before.score + UiHelpers.voteDelta(before.likes, newDir)
        )
        voteState[post.name] = updated
        refreshPostUi(post)
        apiCall(
            block = { RedditApi.vote(this@InfinityActivity, post.name, newDir) },
            ui = {},
            onError = { e ->
                voteState[post.name] = before
                refreshPostUi(post)
                UiHelpers.toast(this, "Vote failed: ${e.message}")
            }
        )
    }

    private fun refreshPostUi(post: RustPost) {
        val holder = currentHolder()
        if (holder?.boundPost?.name == post.name) applyVoteUi(holder)
    }

    private fun openPost(post: RustPost) {
        startActivity(
            CommentListingActivity.intent(this, post.subreddit, post.id, null, null, post)
        )
    }

    private fun sharePost(post: RustPost) {
        val url = if (post.permalink.startsWith("http")) post.permalink
        else "https://www.reddit.com" + post.permalink
        UiHelpers.shareText(this, url)
    }

    private fun savedStateFor(post: RustPost): Boolean =
        savedState.getOrPut(post.name) { post.saved || post.name in localSavedNames }

    private fun applySaveUi(holder: VideoHolder) {
        val post = holder.boundPost ?: return
        val saved = savedStateFor(post)
        holder.savePostButton.setImageResource(
            if (saved) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark_outline
        )
        holder.savePostButton.colorFilter =
            if (saved) PorterDuffColorFilter(Color.parseColor("#FF4500"), PorterDuff.Mode.SRC_IN)
            else themeIconTint()
    }

    /** Mirrors ListingActivity.toggleSave: local save always, Reddit save
     *  only when logged in. */
    private fun toggleSavePost(post: RustPost) {
        val nowSaved = !savedStateFor(post)
        savedState[post.name] = nowSaved
        Prefs.setLocalSavedPost(post, nowSaved)
        currentHolder()?.let { if (it.boundPost?.name == post.name) applySaveUi(it) }
        if (AccountManager.isLoggedIn()) {
            apiCall(
                block = { RedditApi.save(this, post.name, !nowSaved); Unit },
                ui = { UiHelpers.toast(this, if (nowSaved) "Saved" else "Unsaved") },
                onError = { e -> UiHelpers.toast(this, e.message ?: "Save failed") }
            )
        } else {
            UiHelpers.toast(
                this,
                if (nowSaved) "Saved locally" else "Removed from local saves"
            )
        }
    }

    private fun saveMedia(post: RustPost) {
        val url = post.mediaVideoUrl.ifEmpty { post.findUrl }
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
                    if (ok) "Saved to gallery (RedReader)" else "Save failed"
                )
            },
            onError = { e -> UiHelpers.toast(this, e.message ?: "Save failed") }
        )
    }

    private fun sortLabelFor(sortValue: String, tf: String): String = when (sortValue) {
        "best" -> getString(R.string.sort_posts_best)
        "hot" -> getString(R.string.sort_posts_hot)
        "new" -> getString(R.string.sort_posts_new)
        "rising" -> getString(R.string.sort_posts_rising)
        "controversial" -> getString(R.string.sort_posts_controversial)
        "top" -> when (tf) {
            "hour" -> getString(R.string.sort_posts_top_hour)
            "day" -> getString(R.string.sort_posts_top_today)
            "week" -> getString(R.string.sort_posts_top_week)
            "month" -> getString(R.string.sort_posts_top_month)
            "year" -> getString(R.string.sort_posts_top_year)
            "all" -> getString(R.string.sort_posts_top_all)
            else -> getString(R.string.sort_posts_top)
        }
        else -> sortValue.replaceFirstChar { it.uppercase() }
    }

    private fun updateSortLabel() {
        sortButton.text = sortLabelFor(sort, timeFilter)
    }

    private fun showSortDialog() {
        val values = listOf("best", "hot", "new", "rising", "controversial", "top")
        val labels = values.map { sortLabelFor(it, "") }.toTypedArray()
        val checked = values.indexOf(sort).coerceAtLeast(0)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Sort by")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                val chosen = values[which]
                if (chosen == "top" || chosen == "controversial") {
                    showTimeFilterDialog(chosen)
                } else {
                    applySort(chosen, "")
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showTimeFilterDialog(baseSort: String) {
        val options = listOf("hour", "day", "week", "month", "year", "all")
        val checked = if (baseSort == sort) options.indexOf(timeFilter).coerceAtLeast(0) else 0
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Time filter")
            .setSingleChoiceItems(options.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                applySort(baseSort, options[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Reloads the feed from page zero with the current kind/sort,
     *  discarding any in-flight batch from the previous parameters. */
    private fun resetFeed() {
        loadToken++
        items.clear()
        afterCursor = null
        fetchedCount = 0
        loadingBatch = false
        exhausted = false
        currentPos = 0
        stopProgressUpdater()
        exoPlayer?.stop()
        standbyPlayer?.stop()
        standbyPos = -1
        activeReady = false
        currentPlayerView?.player = null
        currentPlayerView = null
        adapter.notifyDataSetChanged()
        recyclerView.scrollToPosition(0)
        emptyText.visibility = View.GONE
        loadBatch(first = true)
    }

    /** Switches the feed to a new sort/time filter from the first page.
     *  Session-only, like sort changes in the listing activities. */
    private fun applySort(newSort: String, newTimeFilter: String) {
        if (newSort == sort && newTimeFilter == timeFilter) return
        sort = newSort
        timeFilter = newTimeFilter
        updateSortLabel()
        resetFeed()
    }

    private fun updateFeedLabel() {
        feedButton.text = when (feedKind) {
            "popular" -> "Popular"
            "all" -> "r/all"
            "subreddit" -> "r/$feedSubreddit"
            "combination" -> Prefs.customSubreddits()
                .firstOrNull { it.subreddits == feedSubreddit }?.name
                ?: "r/${feedSubreddit.substringBefore(",")}"
            else -> "Frontpage"
        }
    }

    private fun showFeedDialog() {
        val customs = Prefs.customSubreddits()
        val labels = mutableListOf("Frontpage", "Popular", "r/all")
        customs.forEach { labels.add(it.name) }
        labels.add("Go to subreddit…")
        val checked = when (feedKind) {
            "frontpage" -> 0
            "popular" -> 1
            "all" -> 2
            "combination" -> {
                val idx = customs.indexOfFirst { it.subreddits == feedSubreddit }
                if (idx >= 0) 3 + idx else -1
            }
            else -> -1
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Feed")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> applyFeed("frontpage", "")
                    1 -> applyFeed("popular", "")
                    2 -> applyFeed("all", "")
                    labels.lastIndex -> showGoToSubredditDialog()
                    else -> applyFeed("combination", customs[which - 3].subreddits)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showGoToSubredditDialog() {
        val input = android.widget.EditText(this).apply {
            hint = "Subreddit name (e.g. android)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Go to subreddit")
            .setView(input)
            .setPositiveButton("Open") { _, _ ->
                val name = input.text.toString().trim()
                    .removePrefix("r/")
                    .removePrefix("/")
                    .substringBefore("/")
                    .trim()
                if (name.isNotEmpty()) applyFeed("subreddit", name)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Switches the feed source; the chosen sort is kept. Session-only:
     *  the home feed selection is untouched. */
    private fun applyFeed(newKind: String, newSubreddit: String) {
        if (newKind == feedKind && newSubreddit == feedSubreddit) return
        feedKind = newKind
        feedSubreddit = newSubreddit
        updateFeedLabel()
        resetFeed()
    }

    private fun togglePlay() {
        val player = exoPlayer ?: return
        if (player.isPlaying) {
            player.pause()
        } else {
            player.playWhenReady = true
            player.play()
        }
        updateKeepScreen()
    }

    /** TikTok-style double-tap: burst animation + upvote (once). */
    private fun doubleTapUpvote(holder: VideoHolder) {
        holder.showBurst()
        val post = holder.boundPost ?: return
        if (voteStateFor(post).likes != "up") vote(post, 1)
    }

    override fun onPause() {
        super.onPause()
        resumeOnReturn = exoPlayer?.isPlaying == true
        exoPlayer?.pause()
        stopProgressUpdater()
    }

    override fun onResume() {
        super.onResume()
        if (resumeOnReturn) {
            resumeOnReturn = false
            exoPlayer?.let { player ->
                player.playWhenReady = true
                player.play()
            }
            updateKeepScreen()
        }
        startProgressUpdater()
    }

    override fun onDestroy() {
        exoPlayer?.release()
        exoPlayer = null
        standbyPlayer?.release()
        standbyPlayer = null
        super.onDestroy()
    }

    private inner class VideoAdapter : RecyclerView.Adapter<VideoHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VideoHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_infinity_video, parent, false)
            return VideoHolder(view)
        }

        override fun onBindViewHolder(holder: VideoHolder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size
    }

    private inner class VideoHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val playerView: PlayerView = itemView.findViewById(R.id.player_view)
        val progress: ProgressBar = itemView.findViewById(R.id.progress)
        val pauseIcon: ImageView = itemView.findViewById(R.id.pause_icon)
        val upvoteButton: ImageButton = itemView.findViewById(R.id.upvote_button)
        val downvoteButton: ImageButton = itemView.findViewById(R.id.downvote_button)
        val commentsButton: ImageButton = itemView.findViewById(R.id.comments_button)
        val shareButton: ImageButton = itemView.findViewById(R.id.share_button)
        val savePostButton: ImageButton = itemView.findViewById(R.id.save_post_button)
        val saveMediaButton: ImageButton = itemView.findViewById(R.id.save_media_button)
        val muteButton: ImageButton = itemView.findViewById(R.id.mute_button)
        val railContainer: View = itemView.findViewById(R.id.rail_container)
        val seekBar: SeekBar = itemView.findViewById(R.id.seek_bar)
        val upvoteCount: TextView = itemView.findViewById(R.id.upvote_count)
        private val downvoteCount: TextView = itemView.findViewById(R.id.downvote_count)
        private val commentsCount: TextView = itemView.findViewById(R.id.comments_count)
        private val authorText: TextView = itemView.findViewById(R.id.author_text)
        private val metaText: TextView = itemView.findViewById(R.id.meta_text)
        val countsText: TextView = itemView.findViewById(R.id.counts_text)
        private val flairText: TextView = itemView.findViewById(R.id.flair_text)
        private val titleText: TextView = itemView.findViewById(R.id.title_text)
        private val burstIcon: ImageView = itemView.findViewById(R.id.burst_icon)

        var boundPost: RustPost? = null

        init {
            // Manual tap detection: GestureDetector's delayed single-tap
            // confirmation proved unreliable through RecyclerView dispatch
            // (listener returning false + scroll interception). A tap is a
            // quick press within touch slop; single tap toggles play after
            // a short confirmation delay, a second tap in that window is a
            // double-tap (upvote burst). Movement beyond slop is handed
            // back to the RecyclerView so paging still works, and DOWN is
            // consumed so the stream is not stolen mid-tap.
            val touchLayer = itemView.findViewById<View>(R.id.touch_layer)
            var downTime = 0L
            var downX = 0f
            var downY = 0f
            var lastTapUpTime = 0L
            var pendingSingle: Runnable? = null
            touchLayer.setOnTouchListener { v, event ->
                val slopPx = 24f * v.resources.displayMetrics.density
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downTime = event.eventTime
                        downX = event.x
                        downY = event.y
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (hypot(event.x - downX, event.y - downY) > slopPx) {
                            pendingSingle?.let { v.removeCallbacks(it) }
                            pendingSingle = null
                            false
                        } else {
                            true
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        val isTap = event.eventTime - downTime <= 300 &&
                            hypot(event.x - downX, event.y - downY) <= slopPx
                        if (!isTap) {
                            false
                        } else {
                            val now = event.eventTime
                            if (now - lastTapUpTime <= 300) {
                                pendingSingle?.let { v.removeCallbacks(it) }
                                pendingSingle = null
                                lastTapUpTime = 0L
                                this@InfinityActivity.doubleTapUpvote(this@VideoHolder)
                            } else {
                                lastTapUpTime = now
                                val confirm = Runnable {
                                    this@InfinityActivity.togglePlay()
                                    lastTapUpTime = 0L
                                }
                                pendingSingle = confirm
                                v.postDelayed(confirm, 280)
                            }
                            true
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        pendingSingle?.let { v.removeCallbacks(it) }
                        pendingSingle = null
                        lastTapUpTime = 0L
                        false
                    }
                    else -> false
                }
            }
            upvoteButton.setOnClickListener { boundPost?.let { vote(it, 1) } }
            downvoteButton.setOnClickListener { boundPost?.let { vote(it, -1) } }
            commentsButton.setOnClickListener { boundPost?.let { openPost(it) } }
            shareButton.setOnClickListener { boundPost?.let { sharePost(it) } }
            savePostButton.setOnClickListener { boundPost?.let { toggleSavePost(it) } }
            saveMediaButton.setOnClickListener { boundPost?.let { saveMedia(it) } }
            muteButton.setOnClickListener { toggleMute() }
            itemView.findViewById<View>(R.id.caption_block)
                .setOnClickListener { boundPost?.let { openPost(it) } }
            seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    sb: SeekBar, progress: Int, fromUser: Boolean
                ) {
                }

                override fun onStartTrackingTouch(sb: SeekBar) {
                    scrubbing = true
                }

                override fun onStopTrackingTouch(sb: SeekBar) {
                    scrubbing = false
                    exoPlayer?.seekTo(sb.progress.toLong())
                }
            })
        }

        fun bind(post: RustPost) {
            boundPost = post
            authorText.text = "@${post.author}"
            metaText.text = "r/${post.subreddit} • ${UiHelpers.timeAgoShort(post.createdUtc)}"
            countsText.text = countsLabel(post.score, post.numComments)
            if (post.linkFlairText.isNotEmpty()) {
                flairText.visibility = View.VISIBLE
                flairText.text = post.linkFlairText
            } else {
                flairText.visibility = View.GONE
            }
            titleText.text = post.title
            commentsCount.text = UiHelpers.scoreText(post.numComments.toLong())
            downvoteCount.visibility = View.GONE
            burstIcon.animate().cancel()
            burstIcon.alpha = 0f
            burstIcon.scaleX = 1f
            burstIcon.scaleY = 1f
            pauseIcon.visibility = View.GONE
            progress.visibility = View.GONE
            seekBar.max = 100
            seekBar.progress = 0
            // Theme-compliant rail: semi-transparent themed icon tints
            // over the video, inside transparent ring button outlines.
            val dark = Prefs.isDarkTheme(itemView.context)
            val tint = themeIconTint()
            val ring = ringBackground()
            upvoteButton.setBackgroundResource(ring)
            downvoteButton.setBackgroundResource(ring)
            commentsButton.setBackgroundResource(ring)
            shareButton.setBackgroundResource(ring)
            savePostButton.setBackgroundResource(ring)
            saveMediaButton.setBackgroundResource(ring)
            muteButton.setBackgroundResource(ring)
            commentsButton.colorFilter = tint
            shareButton.colorFilter = tint
            saveMediaButton.colorFilter = tint
            muteButton.colorFilter = tint
            applyMuteIcon(this)
            railContainer.visibility = if (railVisible) View.VISIBLE else View.GONE
            val countColor = if (dark) Color.argb(217, 255, 255, 255)
                else Color.argb(217, 0, 0, 0)
            upvoteCount.setTextColor(countColor)
            commentsCount.setTextColor(countColor)
            applySaveUi(this)
            applyVoteUi(this)
        }

        fun showBurst() {
            burstIcon.animate().cancel()
            burstIcon.alpha = 1f
            burstIcon.scaleX = 0.4f
            burstIcon.scaleY = 0.4f
            burstIcon.animate()
                .scaleX(1.4f).scaleY(1.4f).alpha(0f)
                .setDuration(450).start()
        }
    }

    companion object {
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_SUBREDDIT = "subreddit"
        private const val EXTRA_SORT = "sort"
        private const val EXTRA_TIME_FILTER = "timeFilter"

        fun intent(
            context: Context, kind: String, subreddit: String, sort: String, timeFilter: String
        ): Intent = Intent(context, InfinityActivity::class.java).apply {
            putExtra(EXTRA_KIND, kind)
            putExtra(EXTRA_SUBREDDIT, subreddit)
            putExtra(EXTRA_SORT, sort)
            putExtra(EXTRA_TIME_FILTER, timeFilter)
        }
    }
}
