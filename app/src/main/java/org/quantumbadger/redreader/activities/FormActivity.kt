package org.quantumbadger.redreader.activities

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.R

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
