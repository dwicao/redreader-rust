package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.UiHelpers

/** Edit an own comment or self post (port of CommentEditActivity). */
class CommentEditActivity : FormActivity() {

    private var thingId: String = ""

    override fun setupFields() {
        supportActionBar?.title = "Edit"
        thingId = intent.getStringExtra(EXTRA_THING_ID).orEmpty()
        hideField(1)
        hideField(2)
        showField(3, "Text (markdown supported)", intent.getStringExtra(EXTRA_TEXT).orEmpty())
        sendButton.text = "Save"
    }

    override fun onSend() {
        if (!AccountManager.isLoggedIn()) {
            UiHelpers.toast(this, "Log in required")
            return
        }
        val body = text(3)
        if (body.isBlank()) {
            UiHelpers.toast(this, "Text is empty")
            return
        }
        setSendEnabled(false)
        apiCall(
            block = { RedditApi.editThing(this, thingId, body); Unit },
            ui = {
                UiHelpers.toast(this, "Saved")
                finish()
            },
            onError = { e ->
                setSendEnabled(true)
                UiHelpers.showError(this, "Edit failed", e.message ?: "Unknown error")
            }
        )
    }

    override fun sendLabel(): String = "Save"

    companion object {
        const val EXTRA_THING_ID = "thingId"
        const val EXTRA_TEXT = "text"

        fun intent(context: Context, thingFullname: String, text: String): Intent =
            Intent(context, CommentEditActivity::class.java)
                .putExtra(EXTRA_THING_ID, thingFullname)
                .putExtra(EXTRA_TEXT, text)
    }
}
