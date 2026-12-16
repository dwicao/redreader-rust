package org.quantumbadger.redreader.activities

import android.content.Intent
import android.os.Build
import org.quantumbadger.redreader.BuildConfig
import org.quantumbadger.redreader.RustCore

/** Bug report composer (port of BugReportActivity): sends via mail/share. */
class BugReportActivity : FormActivity() {

    override fun setupFields() {
        supportActionBar?.title = "Bug report"
        showField(1, "Subject")
        hideField(2)
        showField(3, "Description (device info is appended automatically)")
        sendButton.text = "Send report"
    }

    override fun onSend() {
        val subject = text(1).trim().ifEmpty { "RedReader Rust bug report" }
        val description = text(3)
        val body = buildString {
            append(description)
            append("\n\n--- Device info ---\n")
            append("App: ").append(BuildConfig.APPLICATION_ID)
                .append(" ").append(BuildConfig.VERSION_NAME)
                .append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
            append("Rust core: ").append(RustCore.coreVersion() ?: "unavailable").append("\n")
            append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            append("Manufacturer: ").append(Build.MANUFACTURER)
                .append("  Model: ").append(Build.MODEL).append("\n")
        }
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = android.net.Uri.parse("mailto:")
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            val chooser = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, body)
            }
            startActivity(Intent.createChooser(chooser, "Send bug report"))
        }
        finish()
    }

    override fun sendLabel(): String = "Send report"
}
