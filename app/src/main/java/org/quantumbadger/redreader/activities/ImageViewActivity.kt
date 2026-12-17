package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import android.graphics.Matrix
import android.graphics.PointF
import android.os.Bundle
import android.view.GestureDetector
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.ProgressBar
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.ImageLoader
import org.quantumbadger.redreader.LinkHandler
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.UiHelpers

/**
 * Full-screen image viewer with pinch-zoom/pan and double-tap reset
 * (port of ImageViewActivity; animated GIFs are shown in a WebView, videos
 * are handed to an external player).
 */
class ImageViewActivity : BaseActivity() {

    private lateinit var imageView: ImageView
    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar

    private var imageUrl: String = ""
    private var title: String = ""

    private val matrix = Matrix()
    private val displayMatrix = Matrix()
    private var scale = 1f
    private var pan = PointF(0f, 0f)
    private var barsVisible = true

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

        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

        when {
            imageUrl.isEmpty() -> {
                UiHelpers.toast(this, "No image URL")
                finish()
            }
            UiHelpers.isVideoFileUrl(imageUrl) -> showVideo()
            UiHelpers.isGifUrl(imageUrl) -> showGif()
            else -> showBitmap()
        }
    }

    private var videoErrorHandled = false

    /**
     * In-app HTML5 video playback (mp4/webm, and Reddit GIFs which arrive
     * as mp4 variants). Muted autoplay with native controls for unmute.
     * Falls back to the browser exactly once if the page itself fails.
     */
    private fun showVideo() {
        imageView.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.settings.javaScriptEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = false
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
        webView.setOnLongClickListener {
            showImageMenu()
            true
        }
        val mime = if (UiHelpers.isWebmUrl(imageUrl)) "video/webm" else "video/mp4"
        val html = """
            <!DOCTYPE html><html><head>
            <meta name="viewport" content="width=device-width, initial-scale=1"/>
            <style>html,body{margin:0;height:100%;background:#000}
            video{width:100%;height:100%;object-fit:contain;background:#000}</style>
            </head><body>
            <video controls autoplay muted loop playsinline>
              <source src="$imageUrl" type="$mime"/>
            </video>
            </body></html>
        """.trimIndent()
        webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }

    private fun showGif() {
        imageView.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.settings.javaScriptEnabled = false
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
        webView.visibility = View.GONE
        imageView.visibility = View.VISIBLE
        apiCall(
            block = { ImageLoader.loadBitmap(this, imageUrl, 4096) },
            ui = { bitmap ->
                progress.visibility = View.GONE
                if (bitmap != null) {
                    imageView.setImageBitmap(bitmap)
                    imageView.post { resetTransform() }
                    setupTouch()
                } else {
                    val detail = errorDetail(
                        "Bitmap decode returned null (unsupported or corrupt image?)", null
                    )
                    android.util.Log.e("ImageViewActivity", "Image load failed\n$detail")
                    UiHelpers.showError(this, "Image failed to load", detail)
                }
            },
            onError = { e ->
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
                        applyTransform()
                    }
                    return true
                }
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    toggleBars()
                    return true
                }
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
                        pan.x += event.x - lastTouch.x
                        pan.y += event.y - lastTouch.y
                        lastTouch.set(event.x, event.y)
                        applyTransform()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mode = 0
            }
            true
        }
        imageView.setOnLongClickListener {
            showImageMenu()
            true
        }
        webView.setOnLongClickListener {
            showImageMenu()
            true
        }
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

    private fun showImageMenu() {
        val anchor = if (webView.visibility == View.VISIBLE) webView else imageView
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Share image")
        popup.menu.add(0, 2, 0, "Copy URL")
        popup.menu.add(0, 3, 0, "Open in browser")
        popup.menu.add(0, 4, 0, "Upload to Imgur")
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
            else -> super.onOptionsItemSelected(item)
        }
    }

    companion object {
        private const val MENU_SHARE = 5001
        private const val MENU_COPY = 5002
        private const val MENU_BROWSER = 5003
        private const val MENU_IMGUR = 5004

        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"

        fun intent(context: Context, url: String, title: String): Intent =
            Intent(context, ImageViewActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
    }
}
