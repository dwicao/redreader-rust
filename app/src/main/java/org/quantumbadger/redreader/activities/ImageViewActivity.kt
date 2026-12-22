package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import android.graphics.Matrix
import android.graphics.PointF
import android.os.Bundle
import android.view.Choreographer
import android.view.GestureDetector
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import kotlin.math.abs
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.CrashLog
import org.quantumbadger.redreader.ImageLoader
import org.json.JSONObject
import org.quantumbadger.redreader.LinkHandler
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RustCore
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.UiHelpers

/**
 * Full-screen media viewer with pinch-zoom/pan, double-tap reset and
 * horizontal slide between gallery pages (port of ImageViewActivity;
 * animated GIFs and videos play in a WebView HTML5 player).
 */
class ImageViewActivity : BaseActivity() {

    private lateinit var imageView: ImageView
    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar
    private lateinit var counterView: TextView
    private lateinit var playerView: PlayerView
    private lateinit var prevButton: ImageButton
    private lateinit var nextButton: ImageButton
    private var exoPlayer: ExoPlayer? = null
    private var dashUrlExtra: String = ""
    private var initialIndex: Int = 0

    private var imageUrl: String = ""
    private var title: String = ""

    /** All pages of a gallery post (single-item list for plain media). */
    private var galleryUrls: List<String> = emptyList()
    private var currentIndex: Int = 0

    private val matrix = Matrix()
    private val displayMatrix = Matrix()
    private var scale = 1f
    private var pan = PointF(0f, 0f)
    private var barsVisible = true

    /** One-finger pan (both axes) stays locked until the user zooms in
     *  once (pinch or double-tap); never reset by page changes within
     *  this session. Before that, a drag must not shift the image at
     *  all — it is gesture-navigation territory. */
    private var hasZoomedOnce = false

    /** While a video page is shown, playback state owns the
     *  keep-screen-on flag; otherwise the global pref applies. */
    private var videoKeepActive = false
    private var webVideoPlaying = false

    /** Video pinch/pan transform state (reset on every video page). */
    private var videoScale = 1f
    private var videoPan = PointF(0f, 0f)
    private var videoPanMode = 0
    private val videoLastTouch = PointF()

    /** WebView transform coalescing: motion events only mark dirty; one
     *  evaluateJavascript per frame sends the latest state. */
    private var videoTransformDirty = false
    private var videoFrameScheduled = false
    private val videoFrameCallback = Choreographer.FrameCallback {
        videoFrameScheduled = false
        if (videoTransformDirty) {
            videoTransformDirty = false
            applyVideoTransformToWeb()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_image)
        imageUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        supportActionBar?.title = title.takeIf { it.isNotEmpty() } ?: "Image"
        supportActionBar?.hide()

        imageView = findViewById(R.id.image)
        webView = findViewById(R.id.webview)
        progress = findViewById(R.id.progress)
        counterView = findViewById(R.id.counter)
        playerView = findViewById(R.id.player_view)
        prevButton = findViewById(R.id.prev_button)
        nextButton = findViewById(R.id.next_button)
        prevButton.setOnClickListener { goToPage(currentIndex - 1) }
        nextButton.setOnClickListener { goToPage(currentIndex + 1) }
        // No long-press menu in the viewer: a hold (or a hold starting
        // at the screen edge) must never steal the gesture-nav back
        // swipe or pop a menu over the media. Actions live in the
        // tap-to-show toolbar menu instead. Consume silently so the
        // underlying views do not show their own long-press UI either.
        playerView.setOnLongClickListener { true }
        // Video pinch/pan, observe-only: controller taps still work.
        playerView.setOnTouchListener { _, event ->
            handleVideoTouch(event)
            false
        }
        dashUrlExtra = intent.getStringExtra(EXTRA_DASH_URL).orEmpty()

        val passedUrls = intent.getStringArrayListExtra(EXTRA_URLS)
            ?.filter { it.isNotEmpty() }.orEmpty()
        galleryUrls = if (passedUrls.isNotEmpty()) passedUrls else listOf(imageUrl)
        currentIndex = UiHelpers.clampGalleryIndex(
            intent.getIntExtra(EXTRA_INDEX, 0), galleryUrls.size
        )
        initialIndex = currentIndex

        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

        if (galleryUrls.all { it.isEmpty() }) {
            UiHelpers.toast(this, "No image URL")
            finish()
            return
        }
        loadCurrentItem()
    }

