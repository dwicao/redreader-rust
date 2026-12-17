package org.quantumbadger.redreader.activities

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.UiHelpers

/**
 * Shared scaffold for the simple text-entry screens (reply, edit, PM,
 * submit, bug report) built on `activity_form.xml`. Subclasses configure
 * which fields are visible and implement [onSend].
 */
abstract class FormActivity : BaseActivity() {

    lateinit var label1: TextView
    lateinit var label2: TextView
    lateinit var label3: TextView
    lateinit var field1: EditText
    lateinit var field2: EditText
    lateinit var field3: EditText
    lateinit var check1: CheckBox
    lateinit var check2: CheckBox
    lateinit var sendButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_form)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        label1 = findViewById(R.id.label1)
        label2 = findViewById(R.id.label2)
        label3 = findViewById(R.id.label3)
        field1 = findViewById(R.id.field1)
        field2 = findViewById(R.id.field2)
        field3 = findViewById(R.id.field3)
        check1 = findViewById(R.id.check1)
        check2 = findViewById(R.id.check2)
        sendButton = findViewById(R.id.send)

        setupFields()
        sendButton.setOnClickListener { onSend() }
        installDraft()
    }

    // --- drafts (main text field, per-screen) -------------------------------

    private fun draftKey(): String = "rr_draft_" + javaClass.simpleName

    private fun installDraft() {
        val saved = Prefs.prefs.getString(draftKey(), "") ?: ""
        if (saved.isNotEmpty() && field3.text.isEmpty() && field3.visibility == View.VISIBLE) {
            field3.setText(saved)
            field3.setSelection(field3.text.length)
        }
        field3.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                Prefs.prefs.edit().putString(draftKey(), s?.toString() ?: "").apply()
            }
        })
    }

    override fun onDestroy() {
        // A successful send disables the button and finishes: drop the draft.
        runCatching {
            if (isFinishing && !sendButton.isEnabled) {
                Prefs.prefs.edit().remove(draftKey()).apply()
            }
        }
        super.onDestroy()
    }

    // --- markdown preview + formatting toolbar ------------------------------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_PREVIEW, 0, "Preview")
        menu.add(0, MENU_BOLD, 1, "Bold")
        menu.add(0, MENU_ITALIC, 2, "Italic")
        menu.add(0, MENU_QUOTE, 3, "Quote")
        menu.add(0, MENU_SPOILER, 4, "Spoiler")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        MENU_PREVIEW -> { showMarkdownPreview(); true }
        MENU_BOLD -> { wrapSelection("**", "**"); true }
        MENU_ITALIC -> { wrapSelection("*", "*"); true }
        MENU_QUOTE -> { insertAtCursor("> "); true }
        MENU_SPOILER -> { wrapSelection("||", "||"); true }
        else -> super.onOptionsItemSelected(item)
    }

    private fun editableTarget(): EditText =
        listOf(field3, field2, field1).firstOrNull {
            it.visibility == View.VISIBLE && it.isFocused
        } ?: field3.takeIf { it.visibility == View.VISIBLE } ?: field1

    private fun wrapSelection(before: String, after: String) {
        val field = editableTarget()
        val start = field.selectionStart.coerceAtLeast(0)
        val end = field.selectionEnd.coerceAtLeast(start)
        val selected = field.text.subSequence(start, end).toString()
        val insert = if (selected.isEmpty()) "text" else selected
        field.text.replace(start, end, before + insert + after)
        field.setSelection(start + before.length, start + before.length + insert.length)
        field.requestFocus()
    }

    private fun insertAtCursor(text: String) {
        val field = editableTarget()
        val start = field.selectionStart.coerceAtLeast(0)
        val end = field.selectionEnd.coerceAtLeast(start)
        field.text.replace(start, end, text)
        field.setSelection(start + text.length)
        field.requestFocus()
    }

    private fun showMarkdownPreview() {
        val markdown = text(3).ifEmpty { text(2) }
        if (markdown.isBlank()) {
            UiHelpers.toast(this, "Nothing to preview")
            return
        }
        val body = TextView(this).apply {
            setPadding(48, 32, 48, 32)
            textSize = 15f
        }
        UiHelpers.setBodyHtml(this, body, UiHelpers.markdownHtml(markdown))
        val scroll = ScrollView(this).apply { addView(body) }
        AlertDialog.Builder(this)
            .setTitle("Preview")
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    companion object {
        private const val MENU_PREVIEW = 9001
        private const val MENU_BOLD = 9002
        private const val MENU_ITALIC = 9003
        private const val MENU_QUOTE = 9004
        private const val MENU_SPOILER = 9005
    }

    protected abstract fun setupFields()

    protected abstract fun onSend()

    protected fun showField(which: Int, label: String, initial: String = "", hint: String = "") {
        when (which) {
            1 -> {
                label1.visibility = View.VISIBLE
                label1.text = label
                field1.visibility = View.VISIBLE
                field1.setText(initial)
                field1.hint = hint
            }
            2 -> {
                label2.visibility = View.VISIBLE
                label2.text = label
                field2.visibility = View.VISIBLE
                field2.setText(initial)
                field2.hint = hint
            }
            else -> {
                label3.visibility = View.VISIBLE
                label3.text = label
                field3.visibility = View.VISIBLE
                field3.setText(initial)
                field3.hint = hint
            }
        }
    }

    protected fun hideField(which: Int) {
        when (which) {
            1 -> {
                label1.visibility = View.GONE
                field1.visibility = View.GONE
            }
            2 -> {
                label2.visibility = View.GONE
                field2.visibility = View.GONE
            }
            else -> {
                label3.visibility = View.GONE
                field3.visibility = View.GONE
            }
        }
    }

    protected fun text(which: Int): String = when (which) {
        1 -> field1.text.toString()
        2 -> field2.text.toString()
        else -> field3.text.toString()
    }

    protected fun setSendEnabled(enabled: Boolean) {
        sendButton.isEnabled = enabled
        sendButton.text = if (enabled) sendLabel() else "Sending…"
    }

    protected open fun sendLabel(): String = "Send"

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
