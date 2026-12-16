package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import androidx.appcompat.widget.Toolbar
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.LinkHandler
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.UiHelpers

/** In-app browser for external links (port of WebViewActivity). */
class WebViewActivity : BaseActivity() {

    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar
    private var url: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_webview)
        url = intent.getStringExtra(EXTRA_URL).orEmpty()

        val toolbar: Toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        styleActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: "Web"

        progress = findViewById(R.id.progress)
        webView = findViewById(R.id.webview)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility =
                    if (newProgress >= 100) android.view.View.GONE else android.view.View.VISIBLE
            }
            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrEmpty()) supportActionBar?.title = title
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, startUrl: String?, favicon: Bitmap?) {
                progress.visibility = android.view.View.VISIBLE
            }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url?.toString() ?: return false
                // Reddit links open in-app (matches original link handling).
                val host = runCatching { android.net.Uri.parse(target).host }.getOrNull() ?: ""
                return if (host == "reddit.com" || host.endsWith(".reddit.com") ||
                    host == "redd.it") {
                    LinkHandler.open(this@WebViewActivity, target)
                    true
                } else {
                    false
                }
            }
        }
        if (url.isNotEmpty()) webView.loadUrl(url)
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_BROWSER, 0, "Open in browser")
        menu.add(0, MENU_SHARE, 1, "Share")
        menu.add(0, MENU_COPY, 2, "Copy URL")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            MENU_BROWSER -> {
                UiHelpers.openExternal(this, webView.url ?: url)
                true
            }
            MENU_SHARE -> {
                UiHelpers.shareText(this, webView.url ?: url)
                true
            }
            MENU_COPY -> {
                UiHelpers.copyToClipboard(this, "url", webView.url ?: url)
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    companion object {
        private const val MENU_BROWSER = 8001
        private const val MENU_SHARE = 8002
        private const val MENU_COPY = 8003

        const val EXTRA_URL = "url"

        fun intent(context: Context, url: String): Intent =
            Intent(context, WebViewActivity::class.java).putExtra(EXTRA_URL, url)
    }
}
