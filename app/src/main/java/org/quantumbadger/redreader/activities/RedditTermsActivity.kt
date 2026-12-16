package org.quantumbadger.redreader.activities

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.R

/** Reddit user agreement acknowledgement screen (port of RedditTermsActivity). */
class RedditTermsActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_text)
        val toolbar: Toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        styleActionBar(toolbar)
        supportActionBar?.title = "Reddit terms"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val textView: TextView = findViewById(R.id.text)
        textView.text = buildString {
            append(getString(R.string.reddit_terms_error_title))
            append("\n\n")
            append(getString(R.string.reddit_terms_error_message))
            append("\n\nFull agreement: https://www.redditinc.com/policies/user-agreement")
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
