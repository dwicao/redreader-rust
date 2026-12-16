package org.quantumbadger.redreader.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.browser.customtabs.CustomTabsIntent
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.UiHelpers

/**
 * Reddit OAuth login (port of OAuthLoginActivity). Opens the authorize URL
 * (built by the Rust core) in a Custom Tab; the `redreader://rr_oauth_redir`
 * redirect is caught by LinkDispatchActivity and forwarded back here with
 * the authorization code, which is exchanged for tokens.
 */
class OAuthLoginActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_oauth)
        supportActionBar?.title = "Log in"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val code = intent.getStringExtra(EXTRA_CODE)?.takeIf { it.isNotEmpty() }
        if (code != null) {
            exchangeCode(code)
            return
        }

        val loginBtn: Button = findViewById(R.id.login_btn)
        val anonBtn: Button = findViewById(R.id.anon_btn)
        val warn: TextView = findViewById(R.id.client_warn)

        if (AccountManager.isLoggedIn()) {
            loginBtn.text = "Logged in as ${Prefs.username} — switch account"
        }
        if (Prefs.clientId(this).isEmpty()) {
            warn.visibility = View.VISIBLE
            warn.text =
                "No Reddit client ID is configured, so login is disabled. " +
                    "Add one under Settings -> Network -> Reddit client ID override " +
                    "(you get one by registering an app at reddit.com/prefs/apps), " +
                    "or bundle assets/reddit_auth.txt when building."
            loginBtn.isEnabled = false
        }

        loginBtn.setOnClickListener { startLogin() }
        anonBtn.setOnClickListener { finish() }
    }

    private fun startLogin() {
        val url = try {
            AccountManager.authorizeUrl(this)
        } catch (e: Exception) {
            UiHelpers.showError(this, "Error", e.message ?: "Could not start login")
            return
        }
        try {
            CustomTabsIntent.Builder().build().launchUrl(this, Uri.parse(url))
        } catch (e: Exception) {
            UiHelpers.openExternal(this, url)
        }
    }

    private fun exchangeCode(code: String) {
        UiHelpers.toast(this, "Logging in…")
        apiCall(
            block = { AccountManager.exchangeCode(this, code) },
            ui = {
                UiHelpers.toast(this, "Logged in as ${Prefs.username}")
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(intent)
                finish()
            },
            onError = { e ->
                UiHelpers.showError(this, "Login failed", e.message ?: "Unknown error")
                finish()
            }
        )
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    companion object {
        const val EXTRA_CODE = "code"
    }
}
