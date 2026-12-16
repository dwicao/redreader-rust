package org.quantumbadger.redreader.activities

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import org.quantumbadger.redreader.LinkHandler

/**
 * Invisible dispatcher for VIEW intents declared in the manifest
 * (reddit.com / redd.it / redreader:// links, share targets are handled by
 * PostSubmitActivity). OAuth redirects (`redreader://rr_oauth_redir`) are
 * forwarded to the login flow; everything else goes through the Rust URL
 * parser via [LinkHandler].
 */
class LinkDispatchActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent?.data
        val uriString = data?.toString()
        if (uriString != null) {
            val isOAuthRedirect = data.scheme == "redreader" &&
                data.host == "rr_oauth_redir"
            if (isOAuthRedirect) {
                val code = data.getQueryParameter("code")
                val error = data.getQueryParameter("error")
                if (!code.isNullOrEmpty()) {
                    LinkHandler.openOAuthCode(this, code)
                } else {
                    org.quantumbadger.redreader.UiHelpers.toast(
                        this, "Login cancelled: ${error ?: "no code returned"}"
                    )
                }
            } else {
                LinkHandler.open(this, uriString)
            }
        }
        finish()
    }
}
