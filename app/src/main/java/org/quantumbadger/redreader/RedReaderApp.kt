package org.quantumbadger.redreader

import android.app.Application
import android.util.Log

/** Application entry point: preferences, bundled client id, Rust core check. */
class RedReaderApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // Crash reports + logs go to Download/redreader-rust/ (see CrashLog).
        CrashLog.install(this)
        Prefs.init(this)
        Prefs.markPostsAsReadCached = Prefs.markPostsAsRead(this)
        loadBundledClientId()
        if (!RustCore.available) {
            Log.e("RedReader", "libredreader_core.so could not be loaded")
        }
    }

    /**
     * Port of `RedditOAuth.init`: the client id ships in
     * `assets/reddit_auth.txt` formatted as `"client_id"` (a quoted string).
     * The file is gitignored in this repo; when absent the user can set the
     * id under Settings -> Network -> Reddit client ID override.
     */
    private fun loadBundledClientId() {
        if (Prefs.assetClientId.isNotEmpty()) return
        try {
            val contents = assets.open("reddit_auth.txt").bufferedReader().use { it.readText() }
            val parts = contents.split("\"")
            if (parts.size == 3) {
                val id = parts[1].trim()
                if (id.isNotEmpty() && !id.startsWith("YOUR_") && !id.startsWith("REPLACE")) {
                    Prefs.assetClientId = id
                }
            }
        } catch (e: Exception) {
            Log.i("RedReader", "No bundled reddit_auth.txt client id", e)
        }
    }
}
