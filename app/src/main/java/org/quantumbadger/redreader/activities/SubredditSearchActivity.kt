package org.quantumbadger.redreader.activities

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONObject
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.RustSubreddit
import org.quantumbadger.redreader.UiHelpers
import org.quantumbadger.redreader.adapters.SubredditAdapter

/** Search subreddits by name (port of SubredditSearchActivity). */
class SubredditSearchActivity : BaseActivity() {

    private lateinit var list: RecyclerView
    private lateinit var progress: ProgressBar
    private lateinit var adapter: SubredditAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        supportActionBar?.title = "Search subreddits"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        list = findViewById(R.id.list)
        progress = findViewById(R.id.progress)
        val queryBox: EditText = findViewById(R.id.query)
        queryBox.requestFocus()

        adapter = SubredditAdapter(favouritesAsSubreddits(),
            onClick = { sub ->
                startActivity(
                    PostListingActivity.subredditIntent(
                        this, sub.displayName, Prefs.defaultPostSort(this).first
                    )
                )
            },
            onLongClick = { sub, _ ->
                startActivity(SubredditAboutActivity.intent(this, sub.displayName))
            }
        )
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.setHasFixedSize(true)

        queryBox.setOnEditorActionListener { _, actionId, event ->
            val submitted = actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (submitted) {
                search(queryBox.text.toString().trim())
                true
            } else {
                false
            }
        }
    }

    private fun favouritesAsSubreddits(): List<RustSubreddit> =
        Prefs.favouriteSubreddits().map { name ->
            RustSubreddit(
                id = "", name = "", displayName = name, displayNamePrefixed = "r/$name",
                title = "", subscribers = 0, accountsActive = 0, publicDescription = "",
                descriptionHtml = "", iconImg = "", communityIcon = "", over18 = false,
                subscriber = false, moderator = false, createdUtc = 0.0, url = "/r/$name/",
                submitText = ""
            )
        }

    private fun search(query: String) {
        if (query.isEmpty()) {
            adapter.subreddits = favouritesAsSubreddits()
            adapter.notifyDataSetChanged()
            return
        }
        progress.visibility = View.VISIBLE
        val args = JSONObject().put("kind", "search_subreddits").put("query", query)
        apiCall(
            block = { RedditApi.fetchListing(this, args, fresh = true) },
            ui = { parsed ->
                progress.visibility = View.GONE
                adapter.subreddits = parsed.subreddits
                adapter.notifyDataSetChanged()
            },
            onError = { e ->
                progress.visibility = View.GONE
                UiHelpers.toast(this, e.message ?: "Search failed")
            }
        )
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
