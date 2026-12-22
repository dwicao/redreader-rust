package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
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
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.RustCore
import org.quantumbadger.redreader.RustPost
import org.quantumbadger.redreader.UiHelpers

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
    private val adapter = VideoAdapter()

    private var exoPlayer: ExoPlayer? = null
    private var currentPlayerView: PlayerView? = null
    private var currentPos = 0

    private val items = mutableListOf<RustPost>()
    private var afterCursor: String? = null
    private var fetchedCount = 0
    private var loadingBatch = false
    private var exhausted = false

    private data class VoteUi(val likes: String, val score: Long)
    private val voteState = mutableMapOf<String, VoteUi>()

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

        exoPlayer = ExoPlayer.Builder(this).build().also { player ->
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.addListener(playerListener)
        }
        loadBatch(first = true)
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

    /** Fetch listing pages until at least 8 videos are collected (or the
     *  listing ends); video density varies wildly per subreddit. */
    private fun loadBatch(first: Boolean) {
        if (loadingBatch || exhausted) return
        loadingBatch = true
        loadingBar.visibility = View.VISIBLE
        apiCall(
            block = {
                val collected = mutableListOf<RustPost>()
                var cursor = afterCursor
                var guard = 0
                while (collected.size < 8 && guard < 4) {
                    val parsed = RedditApi.fetchListing(
                        this@InfinityActivity, buildArgs(cursor ?: "", fetchedCount),
                        fresh = first && guard == 0
                    )
                    guard++
                    collected.addAll(parsed.posts.filter { UiHelpers.isInfinityVideo(it) })
                    fetchedCount += parsed.posts.size
                    cursor = parsed.after.ifEmpty { null }
                    if (cursor == null) break
                }
                collected to cursor
            },
            ui = { (videos, cursor) ->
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
            },
            onError = { e ->
                loadingBatch = false
                loadingBar.visibility = View.GONE
                UiHelpers.toast(this, "Failed to load videos: ${e.message}")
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
        val player = exoPlayer ?: return
        if (holder.playerView === currentPlayerView && pos == currentPos) return
        currentPlayerView?.player = null
        currentPlayerView = holder.playerView
        currentPos = pos
        val post = items[pos]
        val mediaItem = if (post.mediaDashUrl.isNotEmpty()) {
            MediaItem.Builder().setUri(post.mediaDashUrl)
                .setMimeType(MimeTypes.APPLICATION_MPD).build()
        } else {
            MediaItem.Builder().setUri(post.mediaVideoUrl.ifEmpty { post.findUrl }).build()
        }
        holder.playerView.player = player
        player.setMediaItem(mediaItem)
        player.volume = 1f
        player.playWhenReady = true
        player.prepare()
        holder.progress.visibility = View.VISIBLE
        holder.pauseIcon.visibility = View.GONE
        updateKeepScreen()
    }

    private fun updateKeepScreen() {
        val player = exoPlayer ?: return
        if (UiHelpers.videoKeepScreenOn(player.playWhenReady, player.playbackState)) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val holder = currentHolder()
            holder?.progress?.visibility =
                if (playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
            updateKeepScreen()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val holder = currentHolder()
            holder?.pauseIcon?.visibility = if (isPlaying) View.GONE else View.VISIBLE
            updateKeepScreen()
        }

        override fun onPlayerError(error: PlaybackException) {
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

    private fun applyVoteUi(holder: VideoHolder) {
        val post = holder.boundPost ?: return
        val state = voteStateFor(post)
        holder.upvoteButton.setImageResource(
            if (state.likes == "up") R.drawable.arrow_up_bold_orangered
            else R.drawable.arrow_up_bold_light
        )
        holder.downvoteButton.setImageResource(
            if (state.likes == "down") R.drawable.arrow_down_bold_periwinkle
            else R.drawable.arrow_down_bold_light
        )
        holder.upvoteCount.text = UiHelpers.scoreText(state.score)
    }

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
        exoPlayer?.pause()
    }

    override fun onDestroy() {
        exoPlayer?.release()
        exoPlayer = null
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
        val upvoteCount: TextView = itemView.findViewById(R.id.upvote_count)
        private val downvoteCount: TextView = itemView.findViewById(R.id.downvote_count)
        private val commentsCount: TextView = itemView.findViewById(R.id.comments_count)
        private val authorText: TextView = itemView.findViewById(R.id.author_text)
        private val metaText: TextView = itemView.findViewById(R.id.meta_text)
        private val flairText: TextView = itemView.findViewById(R.id.flair_text)
        private val titleText: TextView = itemView.findViewById(R.id.title_text)
        private val burstIcon: ImageView = itemView.findViewById(R.id.burst_icon)

        var boundPost: RustPost? = null

        private val tapDetector = GestureDetector(
            itemView.context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    this@InfinityActivity.togglePlay()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    this@InfinityActivity.doubleTapUpvote(this@VideoHolder)
                    return true
                }
            }
        )

        init {
            itemView.findViewById<View>(R.id.touch_layer).setOnTouchListener { _, event ->
                tapDetector.onTouchEvent(event)
                false
            }
            upvoteButton.setOnClickListener { boundPost?.let { vote(it, 1) } }
            downvoteButton.setOnClickListener { boundPost?.let { vote(it, -1) } }
            itemView.findViewById<View>(R.id.comments_button)
                .setOnClickListener { boundPost?.let { openPost(it) } }
            itemView.findViewById<View>(R.id.share_button)
                .setOnClickListener { boundPost?.let { sharePost(it) } }
            itemView.findViewById<View>(R.id.caption_block)
                .setOnClickListener { boundPost?.let { openPost(it) } }
        }

        fun bind(post: RustPost) {
            boundPost = post
            authorText.text = "@${post.author}"
            metaText.text = "r/${post.subreddit} • ${UiHelpers.timeAgoShort(post.createdUtc)}"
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
