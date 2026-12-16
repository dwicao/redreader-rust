package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import org.json.JSONObject
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.UiHelpers

/**
 * Generic listing screen (subreddit / user / search / multireddit / saved),
 * the Rust-port counterpart of the original PostListingActivity family.
 * Which listing is shown is selected by the `mode` extra; all URL building
 * and JSON parsing is delegated to the Rust core.
 */
class PostListingActivity : ListingActivity() {

    private var mode: String = "subreddit"
    private var subreddit: String = ""
    private var username: String = ""
    private var multiName: String = ""
    private var query: String = ""

    override fun returnShowsUp(): Boolean = true

    override fun useCommentsAdapter(): Boolean =
        mode == "user_comments" || mode == "user_overview_comments"

    override fun initialSort(): Pair<String, String> {
        val intentSort = intent.getStringExtra(EXTRA_SORT).orEmpty()
        val intentTime = intent.getStringExtra(EXTRA_TIME).orEmpty()
        return if (intentSort.isNotEmpty()) intentSort to intentTime
        else Prefs.defaultPostSort(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        mode = intent.getStringExtra(EXTRA_MODE) ?: "subreddit"
        subreddit = intent.getStringExtra(EXTRA_SUBREDDIT).orEmpty()
        username = intent.getStringExtra(EXTRA_USERNAME).orEmpty()
        multiName = intent.getStringExtra(EXTRA_MULTI).orEmpty()
        query = intent.getStringExtra(EXTRA_QUERY).orEmpty()
        super.onCreate(savedInstanceState)
    }

    override fun defaultTitle(): String = when (mode) {
        "frontpage" -> "Front page"
        "popular" -> "Popular"
        "all" -> "r/all"
        "subreddit" -> "r/$subreddit"
        "combination" -> "r/$subreddit"
        "multireddit" -> "u/$username/m/$multiName"
        "user_posts" -> "u/$username"
        "user_comments" -> "u/$username (comments)"
        "user_overview" -> "u/$username"
        "user_saved" -> "Saved (u/$username)"
        "user_hidden" -> "Hidden (u/$username)"
        "user_upvoted" -> "Upvoted (u/$username)"
        "user_downvoted" -> "Downvoted (u/$username)"
        "search" -> "Search: $query"
        "saved" -> "Saved posts"
        else -> "RedReader"
    }

    override fun buildListingArgs(after: String, count: Int): JSONObject {
        val args = JSONObject()
            .put("sort", sort)
            .put("timeFilter", timeFilter)
            .put("after", after)
            .put("count", count)
            .put("limit", Prefs.postCount())
        return when (mode) {
            "frontpage" -> args.put("kind", "frontpage")
            "popular" -> args.put("kind", "popular")
            "all" -> args.put("kind", "all")
            "subreddit" -> args.put("kind", "subreddit").put("subreddit", subreddit)
            "combination" -> args.put("kind", "combination").put("subreddit", subreddit)
            "multireddit" -> args.put("kind", "multireddit")
                .put("username", username).put("multiName", multiName)
            "user_posts", "user_comments", "user_overview",
            "user_saved", "user_hidden", "user_upvoted", "user_downvoted" ->
                args.put("kind", mode).put("username", username)
            "search" -> args.put("kind", "search_posts")
                .put("query", query).put("subreddit", subreddit)
            "saved" -> args.put("kind", "saved")
            else -> args.put("kind", "subreddit").put("subreddit", subreddit)
        }
    }

    override fun sortMenuEnabled(): Boolean =
        mode !in listOf("user_comments", "saved")

    override fun onListingMenu(menu: Menu) {
        if (subreddit.isNotEmpty() && mode in listOf("subreddit", "combination")) {
            menu.add(0, MENU_ABOUT_SUB, 3, "About r/$subreddit")
        }
        if (username.isNotEmpty() && mode.startsWith("user_")) {
            menu.add(0, MENU_USER_POSTS, 4, "User posts")
            menu.add(0, MENU_USER_COMMENTS, 5, "User comments")
        }
        menu.add(0, MENU_SETTINGS, 6, "Settings")
    }

    override fun onListingMenuItem(item: MenuItem): Boolean {
        return when (item.itemId) {
            MENU_ABOUT_SUB -> {
                startActivity(SubredditAboutActivity.intent(this, subreddit))
                true
            }
            MENU_USER_POSTS -> {
                startActivity(userIntent(this, "user_posts", username, sort))
                true
            }
            MENU_USER_COMMENTS -> {
                startActivity(userIntent(this, "user_comments", username, sort))
                true
            }
            MENU_SETTINGS -> {
                startActivity(
                    Intent(this, org.quantumbadger.redreader.settings.SettingsActivity::class.java)
                )
                true
            }
            else -> false
        }
    }

    companion object {
        private const val MENU_ABOUT_SUB = 3001
        private const val MENU_USER_POSTS = 3003
        private const val MENU_USER_COMMENTS = 3004
        private const val MENU_SETTINGS = 3005

        const val EXTRA_MODE = "mode"
        const val EXTRA_SUBREDDIT = "subreddit"
        const val EXTRA_USERNAME = "username"
        const val EXTRA_MULTI = "multiName"
        const val EXTRA_QUERY = "query"
        const val EXTRA_SORT = "sort"
        const val EXTRA_TIME = "timeFilter"

        fun frontpageIntent(context: Context, sort: String): Intent =
            baseIntent(context, "frontpage").putExtra(EXTRA_SORT, sort)

        fun subredditIntent(
            context: Context, subreddit: String, sort: String, timeFilter: String = ""
        ): Intent = baseIntent(context, "subreddit")
            .putExtra(EXTRA_SUBREDDIT, subreddit)
            .putExtra(EXTRA_SORT, sort)
            .putExtra(EXTRA_TIME, timeFilter)

        fun searchIntent(
            context: Context, query: String, subreddit: String?, sort: String
        ): Intent = baseIntent(context, "search")
            .putExtra(EXTRA_QUERY, query)
            .putExtra(EXTRA_SUBREDDIT, subreddit ?: "")
            .putExtra(EXTRA_SORT, sort)

        fun userIntent(context: Context, kind: String, username: String, sort: String): Intent =
            baseIntent(context, kind)
                .putExtra(EXTRA_USERNAME, username)
                .putExtra(EXTRA_SORT, sort)

        fun multiredditIntent(
            context: Context, username: String, multiName: String, sort: String
        ): Intent = baseIntent(context, "multireddit")
            .putExtra(EXTRA_USERNAME, username)
            .putExtra(EXTRA_MULTI, multiName)
            .putExtra(EXTRA_SORT, sort)

        fun savedIntent(context: Context): Intent = baseIntent(context, "saved")

        private fun baseIntent(context: Context, mode: String): Intent =
            Intent(context, PostListingActivity::class.java).putExtra(EXTRA_MODE, mode)
    }
}
