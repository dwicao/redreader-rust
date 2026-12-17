package org.quantumbadger.redreader

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.res.Resources
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ClickableSpan
import android.text.style.ImageSpan
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.DrawableCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.quantumbadger.redreader.activities.ImageViewActivity
import java.io.File
import java.nio.ByteBuffer

/** Small UI utilities shared by the activities (shell-side helpers). */
object UiHelpers {

    /** Shared scope for inline-image loads (one per image was wasteful). */
    private val inlineImageScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Max height (dp) for inline comment images; tall images shrink to fit. */
    const val INLINE_IMAGE_MAX_HEIGHT_DP = 240

    /**
     * Aspect-preserved size fitting ([maxW] x [maxH]) for an ([iw] x [ih])
     * image. Tall images come out narrower than [maxW] so their height is
     * capped; wide images keep full width. Null when any dimension is
     * non-positive (caller keeps the placeholder bounds).
     */
    fun inlineImageSize(iw: Int, ih: Int, maxW: Int, maxH: Int): Pair<Int, Int>? {
        if (iw <= 0 || ih <= 0 || maxW <= 0 || maxH <= 0) return null
        val scale = minOf(maxW.toFloat() / iw, maxH.toFloat() / ih)
        val w = (iw * scale).toInt().coerceIn(1, maxW)
        val h = (ih * scale).toInt().coerceIn(1, maxH)
        return Pair(w, h)
    }

    /** Resolves a theme color attribute (framework or RR custom attrs). */
    fun resolveThemeColor(context: Context, attrResId: Int): Int {
        val typed = context.obtainStyledAttributes(intArrayOf(attrResId))
        val color = typed.getColor(0, Color.BLACK)
        typed.recycle()
        return color
    }

    /**
     * Data-index of the next/previous depth-0 ("main") comment relative to
     * [from] in [depths] (depth per visible row, -1 for non-comment rows).
     * Null when there is none in that direction.
     */
    fun adjacentMainComment(depths: List<Int>, from: Int, forward: Boolean): Int? {
        if (forward) {
            for (i in (from + 1) until depths.size) {
                if (depths[i] == 0) return i
            }
        } else {
            for (i in (from - 1) downTo 0) {
                if (depths[i] == 0) return i
            }
        }
        return null
    }

