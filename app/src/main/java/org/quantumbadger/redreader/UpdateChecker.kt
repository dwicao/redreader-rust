package org.quantumbadger.redreader

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
        val scope = (activity as LifecycleOwner).lifecycleScope
        scope.launch {
            UiHelpers.toast(activity, "Downloading update…")
            try {
                val file = withContext(Dispatchers.IO) { download(activity, apkUrl) }
                val uri = FileProvider.getUriForFile(
                    activity, "org.quantumbadger.redreader.fileprovider", file
                )
                val install = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(install)
            } catch (e: Exception) {
                UiHelpers.toast(activity, "Download failed: ${e.message}")
            }
        }
    }

    private fun download(activity: Activity, apkUrl: String): File {
        val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
        val file = File(dir, "RedReader-update.apk")
        val conn = URL(apkUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 30000
        conn.readTimeout = 120000
        if (conn.responseCode !in 200..299) {
            throw IllegalStateException("HTTP ${conn.responseCode}")
        }
        conn.inputStream.use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        conn.disconnect()
        return file
    }
}
