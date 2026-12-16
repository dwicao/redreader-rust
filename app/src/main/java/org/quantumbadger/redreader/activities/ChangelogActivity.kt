package org.quantumbadger.redreader.activities

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.UiHelpers

/** Shows the bundled changelog.txt (port of ChangelogActivity). */
class ChangelogActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_text)
        val toolbar: Toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        styleActionBar(toolbar)
        supportActionBar?.title = "Changelog"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val textView: TextView = findViewById(R.id.text)
        apiCall(
            block = {
                assets.open("changelog.txt").bufferedReader().use { it.readText() }
            },
            ui = { text -> textView.text = text },
            onError = { e ->
                textView.text = e.message ?: "Failed to load changelog"
            }
        )
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