    /**
     * Show the gallery page at [currentIndex], dispatching by media kind.
     * Single-media intents are a one-page gallery.
     */
    private fun loadCurrentItem() {
        val url = galleryUrls.getOrNull(currentIndex) ?: imageUrl
        imageUrl = url
        progress.visibility = View.VISIBLE
        updateCounter()
        // A DASH manifest extra means this page is a video regardless of
        // how the page URL classifies (e.g. a reddit.com .../player page
        // URL is neither .mp4 nor .webm and would fall through to the
        // bitmap path, which cannot decode it).
        if (currentIndex == initialIndex && dashUrlExtra.isNotEmpty()) {
            CrashLog.log(
                "ImageViewActivity",
                "dash dispatch url=$url dash=$dashUrlExtra"
            )
            showVideo()
            return
        }
        when (UiHelpers.mediaKindForUrl(url)) {
            "video" -> showVideo()
            "gif" -> showGif()
            else -> showBitmap()
        }
    }

    private fun updateCounter() {
        val multi = galleryUrls.size > 1
        counterView.text = UiHelpers.galleryIndicator(currentIndex, galleryUrls.size)
        counterView.visibility = if (multi) View.VISIBLE else View.GONE
        val showNav = multi && Prefs.imageViewerFloatingToolbar(this)
        prevButton.visibility = if (showNav) View.VISIBLE else View.GONE
        nextButton.visibility = if (showNav) View.VISIBLE else View.GONE
        prevButton.isEnabled = currentIndex > 0
        prevButton.alpha = if (currentIndex > 0) 1f else 0.35f
        nextButton.isEnabled = currentIndex < galleryUrls.size - 1
        nextButton.alpha = if (currentIndex < galleryUrls.size - 1) 1f else 0.35f
    }

    /** Stop any WebView playback so a previous page cannot keep sounding. */
    private fun stopWebView() {
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.visibility = View.GONE
    }

    private fun goToPage(index: Int): Boolean {
        val clamped = UiHelpers.clampGalleryIndex(index, galleryUrls.size)
        if (clamped == currentIndex) return false
        currentIndex = clamped
        scale = 1f
        loadCurrentItem()
        return true
    }

    /**
     * Horizontal fling to change gallery page. Engages at natural zoom
     * and zoomed-out (scale <= 1); while zoomed in it stays pan-only so
     * pinch/pan gestures are never stolen (buttons still page there).
     */
    private fun handleGalleryFling(
        e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float
    ): Boolean {
        if (galleryUrls.size <= 1 || scale > 1f) return false
        val startX = e1?.x ?: return false
        // Fling classification (distance/angle/velocity) lives in Rust.
        val page = RustCore.call(
            "viewer.swipe_page",
            JSONObject()
                .put("dx", (e2.x - startX).toDouble())
                .put("dy", (e2.y - e1.y).toDouble())
                .put("velocityX", velocityX.toDouble())
        ).optInt("page")
        if (page == 0) return false
        return goToPage(currentIndex + page)
    }

