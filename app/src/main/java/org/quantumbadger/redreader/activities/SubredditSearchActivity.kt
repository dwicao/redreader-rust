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

    @Volatile
    private var listGeneration = 0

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
        enrichSubscribers(adapter.subreddits, listGeneration)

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

    /**
     * Fill in real member counts for rows that arrived without them
     * (favourites start at 0; search payloads may omit the field).
     * Sequential background fetches through the cached about endpoint;
     * [generation] drops results once a newer list replaces this one.
     */
    private fun enrichSubscribers(rows: List<RustSubreddit>, generation: Int) {
        Thread {
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            for (row in rows) {
                if (row.subscribers > 0) continue
                if (generation != listGeneration) return@Thread
                val fetched = runCatching {
                    RedditApi.fetchSubredditAbout(this@SubredditSearchActivity, row.displayName)
                }.getOrNull() ?: continue
                if (fetched.subscribers <= 0) continue
                handler.post {
                    if (generation != listGeneration) return@post
                    val current = adapter.subreddits
                    val idx = current.indexOfFirst {
                        it.displayName.equals(row.displayName, ignoreCase = true)
                    }
                    if (idx >= 0 && current[idx].subscribers <= 0) {
                        val merged = current[idx].copy(
                            subscribers = fetched.subscribers,
                            accountsActive = fetched.accountsActive,
                            publicDescription = current[idx].publicDescription
                                .ifEmpty { fetched.publicDescription },
                            iconImg = current[idx].iconImg.ifEmpty { fetched.iconImg },
                            communityIcon = current[idx].communityIcon
                                .ifEmpty { fetched.communityIcon }
                        )
                        adapter.subreddits = current.toMutableList().apply { set(idx, merged) }
                        adapter.notifyItemChanged(idx)
                    }
                }
            }
        }.start()
    }

    private fun search(query: String) {
        val generation = ++listGeneration
        if (query.isEmpty()) {
            adapter.subreddits = favouritesAsSubreddits()
            adapter.notifyDataSetChanged()
            enrichSubscribers(adapter.subreddits, generation)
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
                enrichSubscribers(parsed.subreddits, generation)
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
