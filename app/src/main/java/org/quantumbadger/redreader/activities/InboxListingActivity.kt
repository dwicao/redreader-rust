package org.quantumbadger.redreader.activities

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.LinkHandler
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.RustMessage
import org.quantumbadger.redreader.UiHelpers
import org.quantumbadger.redreader.adapters.MessageAdapter

/** Inbox (messages + comment replies), port of InboxListingActivity. */
class InboxListingActivity : BaseActivity() {

    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var list: RecyclerView
    private lateinit var progress: ProgressBar
    private lateinit var emptyText: TextView
    private lateinit var adapter: MessageAdapter
    private val messages: MutableList<RustMessage> = mutableListOf()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val toolbar: Toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        styleActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "Inbox"

        swipe = findViewById(R.id.swipe)
        list = findViewById(R.id.list)
        progress = findViewById(R.id.progress)
        emptyText = findViewById(R.id.empty_text)

        adapter = MessageAdapter(messages,
            onClick = { msg -> openMessage(msg) },
            onLongClick = { msg, anchor -> showMessageMenu(msg, anchor) }
        )
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.setHasFixedSize(true)
        swipe.setOnRefreshListener { load(fresh = true) }
        load(fresh = false)
    }

    private fun load(fresh: Boolean) {
        progress.visibility = View.VISIBLE
        swipe.isRefreshing = true
        val args = JSONObject().put("kind", "inbox").put("limit", 50)
        apiCall(
            block = { RedditApi.fetchListing(this, args, fresh) },
            ui = { parsed ->
                messages.clear()
                messages.addAll(parsed.messages)
                adapter.messages = messages
                adapter.notifyDataSetChanged()
                emptyText.visibility = if (messages.isEmpty()) View.VISIBLE else View.GONE
                emptyText.text = "No messages"
            },
            onError = { e ->
                emptyText.visibility = View.VISIBLE
                emptyText.text = e.message ?: "Failed to load inbox"
            },
            onFinally = {
                progress.visibility = View.GONE
                swipe.isRefreshing = false
            }
        )
    }

    private fun openMessage(msg: RustMessage) {
        if (msg.newMsg && AccountManager.isLoggedIn()) {
            apiCall(
                block = { RedditApi.markMessageRead(this, msg.name); Unit },
                ui = { },
                onError = { }
            )
        }
        if (msg.wasComment && msg.context.isNotEmpty()) {
            LinkHandler.open(
                this,
                if (msg.context.startsWith("http")) msg.context
                else "https://www.reddit.com${msg.context}"
            )
        } else {
            startActivity(
                HtmlViewActivity.markdownIntent(
                    this,
                    msg.subject.ifEmpty { "Message from u/${msg.author}" },
                    msg.body
                )
            )
        }
    }

    private fun showMessageMenu(msg: RustMessage, anchor: View) {
        val popup = UiHelpers.popupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Reply")
        popup.menu.add(0, 2, 0, "Mark read")
        popup.menu.add(0, 3, 0, "Copy body")
        if (msg.context.isNotEmpty()) popup.menu.add(0, 4, 0, "Open context")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> startActivity(
                    PMSendActivity.intent(this, to = msg.author, subject = "Re: ${msg.subject}", message = "")
                )
                2 -> apiCall(
                    block = { RedditApi.markMessageRead(this, msg.name); Unit },
                    ui = { UiHelpers.toast(this, "Marked read"); load(fresh = true) },
                    onError = { e -> UiHelpers.toast(this, e.message ?: "Failed") }
                )
                3 -> UiHelpers.copyToClipboard(this, "message", msg.body)
                4 -> LinkHandler.open(
                    this,
                    if (msg.context.startsWith("http")) msg.context
                    else "https://www.reddit.com${msg.context}"
                )
            }
            true
        }
        popup.show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_REFRESH, 0, "Refresh")
        menu.add(0, MENU_MARK_ALL, 1, "Mark all read")
        menu.add(0, MENU_NEW_PM, 2, "New message")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            MENU_REFRESH -> {
                load(fresh = true)
                true
            }
            MENU_MARK_ALL -> {
                apiCall(
                    block = { RedditApi.markAllMessagesRead(this); Unit },
                    ui = {
                        UiHelpers.toast(this, "All messages marked read")
                        load(fresh = true)
                    },
                    onError = { e -> UiHelpers.toast(this, e.message ?: "Failed") }
                )
                true
            }
            MENU_NEW_PM -> {
                startActivity(Intent(this, PMSendActivity::class.java))
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    companion object {
        private const val MENU_REFRESH = 9001
        private const val MENU_MARK_ALL = 9002
        private const val MENU_NEW_PM = 9003
    }
}