    /** Fling detector fed from the WebView (without consuming touches). */
    private val webFlingDetector: GestureDetector by lazy {
        GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onFling(
                    e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float
                ): Boolean = handleGalleryFling(e1, e2, velocityX, velocityY)
            }
        )
    }

    private fun attachWebFling() {
        webView.setOnTouchListener { _, event ->
            webFlingDetector.onTouchEvent(event)
            false
        }
    }

    /** Pinch detector for video surfaces (observe-only; see handleVideoTouch). */
    private val videoScaleDetector by lazy {
        ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    videoScale = UiHelpers.gatedVideoScale(
                        hasZoomedOnce, videoScale, detector.scaleFactor
                    )
                    if (videoScale > 1f) hasZoomedOnce = true
                    videoPanMode = 2
                    applyVideoTransform()
                    return true
                }
            }
        )
    }

    /** Double-tap detector for video surfaces (reset transform). */
    private val videoGestureDetector by lazy {
        GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    resetVideoTransform()
                    return true
                }
            }
        )
    }

    /** Feed one touch event to the video pinch/pan detectors. Callers
     *  keep returning false so the surfaces' own handling (controller
     *  taps, native controls) is never consumed. */
    private fun handleVideoTouch(event: MotionEvent) {
        videoScaleDetector.onTouchEvent(event)
        videoGestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                videoLastTouch.set(event.x, event.y)
                videoPanMode = 1
            }
            MotionEvent.ACTION_MOVE -> {
                if (videoPanMode == 1 && event.pointerCount == 1) {
                    val (dx, dy) = UiHelpers.gatedPanDelta(
                        hasZoomedOnce, event.x - videoLastTouch.x, event.y - videoLastTouch.y
                    )
                    videoPan.x += dx
                    videoPan.y += dy
                    applyVideoTransform()
                    videoLastTouch.set(event.x, event.y)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Pinch ending with one finger remaining: resume panning
                // from that finger instead of staying dead until the
                // next touch down.
                if (videoPanMode == 2 && event.pointerCount == 2) {
                    val remaining = if (event.actionIndex == 0) 1 else 0
                    videoLastTouch.set(event.getX(remaining), event.getY(remaining))
                    videoPanMode = 1
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> videoPanMode = 0
        }
    }

    /** WebView video touch: gallery fling plus pinch/pan transform. */
    private fun attachVideoWebTouch() {
        webView.setOnTouchListener { _, event ->
            webFlingDetector.onTouchEvent(event)
            handleVideoTouch(event)
            false
        }
    }

    private var videoErrorHandled = false
    private var mediaErrorHandled = false

    /** JS bridge: media-element errors from the video page. */
    private inner class VideoBridge {
        @JavascriptInterface
        fun onVideoEvent(msg: String) {
            val isError = msg.startsWith("MEDIA_ERR") || msg.startsWith("JS_ERROR") ||
                msg.startsWith("AUDIO_ERR")
            if (isError) {
                android.util.Log.e("ImageViewActivity", "Video JS: $msg")
            } else {
                android.util.Log.d("ImageViewActivity", "Video JS: $msg")
            }
            when (msg) {
                "PLAY" -> runOnUiThread {
                    webVideoPlaying = true
                    applyKeepScreenOn()
                }
                "PAUSE", "ENDED" -> runOnUiThread {
                    webVideoPlaying = false
                    applyKeepScreenOn()
                }
            }
            // AUDIO_ERR is log-only (silent-source videos are legitimate);
            // only a video-element failure gets the verbose dialog.
            if (msg.startsWith("MEDIA_ERR")) {
                runOnUiThread { showMediaError(msg) }
            }
        }
    }

    /** Verbose dialog for an HTML5 media-element failure (deduped per page). */
    private fun showMediaError(jsDetail: String) {
        if (mediaErrorHandled || isFinishing || isDestroyed) return
        mediaErrorHandled = true
        progress.visibility = View.GONE
        val detail = buildString {
            append("URL: ").append(imageUrl).append("\n\n")
            append(jsDetail).append("\n\n")
            append("Media error codes: 1=aborted 2=network 3=decode 4=source-not-supported")
        }
        android.util.Log.e("ImageViewActivity", "Video media failed\n$detail")
        org.quantumbadger.redreader.CrashLog.log("ImageViewActivity", detail)
        androidx.appcompat.app.AlertDialog.Builder(this@ImageViewActivity)
            .setTitle("Video failed to play")
            .setMessage(detail)
            .setPositiveButton("Open in browser") { _, _ ->
                UiHelpers.openExternal(this@ImageViewActivity, imageUrl)
            }
            .setNegativeButton(android.R.string.ok, null)
            .show()
    }

    /**
     * In-app HTML5 video playback (mp4/webm, and Reddit GIFs which arrive
     * as mp4 variants). Tries unmuted autoplay first; if the WebView
     * rejects it, falls back to muted playback (the built-in player's
     * unmute then enables sound). Reddit DASH renditions are video-only,
     * so for `v.redd.it` files a hidden `<audio>` element plays the
     * sibling `DASH_audio.mp4`, synced to the video and mirroring its
     * muted/volume state — the built-in controls therefore own the sound.
     * Native page errors still fall back to the browser exactly once.
     */
    private fun showVideo() {
        videoErrorHandled = false
        mediaErrorHandled = false
        videoKeepActive = true
        webVideoPlaying = false
        applyKeepScreenOn()
        videoScale = 1f
        videoPan.set(0f, 0f)
        applyVideoTransform()
        // Reddit-hosted videos carry a DASH manifest: play those with the
        // native player, which muxes the separate audio track itself.
        val dashUrl = if (currentIndex == initialIndex) dashUrlExtra else ""
        if (dashUrl.isNotEmpty()) {
            showDashVideo(dashUrl)
            return
        }
        stopPlayer()
        imageView.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.settings.javaScriptEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = false
        webView.removeJavascriptInterface("AndroidBridge")
        webView.addJavascriptInterface(VideoBridge(), "AndroidBridge")
        attachWebFling()
        attachVideoWebTouch()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                progress.visibility = View.GONE
            }

            override fun onReceivedError(
                view: WebView?,
                request: android.webkit.WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true && !videoErrorHandled) {
                    videoErrorHandled = true
                    progress.visibility = View.GONE
                    val detail = buildString {
                        append("URL: ").append(imageUrl).append("\n\n")
                        append("Error: ").append(error?.description ?: "?")
                            .append(" (code ").append(error?.errorCode ?: -1).append(")\n\n")
                        append("Failing request: ").append(request.url.toString())
                    }
                    android.util.Log.e("ImageViewActivity", "Video load failed\n$detail")
                    CrashLog.log("ImageViewActivity", detail)
                    androidx.appcompat.app.AlertDialog.Builder(this@ImageViewActivity)
                        .setTitle("Video failed to load")
                        .setMessage(detail)
                        .setPositiveButton("Open in browser") { _, _ ->
                            UiHelpers.openExternal(this@ImageViewActivity, imageUrl)
                        }
                        .setNegativeButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
        webView.setOnLongClickListener { true }
        val mime = if (UiHelpers.isWebmUrl(imageUrl)) "video/webm" else "video/mp4"
        val wantAutoplay = Prefs.videoAutoplay(this)
        val wantLoop = Prefs.videoLoop(this)
        val startMuted = Prefs.videoMuteDefault(this)
        val showControls = Prefs.videoPlaybackControls(this)
        val audioUrl = UiHelpers.audioUrlForVideoUrl(imageUrl)
        val audioHtml = if (audioUrl.isNotEmpty()) {
            """
            <audio id="a" preload="auto">
              <source src="$audioUrl" type="audio/mp4"/>
            </audio>
            """
        } else {
            ""
        }
        val html = """
            <!DOCTYPE html><html><head>
            <meta name="viewport" content="width=device-width, initial-scale=1"/>
            <style>html,body{margin:0;height:100%;background:#000}
            video{width:100%;height:100%;object-fit:contain;background:#000}</style>
            </head><body>
            <video id="v" ${if (showControls) "controls" else ""} ${if (wantAutoplay) "autoplay" else ""} ${if (wantLoop) "loop" else ""} playsinline>
              <source src="$imageUrl" type="$mime"/>
            </video>
            $audioHtml
            <script>
            var v=document.getElementById('v');
            var wantAutoplay=$wantAutoplay;var loopFlag=$wantLoop;if($startMuted){v.muted=true;}
            var a=document.getElementById('a');
            function bridge(msg){try{AndroidBridge.onVideoEvent(msg);}catch(e){}}
            function syncAudio(){if(a){a.muted=v.muted;a.volume=v.volume;}}
            function playAudio(){if(!a)return;syncAudio();var pa=a.play();if(pa&&pa.catch)pa.catch(function(){});}
            v.addEventListener('play',playAudio);
            v.addEventListener('pause',function(){if(a)a.pause();});
            v.addEventListener('play',function(){bridge('PLAY');});
            v.addEventListener('pause',function(){bridge('PAUSE');});
            v.addEventListener('ended',function(){bridge('ENDED');});
            v.addEventListener('seeked',function(){if(a&&Math.abs(a.currentTime-v.currentTime)>0.25)a.currentTime=v.currentTime;});
            v.addEventListener('ratechange',function(){if(a)a.playbackRate=v.playbackRate;});
            v.addEventListener('timeupdate',function(){
              if(!a)return;
              if(a.ended){if(loopFlag){a.currentTime=v.currentTime;playAudio();}}
              else if(Math.abs(a.currentTime-v.currentTime)>0.4){a.currentTime=v.currentTime;}
            });
            v.addEventListener('volumechange',function(){syncAudio();if(a&&!v.muted&&!v.paused)playAudio();});
            function audioErr(where){bridge('AUDIO_ERR where='+where+' code='+(a&&a.error?a.error.code:'?')+' message='+(a&&a.error?a.error.message:''));}
            if(a){
              a.addEventListener('error',function(){audioErr('audio');},true);
              var as=a.querySelector('source');
              if(as)as.addEventListener('error',function(){audioErr('source');});
            }
            syncAudio();
            function mediaErr(where){
              var err=v.error;
              var s=v.querySelector('source');
              bridge('MEDIA_ERR where='+where+' code='+(err?err.code:'?')+' message='+(err?err.message:'')+' src='+(s?s.src:''));
            }
            v.addEventListener('error',function(){mediaErr('video');},true);
            var srcEl=v.querySelector('source');
            if(srcEl){srcEl.addEventListener('error',function(){mediaErr('source');});}
            window.addEventListener('error',function(e){bridge('JS_ERROR '+(e.message||''));});
            var p=null;
            if(wantAutoplay){try{p=v.play();}catch(e){
              v.muted=true;
              var p0=v.play();
              if(p0&&p0.catch)p0.catch(function(){});
              playAudio();
              bridge('AUTOPLAY_MUTED_FALLBACK sync '+(e&&e.message?e.message:''));
            }}
            if(p&&p.then)p.then(function(){playAudio();});
            if(p&&p.catch){
              p.catch(function(e){
                v.muted=true;
                var p2=v.play();
                if(p2&&p2.catch)p2.catch(function(){});
                playAudio();
                bridge('AUTOPLAY_MUTED_FALLBACK '+((e&&e.name)?e.name+' ':'')+(e?e.message:''));
              });
            }
            </script>
            </body></html>
        """.trimIndent()
        webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }

    // --- Native DASH playback (Reddit videos) -------------------------------

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                progress.visibility = View.GONE
            }
            applyKeepScreenOn()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            applyKeepScreenOn()
        }

        override fun onPlayerError(error: PlaybackException) {
            showDashError(error)
        }
    }

    private fun showDashError(error: PlaybackException) {
        if (mediaErrorHandled || isFinishing || isDestroyed) return
        mediaErrorHandled = true
        progress.visibility = View.GONE
        val detail = buildString {
            append("DASH: ").append(dashUrlExtra).append("\n\n")
            append("URL: ").append(imageUrl).append("\n\n")
            append(error.javaClass.name).append(": ")
                .append(error.message ?: "").append("\n\n")
            append(error.stackTraceToString().take(3000))
            error.cause?.let { cause ->
                append("\n\nCause:\n").append(cause.stackTraceToString().take(1500))
            }
        }
        android.util.Log.e("ImageViewActivity", "DASH playback failed\n$detail")
        org.quantumbadger.redreader.CrashLog.log("ImageViewActivity", detail)
        androidx.appcompat.app.AlertDialog.Builder(this@ImageViewActivity)
            .setTitle("Video failed to play")
            .setMessage(detail)
            .setPositiveButton("Open in browser") { _, _ ->
                UiHelpers.openExternal(this@ImageViewActivity, imageUrl)
            }
            .setNegativeButton(android.R.string.ok, null)
            .show()
    }

    private fun showDashVideo(dashUrl: String) {
        try {
            stopWebView()
            imageView.visibility = View.GONE
            playerView.visibility = View.VISIBLE
            applyVideoTransform()
            val player = exoPlayer ?: ExoPlayer.Builder(this).build().also { created ->
                exoPlayer = created
                created.addListener(playerListener)
                playerView.player = created
            }
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.setMediaItem(
                MediaItem.Builder()
                    .setUri(dashUrl)
                    .setMimeType(MimeTypes.APPLICATION_MPD)
                    .build()
            )
            player.volume = 0f // Start muted; the controller toggle unmutes.
            player.playWhenReady = true
            player.prepare()
            progress.visibility = View.VISIBLE
            updateMuteButton()
        } catch (e: Exception) {
            // Player init must never crash the app: verbose dialog + file log.
            progress.visibility = View.GONE
            android.util.Log.e("ImageViewActivity", "showDashVideo failed", e)
            CrashLog.log("ImageViewActivity", "showDashVideo failed", e)
            if (!mediaErrorHandled && !isFinishing && !isDestroyed) {
                mediaErrorHandled = true
                UiHelpers.showError(
                    this, "Video failed to play",
                    errorDetail(e.message ?: "Player init failed", e)
                )
            }
        }
    }

    /** Keep the screen awake exactly while video plays: a shown video
     *  page owns the flag (paused video may sleep), image/gif pages
     *  fall back to the global keep-screen-awake pref. */
    private fun applyKeepScreenOn() {
        val player = exoPlayer
        val videoPlaying = videoKeepActive &&
            ((player != null && playerView.visibility == View.VISIBLE &&
                UiHelpers.videoKeepScreenOn(player.playWhenReady, player.playbackState)) ||
                webVideoPlaying)
        val keep = videoPlaying || (!videoKeepActive && Prefs.keepScreenAwake(this))
        if (keep) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /** Apply the video pinch/pan transform to whichever surface is
     *  showing: view properties on the native PlayerView (immediate),
     *  or a CSS transform on the WebView's <video> element coalesced
     *  to one evaluateJavascript per frame (per-event IPC lags). */
    private fun applyVideoTransform() {
        if (playerView.visibility == View.VISIBLE) {
            playerView.scaleX = videoScale
            playerView.scaleY = videoScale
            playerView.translationX = videoPan.x
            playerView.translationY = videoPan.y
        } else {
            videoTransformDirty = true
            if (!videoFrameScheduled) {
                videoFrameScheduled = true
                Choreographer.getInstance().postFrameCallback(videoFrameCallback)
            }
        }
    }

    /** Double-tap on video: back to fit with no pan (latch stays set). */
    private fun resetVideoTransform() {
        videoScale = 1f
        videoPan.set(0f, 0f)
        applyVideoTransform()
    }

    /** Send the current video transform to the WebView's <video> element. */
    private fun applyVideoTransformToWeb() {
        webView.evaluateJavascript(
            "document.getElementById('v') && " +
                "(document.getElementById('v').style.transform = " +
                "'translate(${videoPan.x}px, ${videoPan.y}px) scale($videoScale)', true)"
        ) {}
    }

    /** Stop native playback (page change, pause of the viewer, destroy). */
    private fun stopPlayer() {
        playerView.visibility = View.GONE
        exoPlayer?.apply {
            stop()
            clearMediaItems()
        }
    }

    /** Wire the controller's mute toggle to the player volume. */
    private fun updateMuteButton() {
        playerView.post {
            val button = playerView.findViewById<ImageButton>(R.id.player_mute_button)
            if (button == null) {
                android.util.Log.w(
                    "ImageViewActivity",
                    "player_mute_button not found in controller layout"
                )
                return@post
            }
            val muted = (exoPlayer?.volume ?: 1f) == 0f
            button.setImageResource(
                if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up
            )
            button.setOnClickListener {
                val player = exoPlayer ?: return@setOnClickListener
                player.volume = if (player.volume == 0f) 1f else 0f
                updateMuteButton()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        exoPlayer?.pause()
    }

    override fun onResume() {
        super.onResume()
        if (videoKeepActive && playerView.visibility != View.VISIBLE) {
            // WebView playback state may have diverged while paused;
            // re-sync the keep-screen-on flag from the element state.
            webView.evaluateJavascript(
                "document.getElementById('v') ? String(!document.getElementById('v').paused && !document.getElementById('v').ended) : 'false'"
            ) { value ->
                webVideoPlaying = value?.trim('"') == "true"
                applyKeepScreenOn()
            }
        } else {
            applyKeepScreenOn()
        }
    }

    override fun onDestroy() {
        playerView.player = null
        exoPlayer?.release()
        exoPlayer = null
        webView.stopLoading()
        webView.destroy()
        super.onDestroy()
    }

    private fun showGif() {
        videoKeepActive = false
        webVideoPlaying = false
        applyKeepScreenOn()
        stopPlayer()
        imageView.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.settings.javaScriptEnabled = false
        attachWebFling()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                progress.visibility = View.GONE
            }
        }
        webView.loadUrl(imageUrl)
    }

    /** Verbose error text for dialogs + Logcat: URL, cause, full stacktrace. */
    private fun errorDetail(message: String, throwable: Throwable?): String = buildString {
        append("URL: ").append(imageUrl).append("\n\n")
        append(message).append("\n")
        if (throwable != null) {
            append("\n").append(throwable.javaClass.name)
                .append(": ").append(throwable.message ?: "").append("\n\n")
            append(throwable.stackTraceToString().take(3500))
        }
    }

    private fun showBitmap() {
        videoKeepActive = false
        webVideoPlaying = false
        applyKeepScreenOn()
        stopWebView()
        stopPlayer()
        imageView.visibility = View.VISIBLE
        val loadUrl = imageUrl
        apiCall(
            block = { ImageLoader.loadBitmap(this, loadUrl, 4096) },
            ui = { bitmap ->
                // A slide may have moved to another page while loading.
                if (loadUrl != imageUrl) return@apiCall
                progress.visibility = View.GONE
                if (bitmap != null) {
                    imageView.setImageBitmap(bitmap)
                    imageView.post { resetTransform() }
                    setupTouch()
                    if (Prefs.aspectRatioIndicator(this@ImageViewActivity)) {
                        counterView.text = UiHelpers.galleryIndicator(
                            currentIndex, galleryUrls.size
                        ) + " • ${bitmap.width}×${bitmap.height}"
                        counterView.visibility = View.VISIBLE
                    }
                } else {
                    val detail = errorDetail(
                        "Bitmap decode returned null (unsupported or corrupt image?)", null
                    )
                    android.util.Log.e("ImageViewActivity", "Image load failed\n$detail")
                    UiHelpers.showError(this, "Image failed to load", detail)
                }
            },
            onError = { e ->
                if (loadUrl != imageUrl) return@apiCall
                progress.visibility = View.GONE
                val detail = errorDetail(e.message ?: "Unknown error", e)
                android.util.Log.e("ImageViewActivity", "Image load failed\n$detail", e)
                UiHelpers.showError(this, "Image failed to load", detail)
            }
        )
    }

    private fun resetTransform() {
        scale = 1f
        pan.set(0f, 0f)
        applyTransform()
    }

    private fun applyTransform() {
        displayMatrix.reset()
        // Center the image at current scale/pan.
        val drawable = imageView.drawable ?: return
        val viewW = imageView.width.toFloat()
        val viewH = imageView.height.toFloat()
        val baseScale = minOf(
            viewW / drawable.intrinsicWidth.coerceAtLeast(1),
            viewH / drawable.intrinsicHeight.coerceAtLeast(1)
        )
        val total = baseScale * scale
        val tx = (viewW - drawable.intrinsicWidth * total) / 2f + pan.x
        val ty = (viewH - drawable.intrinsicHeight * total) / 2f + pan.y
        displayMatrix.set(matrix)
        displayMatrix.postScale(total, total)
        displayMatrix.postTranslate(tx, ty)
        imageView.imageMatrix = displayMatrix
    }

    private var lastTouch = PointF()
    private var mode = 0 // 0 none, 1 drag, 2 pinch

    private fun setupTouch() {
        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    scale = (scale * detector.scaleFactor).coerceIn(0.5f, 8f)
                    if (scale > 1f) hasZoomedOnce = true
                    mode = 2
                    applyTransform()
                    return true
                }
            }
        )
        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (scale > 1f) resetTransform() else {
                        scale = 2.5f
                        hasZoomedOnce = true
                        applyTransform()
                    }
                    return true
                }
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    toggleBars()
                    return true
                }
                // No onLongPress menu here (deliberately): holds in the
                // viewer must stay harmless for gesture-nav back. The
                // same actions are in the tap-to-show toolbar menu.
                override fun onFling(
                    e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float
                ): Boolean = handleGalleryFling(e1, e2, velocityX, velocityY)
            }
        )
        imageView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            when (event.action and MotionEvent.ACTION_MASK) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouch.set(event.x, event.y)
                    mode = 1
                }
                MotionEvent.ACTION_MOVE -> {
                    if (mode == 1 && event.pointerCount == 1) {
                        val (dx, dy) = UiHelpers.gatedPanDelta(
                            hasZoomedOnce, event.x - lastTouch.x, event.y - lastTouch.y
                        )
                        pan.x += dx
                        pan.y += dy
                        lastTouch.set(event.x, event.y)
                        applyTransform()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mode = 0
            }
            true
        }
        imageView.setOnLongClickListener { true }
        webView.setOnLongClickListener { true }
    }

    private fun toggleBars() {
        barsVisible = !barsVisible
        if (barsVisible) {
            supportActionBar?.show()
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        } else {
            supportActionBar?.hide()
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    /** Save the currently shown page (image/GIF/video) to the gallery. */
    private fun saveCurrentMedia() {
        val url = imageUrl
        if (url.isEmpty()) {
            UiHelpers.toast(this, "No media to save")
            return
        }
        UiHelpers.toast(this, "Saving media…")
        apiCall(
            block = { org.quantumbadger.redreader.MediaSaver.saveFromUrl(this, url) },
            ui = { ok ->
                UiHelpers.toast(
                    this,
                    if (ok) "Saved to gallery (RedReader)" else "Save failed (see Download/redreader-rust log)"
                )
            },
            onError = { e -> UiHelpers.toast(this, e.message ?: "Save failed") }
        )
    }

    private fun showImageMenu() {
        val anchor = if (webView.visibility == View.VISIBLE) webView else imageView
        val popup = UiHelpers.popupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Share image")
        popup.menu.add(0, 2, 0, "Copy URL")
        popup.menu.add(0, 3, 0, "Open in browser")
        popup.menu.add(0, 4, 0, "Upload to Imgur")
        popup.menu.add(0, 5, 0, "Save media")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> apiCall(
                    block = { ImageLoader.downloadBytes(this, imageUrl) },
                    ui = { bytes ->
                        if (bytes != null) {
                            val uri = UiHelpers.shareImage(this, bytes, "image.jpg")
                            if (uri != null) {
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "image/jpeg"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                startActivity(Intent.createChooser(send, "Share image"))
                            }
                        } else {
                            UiHelpers.toast(this, "Failed to download image")
                        }
                    }
                )
                2 -> UiHelpers.copyToClipboard(this, "url", imageUrl)
                3 -> UiHelpers.openExternal(this, imageUrl)
                4 -> startActivity(ImgurUploadActivity.intent(this, imageUrl))
                5 -> saveCurrentMedia()
            }
            true
        }
        popup.show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_SHARE, 0, "Share")
        menu.add(0, MENU_COPY, 1, "Copy URL")
        menu.add(0, MENU_BROWSER, 2, "Open in browser")
        menu.add(0, MENU_IMGUR, 3, "Upload to Imgur")
        menu.add(0, MENU_SAVE, 4, "Save media")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            MENU_COPY -> {
                UiHelpers.copyToClipboard(this, "url", imageUrl)
                true
            }
            MENU_BROWSER -> {
                UiHelpers.openExternal(this, imageUrl)
                true
            }
            MENU_SHARE -> {
                showImageMenu()
                true
            }
            MENU_IMGUR -> {
                startActivity(ImgurUploadActivity.intent(this, imageUrl))
                true
            }
            MENU_SAVE -> {
                saveCurrentMedia()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    companion object {
        private const val MENU_SHARE = 5001
        private const val MENU_COPY = 5002
        private const val MENU_BROWSER = 5003
        private const val MENU_IMGUR = 5004
        private const val MENU_SAVE = 5005

        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_URLS = "urls"
        const val EXTRA_INDEX = "index"
        const val EXTRA_DASH_URL = "dashUrl"

        fun intent(
            context: Context, url: String, title: String, dashUrl: String = ""
        ): Intent =
            Intent(context, ImageViewActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_DASH_URL, dashUrl)

        /** Sliding gallery viewer: all [urls], starting at [index]. */
        fun galleryIntent(
            context: Context, urls: List<String>, index: Int, title: String
        ): Intent =
            Intent(context, ImageViewActivity::class.java)
                .putExtra(EXTRA_URL, urls.getOrNull(index).orEmpty())
                .putStringArrayListExtra(EXTRA_URLS, ArrayList(urls))
                .putExtra(EXTRA_INDEX, index)
                .putExtra(EXTRA_TITLE, title)
    }
}