    /**
     * Collapses [toolbar] (animating its layout height to 0) after a
     * sustained downward scroll of [list], and restores it on sustained
     * upward scroll or when the list reaches the top. Used instead of
     * CoordinatorLayout scroll flags because the listing layout is a
     * plain LinearLayout shared by all listing screens.
     */
    fun attachToolbarHideOnScroll(toolbar: Toolbar, list: RecyclerView) {
        val density = toolbar.resources.displayMetrics.density
        val fullHeight = toolbar.layoutParams?.height?.takeIf { it > 0 }
            ?: (48 * density).toInt().coerceAtLeast(1)
        val threshold = (48 * density).toInt().coerceAtLeast(1)
        var hidden = false
        var accumulator = 0
        var animator: ValueAnimator? = null

        fun animateTo(target: Int) {
            animator?.cancel()
            val start = toolbar.layoutParams?.height ?: fullHeight
            if (start == target) return
            animator = ValueAnimator.ofInt(start, target).apply {
                duration = 200
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    toolbar.layoutParams?.let { lp ->
                        lp.height = anim.animatedValue as Int
                        toolbar.layoutParams = lp
                    }
                }
                start()
            }
        }
        fun setHidden(h: Boolean) {
            if (hidden == h) return
            hidden = h
            animateTo(if (h) 0 else fullHeight)
        }

        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy == 0) return
                accumulator += dy
                if (!rv.canScrollVertically(-1)) {
                    accumulator = 0
                    setHidden(false)
                    return
                }
                if (accumulator > threshold) {
                    setHidden(true)
                    accumulator = 0
                } else if (accumulator < -threshold) {
                    setHidden(false)
                    accumulator = 0
                }
            }
        })
    }

    fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    fun showError(activity: Activity, title: String = "Error", message: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        // Scrollable message so verbose errors (incl. stacktraces) stay readable.
        val textView = TextView(activity).apply {
            text = message
            setPadding(48, 32, 48, 32)
            textSize = 13f
            movementMethod = android.text.method.ScrollingMovementMethod.getInstance()
        }
        val scrollView = android.widget.ScrollView(activity).apply {
            addView(textView)
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(scrollView)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** URL with query/fragment stripped — for reliable suffix checks. */
    fun stripQuery(url: String): String =
        url.substringBefore('?').substringBefore('#')

    fun isVideoFileUrl(url: String): Boolean {
        val u = stripQuery(url).lowercase()
        return u.endsWith(".mp4") || u.endsWith(".webm")
    }

    fun isGifUrl(url: String): Boolean {
        val u = stripQuery(url).lowercase()
        return u.endsWith(".gif") || u.endsWith(".gifv")
    }

    fun isWebmUrl(url: String): Boolean =
        stripQuery(url).lowercase().endsWith(".webm")

    /** Media kind for one viewer page: "video" | "gif" | "image". */
    fun mediaKindForUrl(url: String): String = when {
        isVideoFileUrl(url) -> "video"
        isGifUrl(url) -> "gif"
        else -> "image"
    }

    /**
     * Sniffs the actual image format from magic bytes (CDNs may transcode,
     * so the URL extension is not trustworthy): "gif" | "jpeg" | "png" |
     * "webp", or null when unrecognized/short.
     */
    fun sniffImageMime(bytes: ByteArray): String? {
        fun b(i: Int) = bytes[i].toInt() and 0xFF
        return when {
            bytes.size >= 3 && b(0) == 0x47 && b(1) == 0x49 && b(2) == 0x46 -> "gif"
            bytes.size >= 3 && b(0) == 0xFF && b(1) == 0xD8 && b(2) == 0xFF -> "jpeg"
            bytes.size >= 4 && b(0) == 0x89 && b(1) == 0x50 && b(2) == 0x4E && b(3) == 0x47 -> "png"
            bytes.size >= 12 && b(0) == 0x52 && b(1) == 0x49 && b(2) == 0x46 &&
                b(8) == 0x57 && b(9) == 0x45 && b(10) == 0x42 && b(11) == 0x50 -> "webp"
            else -> null
        }
    }

    private val SUBREDDIT_PART = Regex("[\\w.]+")

    /**
     * Normalizes a subreddit combination like "pics + funny" or
     * "r/pics+r/funny" to "pics+funny"; null when empty or any part is
     * not a valid subreddit name.
     */
    fun normalizeSubredditCombo(input: String): String? {
        val parts = input.split('+')
            .map { it.trim().removePrefix("r/").removePrefix("/") }
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        if (!parts.all { SUBREDDIT_PART.matches(it) }) return null
        return parts.joinToString("+")
    }

    /** Clamp a gallery page index into [0, total-1]; 0 when there are no pages. */
    fun clampGalleryIndex(index: Int, total: Int): Int =
        if (total <= 0) 0 else index.coerceIn(0, total - 1)

    /** Gallery position badge, e.g. "[1/4]"; empty when there are no pages. */
    fun galleryIndicator(index: Int, total: Int): String {
        if (total <= 0) return ""
        return "[${clampGalleryIndex(index, total) + 1}/$total]"
    }

    /** Direct image URLs of a gallery post, in order, empties dropped. */
    fun galleryUrls(post: RustPost): List<String> =
        post.galleryItems.map { it.url }.filter { it.isNotEmpty() }

    /**
     * Sibling audio URL for a Reddit DASH video file: `DASH_<height>.mp4`
     * renditions are video-only, the sound is in `DASH_audio.mp4` beside
     * them. Mirrors the Rust core derivation (the viewer works from page
     * URLs, including gallery pages). "" when there is no separate track.
     */
    fun audioUrlForVideoUrl(url: String): String {
        if (url.isEmpty()) return ""
        val clean = stripQuery(url)
        if (!clean.contains("://v.redd.it/")) return ""
        val slash = clean.lastIndexOf('/')
        if (slash < 0) return ""
        val file = clean.substring(slash + 1).lowercase()
        if (file.contains("audio")) return clean
        return if (file.startsWith("dash_") && file.endsWith(".mp4")) {
            clean.substring(0, slash + 1) + "DASH_audio.mp4"
        } else {
            ""
        }
    }

    /**
     * Prefetch trigger for infinite scroll: load the next page when the
     * items remaining after the last visible one drop to a threshold of
     * at least [PREFETCH_MIN_ITEMS] items / two screenfuls, whichever is
     * larger — aggressive enough that scrolling never reaches a
     * not-yet-loaded (blank) end.
     */
    fun shouldLoadNextPage(total: Int, lastVisible: Int, visibleCount: Int): Boolean {
        if (total <= 0 || lastVisible < 0) return false
        val threshold = maxOf(PREFETCH_MIN_ITEMS, visibleCount * 2)
        return lastVisible >= total - threshold
    }

    const val PREFETCH_MIN_ITEMS = 30

    /**
     * Resolve a font-scale preference value: the per-category raw value
     * (stored as a float string, "-1" = use global), falling back to the
     * global raw value, then to 1.0. Pure function for unit tests.
     */
    fun resolveFontScale(raw: String?, globalRaw: String?): Float {
        fun parse(value: String?): Float? {
            val parsed = value?.trim()?.toFloatOrNull() ?: return null
            return if (parsed > 0f && parsed != -1f) parsed else null
        }
        return parse(raw) ?: parse(globalRaw) ?: 1f
    }

    fun copyToClipboard(context: Context, label: String, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        toast(context, "Copied to clipboard")
    }

    fun shareText(context: Context, text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, "Share"))
    }

    fun openExternal(context: Context, url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast(context, "No app found to open link")
        }
    }

    /** Writes [bytes] to a cache file and returns a FileProvider Uri for sharing. */
    fun shareImage(context: Context, bytes: ByteArray, filename: String): Uri? {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, filename)
        return runCatching {
            file.writeBytes(bytes)
            FileProvider.getUriForFile(
                context, "org.quantumbadger.redreader.fileprovider", file
            )
        }.getOrNull()
    }

    fun timeAgoShort(createdUtc: Double): String {
        val now = System.currentTimeMillis() / 1000.0
        return RustCore.call(
            "format.time_ago",
            JSONObject().put("createdUtc", createdUtc).put("nowUtc", now)
        ).optString("short")
    }

    fun scoreText(value: Long): String =
        RustCore.call("format.score", JSONObject().put("value", value)).optString("text")

    /**
     * Renders a markdown comment/selftext body into a TextView as styled
     * text (links routed back through the in-app [LinkHandler]).
     */
    fun setBodyText(context: Context, textView: TextView, markdown: String) {
        val html = RustCore.callString(
            "markdown.to_html", JSONObject().put("text", markdown), "html"
        )
        setHtmlText(context, textView, html)
    }

    fun setHtmlText(context: Context, textView: TextView, html: String) {
        val imageGetter = InlineImageGetter(context, textView)
        val spanned: Spanned = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT, imageGetter, null)
        } else {
            @Suppress("DEPRECATION")
            Html.fromHtml(html, imageGetter, null)
        }
        // Re-route URLSpans through the in-app link handler.
        val editable = SpannableStringBuilder(spanned)
        // Ranges covered by tappable inline images: their tap opens the
        // viewer, so a URLSpan over the same range (linked image) must not
        // also become a competing ClickableSpan.
        val imageSpans = editable.getSpans(0, editable.length, ImageSpan::class.java)
        val imageRanges = imageSpans
            .filter { !it.source.isNullOrEmpty() }
            .map { editable.getSpanStart(it) to editable.getSpanEnd(it) }
        val urlSpans = editable.getSpans(0, editable.length, URLSpan::class.java)
        for (span in urlSpans) {
            val start = editable.getSpanStart(span)
            val end = editable.getSpanEnd(span)
            val flags = editable.getSpanFlags(span)
            editable.removeSpan(span)
            if (imageRanges.any { (s, e) -> start < e && s < end }) continue
            val url = span.url
            val clickable = object : android.text.style.ClickableSpan() {
                override fun onClick(widget: View) {
                    LinkHandler.open(context, url)
                }
                override fun updateDrawState(ds: android.text.TextPaint) {
                    super.updateDrawState(ds)
                    ds.isUnderlineText = true
                }
            }
            editable.setSpan(clickable, start, end, flags)
        }
        // Inline images open in the full viewer when tapped.
        for (span in imageSpans) {
            val start = editable.getSpanStart(span)
            val end = editable.getSpanEnd(span)
            val flags = editable.getSpanFlags(span)
            val source = span.source ?: continue
            val clickable = object : ClickableSpan() {
                override fun onClick(widget: View) {
                    context.startActivity(ImageViewActivity.intent(context, source, ""))
                }
                override fun updateDrawState(ds: android.text.TextPaint) {}
            }
            editable.setSpan(clickable, start, end, flags)
        }
        textView.text = editable
        textView.movementMethod = LinkMovementMethod.getInstance()
    }

    /**
     * Wrapper whose inner drawable arrives asynchronously; bounds are
     * tracked here so the span relayouts with the real aspect once the
     * image decodes. Initially a one-line placeholder.
     */
    private class InlineImageDrawable : Drawable() {
        private var inner: Drawable? = ColorDrawable(Color.TRANSPARENT)
        private var w: Int = 0
        private var h: Int = 0

        fun setInner(drawable: Drawable) {
            inner = drawable
            drawable.setBounds(0, 0, w, h)
            invalidateSelf()
        }

        override fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {
            super.setBounds(left, top, right, bottom)
            w = right - left
            h = bottom - top
            inner?.setBounds(0, 0, w, h)
        }

        override fun draw(canvas: Canvas) {
            inner?.draw(canvas)
        }

        override fun setAlpha(alpha: Int) {
            inner?.alpha = alpha
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            inner?.colorFilter = colorFilter
        }

        override fun getOpacity(): Int = inner?.opacity ?: PixelFormat.TRANSLUCENT

        override fun getIntrinsicWidth(): Int = w
        override fun getIntrinsicHeight(): Int = h
    }

    /**
     * Loads `<img>` sources for Html.fromHtml off the main thread and
     * swaps decoded drawables into their spans. GIFs animate via
     * AnimatedImageDrawable on API 28+ (static Movie frame below).
     * Completion is guarded by span identity so a recycled holder can
     * never receive another row's image.
     */
    private class InlineImageGetter(
        context: Context,
        private val textView: TextView
    ) : Html.ImageGetter {

        private val appContext: Context = context.applicationContext

        private fun targetWidthPx(): Int {
            val viewWidth = textView.width
            if (viewWidth > 0) return viewWidth
            val screen = appContext.resources.displayMetrics.widthPixels
            val margins = (48 * appContext.resources.displayMetrics.density).toInt()
            return (screen - margins).coerceAtLeast(1)
        }

        override fun getDrawable(source: String?): Drawable {
            val targetWidth = targetWidthPx()
            val maxHeightPx = (UiHelpers.INLINE_IMAGE_MAX_HEIGHT_DP *
                appContext.resources.displayMetrics.density).toInt().coerceAtLeast(1)
            val lineHeight = (16 * appContext.resources.displayMetrics.density)
                .toInt().coerceAtLeast(1)
            val wrapped = InlineImageDrawable()
            wrapped.setBounds(0, 0, targetWidth, lineHeight)
            if (!source.isNullOrEmpty()) {
                UiHelpers.inlineImageScope.launch {
                    try {
                        val bytes = ImageLoader.downloadBytes(appContext, source)
                        if (bytes == null) {
                            CrashLog.log("InlineImage", "download failed url=$source")
                            return@launch
                        }
                        val decoded = decodeInline(source, bytes, targetWidth, maxHeightPx)
                        if (decoded == null) {
                            CrashLog.log(
                                "InlineImage",
                                "decode failed mime=${UiHelpers.sniffImageMime(bytes)} " +
                                    "url=$source bytes=${bytes.size}"
                            )
                            ImageLoader.evict(appContext, source)
                            return@launch
                        }
                        withContext(Dispatchers.Main) {
                            val current = textView.text as? Spanned ?: return@withContext
                            val spans = current.getSpans(
                                0, current.length, ImageSpan::class.java
                            )
                            if (spans.any { it.drawable === wrapped }) {
                                val fitted = UiHelpers.inlineImageSize(
                                    decoded.intrinsicWidth, decoded.intrinsicHeight,
                                    targetWidth, maxHeightPx
                                )
                                if (fitted != null) {
                                    wrapped.setBounds(0, 0, fitted.first, fitted.second)
                                }
                                wrapped.setInner(decoded)
                                textView.text = textView.text
                                textView.invalidate()
                                textView.requestLayout()
                            }
                        }
                    } catch (e: Exception) {
                        CrashLog.log("InlineImage", "load failed url=$source", e)
                        ImageLoader.evict(appContext, source)
                    }
                }
            }
            return wrapped
        }

        @SuppressLint("NewApi")
        private fun decodeInline(
            source: String, bytes: ByteArray, targetWidth: Int, maxHeightPx: Int
        ): Drawable? {
            // Route by sniffed format, not the URL extension: CDNs may
            // transcode (e.g. GIF -> animated WebP). ImageDecoder failures
            // fall back to a BitmapFactory first-frame decode below so the
            // image still shows instead of vanishing.
            val mime = UiHelpers.sniffImageMime(bytes)
            val animatedCapable = mime == "gif" || mime == "webp"
            if (animatedCapable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    val drawable = ImageDecoder.decodeDrawable(
                        ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                    )
                    (drawable as? AnimatedImageDrawable)?.let {
                        it.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                        it.start()
                    }
                    if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
                        return drawable
                    }
                    CrashLog.log(
                        "InlineImage",
                        "decoder yielded empty drawable mime=$mime url=$source bytes=${bytes.size}"
                    )
                } catch (e: Exception) {
                    CrashLog.log(
                        "InlineImage",
                        "decoder failed mime=$mime url=$source bytes=${bytes.size}",
                        e
                    )
                }
            }
            // Still images, and GIFs below API 28 (first frame only). Decode
            // bounds first, then sample down to the fitted inline size; the
            // full viewer loads full resolution on its own.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val fit = UiHelpers.inlineImageSize(
                bounds.outWidth, bounds.outHeight, targetWidth, maxHeightPx
            )
            var sample = 1
            if (fit != null) {
                while (bounds.outWidth / (sample * 2) >= fit.first &&
                    bounds.outHeight / (sample * 2) >= fit.second
                ) {
                    sample *= 2
                }
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            val resources: Resources = appContext.resources
            return BitmapDrawable(resources, bitmap)
        }
    }

    fun markdownHtmlDocument(bodyHtmlFragment: String, dark: Boolean): String {
        val fg = if (dark) "#eeeeee" else "#111111"
        val bg = if (dark) "#111111" else "#ffffff"
        val link = if (dark) "#9cdcdc" else "#1155cc"
        return """
            <!DOCTYPE html><html><head><meta name="viewport" content="width=device-width, initial-scale=1"/>
            <style>
            body { font-family: sans-serif; background:$bg; color:$fg; margin:16px; font-size:16px; line-height:1.45; }
            a { color:$link; }
            blockquote { border-left: 3px solid #888; margin-left: 4px; padding-left: 10px; color: $fg; }
            code { font-family: monospace; background: rgba(128,128,128,0.25); padding: 1px 4px; }
            pre { font-family: monospace; background: rgba(128,128,128,0.18); padding: 8px; overflow-x: auto; }
            img { max-width: 100%; height: auto; }
            </style></head><body>$bodyHtmlFragment</body></html>
        """.trimIndent()
    }
}

