package org.quantumbadger.redreader.activities

import android.content.Intent
import android.view.View
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.UiHelpers

/**
 * Submit a post (port of PostSubmitActivity, including ACTION_SEND share
 * intents). The third field doubles as self-text or link URL: values
 * starting with http(s):// are submitted as link posts, everything else as
 * self posts.
 */
class PostSubmitActivity : FormActivity() {

    override fun setupFields() {
        supportActionBar?.title = "Submit a post"
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        val sharedStream = intent.hasExtra(Intent.EXTRA_STREAM)

        showField(1, "Subreddit", initial = "", hint = "e.g. android")
        showField(2, "Title", initial = sharedSubject, hint = "Title")
        showField(
            3,
            "Text (self post), or a URL (link post)",
            initial = if (sharedStream) "" else sharedText,
            hint = "Text or URL…"
        )
        check1.visibility = View.VISIBLE
        check1.text = "NSFW"
        check2.visibility = View.VISIBLE
        check2.text = "Spoiler"
        sendButton.text = "Submit"
    }

    override fun onSend() {
        if (!AccountManager.isLoggedIn()) {
            UiHelpers.toast(this, "Log in required")
            startActivity(Intent(this, OAuthLoginActivity::class.java))
            return
        }
        val subreddit = text(1).trim().removePrefix("r/").removePrefix("/").substringBefore("/")
        val title = text(2).trim()
        val body = text(3).trim()
        if (subreddit.isEmpty() || title.isEmpty() || body.isEmpty()) {
            UiHelpers.toast(this, "Subreddit, title and text/URL are all required")
            return
        }
        val isLink = body.startsWith("http://") || body.startsWith("https://")
        setSendEnabled(false)
        apiCall(
            block = {
                RedditApi.submitPost(
                    context = this,
                    subreddit = subreddit,
                    kind = if (isLink) "link" else "self",
                    title = title,
                    text = if (isLink) "" else body,
                    url = if (isLink) body else "",
                    nsfw = check1.isChecked,
                    spoiler = check2.isChecked
                )
            },
            ui = { fullname ->
                UiHelpers.toast(this, "Post submitted")
                val postId = fullname.removePrefix("t3_")
                if (postId.isNotEmpty()) {
                    startActivity(
                        CommentListingActivity.intent(this, subreddit, postId, null, null, null)
                    )
                }
                finish()
            },
            onError = { e ->
                setSendEnabled(true)
                UiHelpers.showError(this, "Submit failed", e.message ?: "Unknown error")
            }
        )
    }

    override fun sendLabel(): String = "Submit"
}
