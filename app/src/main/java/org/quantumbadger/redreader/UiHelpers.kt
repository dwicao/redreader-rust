package org.quantumbadger.redreader

import android.app.Activity
import android.content.ClipData
import android.graphics.Color
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.DrawableCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** Small UI utilities shared by the activities (shell-side helpers). */
object UiHelpers {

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
     * at least [PREFETCH_MIN_ITEMS] / one screenful, whichever is larger.
     */
    fun shouldLoadNextPage(total: Int, lastVisible: Int, visibleCount: Int): Boolean {
        if (total <= 0 || lastVisible < 0) return false
        val threshold = maxOf(PREFETCH_MIN_ITEMS, visibleCount)
        return lastVisible >= total - threshold
    }

    const val PREFETCH_MIN_ITEMS = 12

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
        val spanned: Spanned = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT)
        } else {
            @Suppress("DEPRECATION")
            Html.fromHtml(html)
        }
        // Re-route URLSpans through the in-app link handler.
        val editable = SpannableStringBuilder(spanned)
        val urlSpans = editable.getSpans(0, editable.length, URLSpan::class.java)
        for (span in urlSpans) {
            val start = editable.getSpanStart(span)
            val end = editable.getSpanEnd(span)
            val flags = editable.getSpanFlags(span)
            editable.removeSpan(span)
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
        textView.text = editable
        textView.movementMethod = LinkMovementMethod.getInstance()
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
