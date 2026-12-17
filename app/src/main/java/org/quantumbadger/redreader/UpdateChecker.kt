package org.quantumbadger.redreader

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-update check (port of the original `update/` package): fetches
 * `version.json` from the dwicao/redreader-rust repo, compares
 * `versionCode`, and offers to download + install the release APK.
 */
object UpdateChecker {

    const val VERSION_JSON_URL =
        "https://raw.githubusercontent.com/dwicao/redreader-rust/main/version.json"

    fun check(activity: Activity, manual: Boolean) {
        val scope = (activity as? LifecycleOwner)?.lifecycleScope
            ?: CoroutineScope(Dispatchers.Main)
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    RedditApi.getBareText(VERSION_JSON_URL)
                }
                val info = RustCore.call(
                    "update.parse_version",
                    JSONObject()
                        .put("text", text)
                        .put("currentCode", BuildConfig.VERSION_CODE)
                )
                if (info.optBoolean("updateAvailable")) {
                    showUpdateDialog(
                        activity,
                        info.optString("version"),
                        info.optString("apkUrl"),
                        info.optString("releaseNotes")
                    )
                } else if (manual) {
                    UiHelpers.toast(activity, "RedReader is up to date (${BuildConfig.VERSION_NAME})")
                }
            } catch (e: Exception) {
                if (manual) {
                    UiHelpers.toast(activity, "Update check failed: ${e.message}")
                }
            }
        }
    }

    private fun showUpdateDialog(
        activity: Activity, versionName: String, apkUrl: String, notes: String
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        AlertDialog.Builder(activity)
            .setTitle("Update available: $versionName")
            .setMessage(
                buildString {
                    append("A new version of RedReader (Rust port) is available.")
                    if (notes.isNotEmpty()) append("\n\n").append(notes)
                }
            )
            .setPositiveButton("Download and install") { _, _ ->
                if (apkUrl.isNotEmpty()) downloadAndInstall(activity, apkUrl)
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun downloadAndInstall(activity: Activity, apkUrl: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            UiHelpers.toast(activity, "Allow installing apps, then check for updates again")
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            runCatching { activity.startActivity(intent) }
            return
        }
        // Progress dialog: bar + percent/size label, Cancel button (and
        // back/outside dismiss) cancels the download job mid-stream.
        val density = activity.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        val statusText = TextView(activity).apply { text = "Downloading update…" }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(progressBar)
            addView(statusText)
        }
        val scope = (activity as LifecycleOwner).lifecycleScope
        var downloadJob: kotlinx.coroutines.Job? = null
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Downloading update")
            .setView(layout)
            .setNegativeButton("Cancel") { _, _ -> downloadJob?.cancel() }
            .setOnCancelListener { downloadJob?.cancel() }
            .create()
        fun reportProgress(downloaded: Long, total: Long) {
            val label = if (total > 0) {
                val pct = (downloaded * 100 / total).toInt()
                progressBar.isIndeterminate = false
                progressBar.progress = pct
                "Downloading… $pct% (${formatBytes(downloaded)} / ${formatBytes(total)})"
            } else {
                progressBar.isIndeterminate = true
                "Downloading… ${formatBytes(downloaded)}"
            }
            statusText.text = label
        }
        downloadJob = scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    download(activity, apkUrl) { downloaded, total ->
                        withContext(Dispatchers.Main) { reportProgress(downloaded, total) }
                    }
                }
                dialog.dismiss()
                val uri = FileProvider.getUriForFile(
                    activity, "org.quantumbadger.redreader.fileprovider", file
                )
                val install = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(install)
            } catch (e: CancellationException) {
                dialog.dismiss()
                UiHelpers.toast(activity, "Download cancelled")
                throw e
            } catch (e: Exception) {
                dialog.dismiss()
                UiHelpers.toast(activity, "Download failed: ${e.message}")
            }
        }
        dialog.show()
    }

    private fun formatBytes(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
            else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    /** Chunked download reporting (downloaded,total); total=-1 when the
     *  server sends no length. Cancellation deletes the partial file. */
    private suspend fun download(
        activity: Activity,
        apkUrl: String,
        onProgress: suspend (Long, Long) -> Unit
    ): File {
        val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
        val file = File(dir, "RedReader-update.apk")
        val conn = URL(apkUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 30000
        conn.readTimeout = 120000
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${conn.responseCode}")
            }
            val total = conn.contentLengthLong
            var downloaded = 0L
            var completed = false
            try {
                conn.inputStream.use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            onProgress(downloaded, total)
                        }
                    }
                }
                completed = true
                return file
            } finally {
                if (!completed) runCatching { file.delete() }
            }
        } finally {
            conn.disconnect()
        }
    }
}
