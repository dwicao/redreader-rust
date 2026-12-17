package org.quantumbadger.redreader.activities

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.CrashLog
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RustCore
import org.quantumbadger.redreader.UpdateChecker
import org.quantumbadger.redreader.UiHelpers

/**
 * Front page (port of the original MainActivity + bezel-menu entries).
 * Feed switching (front page / popular / all / combination / subreddit)
 * happens through the overflow menu.
 */
class MainActivity : ListingActivity() {

    private var feedKind: String = "frontpage"
    private var feedSubreddit: String = ""

    override fun returnShowsUp(): Boolean = false

    override fun defaultTitle(): String = when {
        feedKind == "subreddit" -> "r/$feedSubreddit"
        feedKind == "combination" -> "r/$feedSubreddit"
        feedKind == "popular" -> "Popular"
        feedKind == "all" -> "r/all"
        else -> "RedReader"
    }

    override fun buildListingArgs(after: String, count: Int): JSONObject =
        RustCore.call(
            "url.listing_args",
            JSONObject()
                .put("mode", feedKind)
                .put("subreddit", feedSubreddit)
                .put("sort", sort)
                .put("timeFilter", timeFilter)
                .put("after", after)
                .put("count", count)
                .put("limit", Prefs.postCount())
        ).optJSONObject("args") ?: JSONObject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showFirstRunDialogIfNeeded()
        UpdateChecker.check(this, manual = false)
    }

    override fun onResume() {
        super.onResume()
        invalidateOptionsMenu()
    }

    override fun onPause() {
        super.onPause()
        // Fase 0 perf baseline: flush JNI counters to Download/redreader-rust/.
        org.quantumbadger.redreader.RustCore.dumpPerf()
    }

    override fun onListingMenu(menu: Menu) {
        val feed = menu.addSubMenu(0, MENU_FEED, 2, "Feed")
        feed.add(0, FEED_FRONTPAGE, 0, "Front page")
        feed.add(0, FEED_POPULAR, 0, "Popular")
        feed.add(0, FEED_ALL, 0, "r/all")
        feed.add(0, FEED_GOTO, 0, "Go to subreddit…")
        feed.add(0, FEED_FAVOURITES, 0, "Favourites…")
        Prefs.customSubreddits().forEachIndexed { index, entry ->
            feed.add(0, FEED_CUSTOM_BASE + index, 10 + index, entry.name)
        }
        feed.add(0, FEED_CUSTOM_MANAGE, 90, "Manage custom subreddits…")
        menu.add(0, MENU_SEARCH_POSTS, 3, "Search posts…")
        menu.add(0, MENU_SAVED, 4, "Saved posts")
        menu.add(0, MENU_INBOX, 5, "Inbox").isVisible = AccountManager.isLoggedIn()
        menu.add(0, MENU_SUBMIT, 6, "Submit a post").isVisible = AccountManager.isLoggedIn()
        menu.add(0, MENU_SETTINGS, 7, "Settings")
        menu.add(0, MENU_CHANGELOG, 8, "Changelog")
        menu.add(0, MENU_ABOUT, 9, "About")
        val loginTitle = if (AccountManager.isLoggedIn()) {
            "Log out (${Prefs.username})"
        } else {
            "Log in"
        }
        menu.add(0, MENU_LOGIN, 10, loginTitle)
    }

    override fun onListingMenuItem(item: MenuItem): Boolean {
        return when (item.itemId) {
            FEED_FRONTPAGE -> { switchFeed("frontpage", ""); true }
            FEED_POPULAR -> { switchFeed("popular", ""); true }
            FEED_ALL -> { switchFeed("all", ""); true }
            FEED_GOTO -> { showGoToSubredditDialog(); true }
            FEED_FAVOURITES -> { showFavouritesDialog(); true }
            FEED_CUSTOM_MANAGE -> { showCustomSubredditsDialog(); true }
            in (FEED_CUSTOM_BASE..(FEED_CUSTOM_BASE + 999)) -> {
                val entry = Prefs.customSubreddits().getOrNull(item.itemId - FEED_CUSTOM_BASE)
                if (entry != null) switchFeed("combination", entry.subreddits)
                true
            }
            MENU_SEARCH_POSTS -> { showSearchPostsDialog(); true }
            MENU_SAVED -> {
                if (AccountManager.isLoggedIn()) {
                    startActivity(PostListingActivity.savedIntent(this))
                } else {
                    // Logged out: locally saved posts (no account needed).
                    startActivity(PostListingActivity.localSavedIntent(this))
                }
                true
            }
            MENU_INBOX -> {
                startActivity(Intent(this, InboxListingActivity::class.java))
                true
            }
            MENU_SUBMIT -> {
                startActivity(Intent(this, PostSubmitActivity::class.java))
                true
            }
            MENU_SETTINGS -> {
                startActivity(
                    Intent(this, org.quantumbadger.redreader.settings.SettingsActivity::class.java)
                )
                true
            }
            MENU_CHANGELOG -> {
                startActivity(Intent(this, ChangelogActivity::class.java))
                true
            }
            MENU_ABOUT -> { showAboutDialog(); true }
            MENU_LOGIN -> {
                if (AccountManager.isLoggedIn()) {
                    AccountManager.logout()
                    UiHelpers.toast(this, "Logged out")
                    invalidateOptionsMenu()
                    loadInitial(fresh = true)
                } else {
                    startActivity(Intent(this, OAuthLoginActivity::class.java))
                }
                true
            }
            else -> false
        }
    }

    private fun switchFeed(kind: String, subreddit: String) {
        feedKind = kind
        feedSubreddit = subreddit
        val initial = Prefs.defaultPostSort(this)
        sort = initial.first
        timeFilter = initial.second
        refreshTitle()
        loadInitial(fresh = true)
    }

    private fun showGoToSubredditDialog() {
        fun normalizeName(raw: String): String = raw.trim()
            .removePrefix("r/")
            .removePrefix("/")
            .substringBefore("/")
            .trim()

        val input = EditText(this).apply { hint = "Subreddit name (e.g. android)" }
        val suggestions = mutableListOf<String>()
        val adapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, suggestions)
        val listView = ListView(this).apply {
            this.adapter = adapter
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (280 * resources.displayMetrics.density).toInt()
            )
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(input)
            addView(listView)
        }
        var dialog: AlertDialog? = null
        fun showSuggestions(names: List<String>) {
            suggestions.clear()
            // Favourites first while the field is still empty.
            val merged = (names + Prefs.favouriteSubreddits()).distinct().take(8)
            suggestions.addAll(merged.map { "r/$it" })
            adapter.notifyDataSetChanged()
            listView.visibility = if (merged.isEmpty()) View.GONE else View.VISIBLE
        }
        showSuggestions(emptyList())
        listView.setOnItemClickListener { _, _, position, _ ->
            val name = normalizeName(suggestions.getOrNull(position) ?: "")
            if (name.isNotEmpty()) {
                switchFeed("subreddit", name)
                dialog?.dismiss()
            }
        }
        var searchJob: Job? = null
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchJob?.cancel()
                val query = normalizeName(s?.toString() ?: "")
                if (query.length < 2) {
                    showSuggestions(emptyList())
                    return
                }
                // Debounced live suggestions: one request per pause in
                // typing, superseded searches are cancelled.
                searchJob = lifecycleScope.launch {
                    delay(300)
                    try {
                        val args = JSONObject()
                            .put("kind", "search_subreddits")
                            .put("query", query)
                        val parsed = withContext(Dispatchers.IO) {
                            RedditApi.fetchListing(this@MainActivity, args, fresh = true)
                        }
                        val names = parsed.subreddits.map { it.displayName }
                            .filter { it.isNotEmpty() }
                        showSuggestions(names)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        CrashLog.log("MainActivity", "subreddit suggestions failed q=$query", e)
                        showSuggestions(emptyList())
                    }
                }
            }
        })
        dialog = AlertDialog.Builder(this)
            .setTitle("Go to subreddit")
            .setView(layout)
            .setPositiveButton("Open") { _, _ ->
                val name = normalizeName(input.text.toString())
                if (name.isNotEmpty()) switchFeed("subreddit", name)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
    }

    private fun showCustomSubredditsDialog() {
        val customs = Prefs.customSubreddits()
        val labels = customs.map { "${it.name}  (r/${it.subreddits})" } +
            "＋ Add custom subreddit list…"
        val dialog = AlertDialog.Builder(this)
            .setTitle("Custom subreddit lists")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which < customs.size) {
                    switchFeed("combination", customs[which].subreddits)
                } else {
                    showAddCustomSubredditDialog()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        // Long-press an entry to delete it.
        dialog.listView.setOnItemLongClickListener { _, _, position, _ ->
            if (position < customs.size) {
                val removed = customs.removeAt(position)
                Prefs.setCustomSubreddits(customs)
                UiHelpers.toast(this, "Removed ${removed.name}")
                invalidateOptionsMenu()
                dialog.dismiss()
                showCustomSubredditsDialog()
                true
            } else {
                false
            }
        }
    }

    private fun showAddCustomSubredditDialog() {
        val nameInput = EditText(this).apply { hint = "Name (e.g. Frontpage mix)" }
        val subsInput = EditText(this).apply {
            hint = "Subreddits joined with + (e.g. indonesia+wkwkwkland+finansial+karir)"
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(nameInput)
            addView(subsInput)
        }
        AlertDialog.Builder(this)
            .setTitle("Add custom subreddit list")
            .setView(layout)
            .setPositiveButton("Add") { _, _ ->
                val name = nameInput.text.toString().trim().replace("\n", " ")
                val combo = UiHelpers.normalizeSubredditCombo(subsInput.text.toString())
                if (name.isEmpty() || combo == null) {
                    UiHelpers.toast(this, "Enter a list name and subreddits joined with + (e.g. indonesia+finansial)")
                } else {
                    val customs = Prefs.customSubreddits()
                    val entry = Prefs.CustomSubreddit(name, combo)
                    if (entry !in customs) {
                        customs.add(entry)
                        Prefs.setCustomSubreddits(customs)
                        invalidateOptionsMenu()
                        UiHelpers.toast(this, "Added $name")
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSearchPostsDialog() {
        val input = EditText(this).apply { hint = "Search query" }
        AlertDialog.Builder(this)
            .setTitle("Search posts")
            .setView(input)
            .setPositiveButton("Search") { _, _ ->
                val query = input.text.toString().trim()
                if (query.isNotEmpty()) {
                    startActivity(
                        PostListingActivity.searchIntent(this, query, null, "relevance")
                    )
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showFavouritesDialog() {
        val favourites = Prefs.favouriteSubreddits()
        val items = mutableListOf<String>()
        items.addAll(favourites)
        items.add("＋ Add current subreddit…")
        items.add("＋ Add subreddit by name…")
        items.add("Popular")
        items.add("All")
        AlertDialog.Builder(this)
            .setTitle("Favourites")
            .setItems(items.toTypedArray()) { _, which ->
                when {
                    which < favourites.size -> switchFeed("subreddit", favourites[which])
                    items[which].contains("current") -> {
                        val current = feedSubreddit
                        if (current.isNotEmpty() && current !in favourites) {
                            favourites.add(current)
                            Prefs.setFavouriteSubreddits(favourites)
                            UiHelpers.toast(this, "Added r/$current to favourites")
                        } else {
                            UiHelpers.toast(this, "Open a subreddit first")
                        }
                    }
                    items[which].contains("by name") -> showAddFavouriteDialog()
                    items[which] == "Popular" -> switchFeed("popular", "")
                    items[which] == "All" -> switchFeed("all", "")
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAddFavouriteDialog() {
        val input = EditText(this).apply { hint = "Subreddit name" }
        AlertDialog.Builder(this)
            .setTitle("Add favourite")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val name = input.text.toString().trim().removePrefix("r/")
                if (name.isNotEmpty()) {
                    val favourites = Prefs.favouriteSubreddits()
                    if (name !in favourites) favourites.add(name)
                    Prefs.setFavouriteSubreddits(favourites)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAboutDialog() {
        val appVersion = packageManager.getPackageInfo(packageName, 0).versionName
        val coreVersion = RustCore.coreVersion() ?: "unavailable (libredreader_core.so not loaded)"
        AlertDialog.Builder(this)
            .setTitle("About RedReader (Rust port)")
            .setMessage(
                "Version $appVersion\n" +
                    "Rust core: $coreVersion\n\n" +
                    "A Rust port of RedReader (GPLv3). Reddit JSON parsing, URL " +
                    "routing, markdown rendering and filtering happen in the Rust " +
                    "core (libredreader_core.so) over JNI; the Kotlin shell draws " +
                    "the classic RedReader screens.\n\n" +
                    "Signed with the AOSP test key, like the Dextop/RedReader " +
                    "testkey builds."
            )
            .setPositiveButton("Check for updates") { _, _ ->
                UpdateChecker.check(this, manual = true)
            }
            .setNeutralButton("GitHub", null)
            .setNegativeButton(android.R.string.ok, null)
            .show()
    }

    private fun showFirstRunDialogIfNeeded() {
        if (Prefs.prefs.getBoolean("rr_rust_first_run_done", false)) return
        Prefs.prefs.edit().putBoolean("rr_rust_first_run_done", true).apply()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.firstrun_login_title))
            .setMessage(getString(R.string.firstrun_login_message))
            .setPositiveButton(getString(R.string.firstrun_login_button_now)) { _, _ ->
                startActivity(Intent(this, OAuthLoginActivity::class.java))
            }
            .setNegativeButton(getString(R.string.firstrun_login_button_later), null)
            .show()
    }

    companion object {
        private const val MENU_FEED = 2001
        private const val FEED_FRONTPAGE = 6001
        private const val FEED_POPULAR = 6002
        private const val FEED_ALL = 6003
        private const val FEED_GOTO = 6004
        private const val FEED_FAVOURITES = 6005
        private const val FEED_CUSTOM_BASE = 6100
        private const val FEED_CUSTOM_MANAGE = 6999
        private const val MENU_SEARCH_POSTS = 2002
        private const val MENU_SAVED = 2003
        private const val MENU_INBOX = 2004
        private const val MENU_SUBMIT = 2005
        private const val MENU_SETTINGS = 2006
        private const val MENU_CHANGELOG = 2007
        private const val MENU_ABOUT = 2008
        private const val MENU_LOGIN = 2009
    }
}
