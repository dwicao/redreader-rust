package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.UiHelpers

/** Reply to a post or comment (port of CommentReplyActivity). */
class CommentReplyActivity : FormActivity() {

    private var thingId: String = ""

    override fun setupFields() {
        supportActionBar?.title = "Reply"
        thingId = intent.getStringExtra(EXTRA_THING_ID).orEmpty()
        hideField(1)
        hideField(2)
        showField(3, "Comment (markdown supported)")
        sendButton.text = "Post reply"
    }

    override fun onSend() {
        if (!AccountManager.isLoggedIn()) {
            UiHelpers.toast(this, "Log in required")
            startActivity(Intent(this, OAuthLoginActivity::class.java))
            return
        }
        val body = text(3).trim()
        if (body.isEmpty()) {
            UiHelpers.toast(this, "Comment is empty")
            return
        }
        setSendEnabled(false)
        apiCall(
            block = { RedditApi.addComment(this, thingId, body); Unit },
            ui = {
                UiHelpers.toast(this, "Reply posted")
                finish()
            },
            onError = { e ->
                setSendEnabled(true)
                UiHelpers.showError(this, "Reply failed", e.message ?: "Unknown error")
            }
        )
    }

    override fun sendLabel(): String = "Post reply"

    companion object {
        const val EXTRA_THING_ID = "thingId"

        fun intent(context: Context, thingFullname: String): Intent =
            Intent(context, CommentReplyActivity::class.java)
                .putExtra(EXTRA_THING_ID, thingFullname)
    }
}
