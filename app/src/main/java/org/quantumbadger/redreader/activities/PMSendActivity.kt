package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.UiHelpers

/** Compose a private message (port of PMSendActivity). */
class PMSendActivity : FormActivity() {

    override fun setupFields() {
        supportActionBar?.title = "Send message"
        showField(1, "To (username)", intent.getStringExtra(EXTRA_TO).orEmpty(), "username")
        showField(2, "Subject", intent.getStringExtra(EXTRA_SUBJECT).orEmpty(), "Subject")
        showField(3, "Message", intent.getStringExtra(EXTRA_MESSAGE).orEmpty(), "Message…")
        sendButton.text = "Send"
    }

    override fun onSend() {
        if (!AccountManager.isLoggedIn()) {
            UiHelpers.toast(this, "Log in required")
            startActivity(Intent(this, OAuthLoginActivity::class.java))
            return
        }
        val to = text(1).trim().removePrefix("u/").removePrefix("/")
        val subject = text(2).trim()
        val message = text(3).trim()
        if (to.isEmpty() || subject.isEmpty() || message.isEmpty()) {
            UiHelpers.toast(this, "To, subject and message are all required")
            return
        }
        setSendEnabled(false)
        apiCall(
            block = { RedditApi.sendMessage(this, to, subject, message); Unit },
            ui = {
                UiHelpers.toast(this, "Message sent")
                finish()
            },
            onError = { e ->
                setSendEnabled(true)
                UiHelpers.showError(this, "Send failed", e.message ?: "Unknown error")
            }
        )
    }

    override fun sendLabel(): String = "Send"

    companion object {
        const val EXTRA_TO = "to"
        const val EXTRA_SUBJECT = "subject"
        const val EXTRA_MESSAGE = "message"

        fun intent(context: Context, to: String, subject: String, message: String): Intent =
            Intent(context, PMSendActivity::class.java)
                .putExtra(EXTRA_TO, to)
                .putExtra(EXTRA_SUBJECT, subject)
                .putExtra(EXTRA_MESSAGE, message)
    }
}
