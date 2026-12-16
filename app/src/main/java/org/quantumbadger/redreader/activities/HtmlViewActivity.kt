package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import androidx.appcompat.widget.Toolbar
import org.json.JSONObject
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.LinkHandler
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RustCore
import org.quantumbadger.redreader.UiHelpers

/**
 * Renders markdown/HTML bodies (self-text, sidebar, PM bodies) in a WebView
 * with HTML produced by the Rust core. Link taps route through
 * [LinkHandler] so Reddit links open in-app.
 */
class HtmlViewActivity : BaseActivity() {

    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar

    private var pageTitle: String = ""
    private var markdownText: String = ""
    private var htmlFragment: String = ""
    private var assetFile: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_webview)

        pageTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        markdownText = intent.getStringExtra(EXTRA_MARKDOWN).orEmpty()
        htmlFragment = intent.getStringExtra(EXTRA_HTML).orEmpty()
        assetFile = intent.getStringExtra(EXTRA_ASSET).orEmpty()

        val toolbar: Toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        styleActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = pageTitle.ifEmpty { "RedReader" }

        progress = findViewById(R.id.progress)
        webView = findViewById(R.id.webview)
        webView.settings.javaScriptEnabled = false
        webView.settings.domStorageEnabled = false
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                progress.progress = 10
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                progress.progress = 100
                progress.visibility = android.view.View.GONE
            }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                LinkHandler.open(this@HtmlViewActivity, url)
                return true
            }
            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url != null) LinkHandler.open(this@HtmlViewActivity, url)
                return true
            }
        }

        when {
            assetFile.isNotEmpty() -> webView.loadUrl("file:///android_asset/$assetFile")
            htmlFragment.isNotEmpty() -> loadHtml(htmlFragment)
            markdownText.isNotEmpty() -> {
                val html = RustCore.callString(
                    "markdown.to_html",
                    JSONObject().put("text", markdownText),
                    "html"
                )
                loadHtml(html)
            }
            else -> webView.loadUrl(Uri.parse(intent.getStringExtra(EXTRA_URL).orEmpty()).toString())
        }
    }

    private fun loadHtml(fragment: String) {
        val document = UiHelpers.markdownHtmlDocument(
            fragment, dark = Prefs.isDarkTheme(this)
        )
        webView.loadDataWithBaseURL(
            "https://www.reddit.com/", document, "text/html", "UTF-8", null
        )
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_SHARE, 0, "Share")
        menu.add(0, MENU_COPY, 1, "Copy text")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            MENU_SHARE -> {
                UiHelpers.shareText(this, markdownText.ifEmpty { pageTitle })
                true
            }
            MENU_COPY -> {
                UiHelpers.copyToClipboard(this, "text", markdownText)
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    companion object {
        private const val MENU_SHARE = 7001
        private const val MENU_COPY = 7002

        const val EXTRA_TITLE = "title"
        const val EXTRA_MARKDOWN = "markdown"
        const val EXTRA_HTML = "html"
        const val EXTRA_ASSET = "asset"
        const val EXTRA_URL = "url"

        fun markdownIntent(context: Context, title: String, markdown: String): Intent =
            Intent(context, HtmlViewActivity::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_MARKDOWN, markdown)

        fun htmlIntent(context: Context, title: String, html: String): Intent =
            Intent(context, HtmlViewActivity::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_HTML, html)

        fun assetIntent(context: Context, title: String, asset: String): Intent =
            Intent(context, HtmlViewActivity::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_ASSET, asset)
    }
}