/** Base activity: theme application plus coroutine helpers for API calls. */
abstract class BaseActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        // Canonical AppCompat position: after super.onCreate, before
        // setContentView in subclasses.
        setTheme(Prefs.themeRes(this))
    }

    /**
     * Theme-correct action-bar colours for both modes: background from the
     * RR theme's `rrActionBarCol`, title/menu foreground chosen by
     * luminance contrast against that background. (Previously the layouts
     * hardcoded a dark background + Dark overlay, which put white menu
     * text on Material3's light popup surface in light mode.)
     * The overflow popup itself inherits the activity theme, so its text
     * follows the mode once the dark overlay is gone.
     */
    fun styleActionBar(toolbar: Toolbar) {
        val background = resolveThemeColor(toolbar, R.attr.rrActionBarCol, Color.rgb(34, 34, 34))
        val foreground = contrastColor(background)
        toolbar.setBackgroundColor(background)
        toolbar.setTitleTextColor(foreground)
        toolbar.setSubtitleTextColor(foreground)
        toolbar.post { tintToolbarIcons(toolbar, foreground) }
        tintToolbarIcons(toolbar, foreground)
    }

    private fun tintToolbarIcons(toolbar: Toolbar, color: Int) {
        toolbar.overflowIcon?.let { icon ->
            DrawableCompat.wrap(icon).mutate().setTint(color)
        }
        toolbar.navigationIcon?.let { icon ->
            DrawableCompat.wrap(icon).mutate().setTint(color)
        }
    }

    private fun resolveThemeColor(view: View, attrRes: Int, fallback: Int): Int {
        val typed = view.context.obtainStyledAttributes(intArrayOf(attrRes))
        val color = typed.getColor(0, fallback)
        typed.recycle()
        return color
    }

    private fun contrastColor(background: Int): Int {
        val luminance = (0.299 * Color.red(background) +
            0.587 * Color.green(background) +
            0.114 * Color.blue(background)) / 255.0
        return if (luminance > 0.55) Color.BLACK else Color.WHITE
    }

    /** Runs [block] on IO, then [ui] on the main thread. Errors go to [onError]. */
    fun <T> apiCall(
        block: suspend () -> T,
        ui: (T) -> Unit,
        onError: ((Exception) -> Unit)? = null,
        onFinally: (() -> Unit)? = null
    ) {
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { block() }
                ui(result)
            } catch (e: Exception) {
                (onError ?: { UiHelpers.showError(this@BaseActivity, "Error", it.message ?: "Unknown error") })(e)
            } finally {
                onFinally?.invoke()
            }
        }
    }
}
