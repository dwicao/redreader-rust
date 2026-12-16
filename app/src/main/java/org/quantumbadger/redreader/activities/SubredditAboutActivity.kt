package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.ImageLoader
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.RustSubreddit
import org.quantumbadger.redreader.UiHelpers

/** Subreddit info page: subscribers, description, subscribe, rules. */
class SubredditAboutActivity : BaseActivity() {

    private var subredditName: String = ""
    private var info: RustSubreddit? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about_sub)
        subredditName = intent.getStringExtra(EXTRA_SUBREDDIT).orEmpty()
        supportActionBar?.title = "r/$subredditName"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        findViewById<Button>(R.id.open_btn).setOnClickListener {
            startActivity(
                PostListingActivity.subredditIntent(
                    this, subredditName, Prefs.defaultPostSort(this).first
                )
            )
        }
        findViewById<Button>(R.id.subscribe_btn).setOnClickListener { toggleSubscribe() }
        findViewById<Button>(R.id.rules_btn).setOnClickListener { showRules() }
        findViewById<Button>(R.id.sidebar_btn).setOnClickListener {
            val desc = info
            if (desc != null) {
                startActivity(
                    if (desc.descriptionHtml.isNotEmpty()) {
                        HtmlViewActivity.htmlIntent(this, "r/$subredditName sidebar", desc.descriptionHtml)
                    } else {
                        HtmlViewActivity.markdownIntent(this, "r/$subredditName sidebar", desc.publicDescription)
                    }
                )
            }
        }
        load()
    }

    private fun load() {
        apiCall(
            block = { RedditApi.fetchSubredditAbout(this, subredditName) },
            ui = { sub ->
                info = sub
                supportActionBar?.title = sub.displayNamePrefixed.ifEmpty { "r/$subredditName" }
                findViewById<TextView>(R.id.title).text =
                    sub.title.ifEmpty { sub.displayNamePrefixed }
                findViewById<TextView>(R.id.meta).text = buildString {
                    append(UiHelpers.scoreText(sub.subscribers)).append(" subscribers")
                    if (sub.accountsActive > 0) {
                        append(" • ").append(UiHelpers.scoreText(sub.accountsActive)).append(" online")
                    }
                    append(" • created ")
                    append(UiHelpers.timeAgoShort(sub.createdUtc).let {
                        org.quantumbadger.redreader.RustCore.call(
                            "format.date",
                            org.json.JSONObject().put("ts", sub.createdUtc)
                        ).optString("text")
                    })
                    if (sub.over18) append(" • NSFW")
                }
                findViewById<TextView>(R.id.desc).text = sub.publicDescription
                val iconUrl = sub.iconUrl
                if (iconUrl.isNotEmpty()) {
                    ImageLoader.load(this, iconUrl, findViewById<ImageView>(R.id.icon))
                }
                findViewById<Button>(R.id.subscribe_btn).text = when {
                    !AccountManager.isLoggedIn() -> "Log in to subscribe"
                    sub.subscriber -> "Unsubscribe"
                    else -> "Subscribe"
                }
            },
            onError = { e ->
                UiHelpers.showError(this, "Subreddit", e.message ?: "Failed to load")
            }
        )
    }

    private fun toggleSubscribe() {
        val sub = info ?: return
        if (!AccountManager.isLoggedIn()) {
            startActivity(Intent(this, OAuthLoginActivity::class.java))
            return
        }
        val subscribe = !sub.subscriber
        apiCall(
            block = { RedditApi.subscribe(this, sub.name, subscribe); Unit },
            ui = {
                info = sub.copy(subscriber = subscribe)
                findViewById<Button>(R.id.subscribe_btn).text =
                    if (subscribe) "Unsubscribe" else "Subscribe"
                UiHelpers.toast(this, if (subscribe) "Subscribed to r/$subredditName" else "Unsubscribed")
            },
            onError = { e -> UiHelpers.toast(this, e.message ?: "Failed") }
        )
    }

    private fun showRules() {
        apiCall(
            block = { RedditApi.fetchSubredditRules(this, subredditName) },
            ui = { rules ->
                if (rules.isEmpty()) {
                    UiHelpers.toast(this, "No rules listed")
                    return@apiCall
                }
                val titles = rules.map { it.title.ifEmpty { it.shortName } }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Rules of r/$subredditName")
                    .setItems(titles) { _, which ->
                        val rule = rules[which]
                        val body = buildString {
                            if (rule.violationReason.isNotEmpty()) append(rule.violationReason).append("\n\n")
                            append(rule.description)
                        }
                        startActivity(
                            HtmlViewActivity.markdownIntent(
                                this, rule.title.ifEmpty { rule.shortName }, body
                            )
                        )
                    }
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            },
            onError = { e -> UiHelpers.toast(this, e.message ?: "Failed to load rules") }
        )
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    companion object {
        const val EXTRA_SUBREDDIT = "subreddit"

        fun intent(context: Context, subreddit: String): Intent =
            Intent(context, SubredditAboutActivity::class.java)
                .putExtra(EXTRA_SUBREDDIT, subreddit)
    }
}
