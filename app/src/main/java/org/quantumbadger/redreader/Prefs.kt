package org.quantumbadger.redreader

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import androidx.preference.PreferenceManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Preferences access. Settings UI is the copied `res/xml/prefs_*.xml`
 * screens (androidx.preference), whose keys are the `*_key` string
 * resources from the original app; this object reads the subset the shell
 * acts on, plus account/token storage (kept in the same default
 * SharedPreferences file the preference screens write to).
 */
object Prefs {

    lateinit var prefs: SharedPreferences
        private set

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        }
        // Persist a stable device id for the anonymous OAuth device grant.
        if (!prefs.contains(KEY_DEVICE_ID) || prefs.getString(KEY_DEVICE_ID, null).isNullOrEmpty()) {
            prefs.edit().putString(KEY_DEVICE_ID, UUID.randomUUID().toString()).apply()
        }
    }

    private const val KEY_DEVICE_ID = "rr_rust_device_id"
    private const val KEY_USERNAME = "rr_rust_username"
    private const val KEY_ACCESS_TOKEN = "rr_rust_access_token"
    private const val KEY_REFRESH_TOKEN = "rr_rust_refresh_token"
    private const val KEY_TOKEN_EXPIRY = "rr_rust_token_expiry"
    private const val KEY_ASSET_CLIENT_ID = "rr_rust_asset_client_id"
    private const val KEY_FAVOURITE_SUBS = "rr_rust_favourite_subreddits"
    private const val KEY_CUSTOM_SUBS = "rr_rust_custom_subreddits"
    private const val KEY_HIDDEN_POSTS = "rr_rust_hidden_post_ids"
    private const val KEY_READ_POSTS = "rr_rust_read_post_ids"
    private const val KEY_NOTIFICATIONS = "rr_rust_message_notifications"

    // --- appearance: font scales (Settings -> Fonts, original keys) ---

    /** Global font scale (default 1). */
    fun fontScaleGlobal(context: Context): Float {
        val raw = prefs.getString(
            context.getString(R.string.pref_appearance_fontscale_global_key), null
        )
        return UiHelpers.resolveFontScale(raw, null)
    }

    /** Per-category scale; "-1" (use global) and invalid values fall back. */
    fun fontScaleFor(context: Context, keyRes: Int): Float {
        val raw = prefs.getString(context.getString(keyRes), null)
        val globalRaw = prefs.getString(
            context.getString(R.string.pref_appearance_fontscale_global_key), null
        )
        return UiHelpers.resolveFontScale(raw, globalRaw)
    }

    /** Snapshot of every category scale, for change detection on resume. */
    fun allFontScales(context: Context): List<Float> = listOf(
        fontScaleGlobal(context),
        fontScaleFor(context, R.string.pref_appearance_fontscale_posts_key),
        fontScaleFor(context, R.string.pref_appearance_fontscale_post_subtitles_key),
        fontScaleFor(context, R.string.pref_appearance_fontscale_post_header_titles_key),
        fontScaleFor(context, R.string.pref_appearance_fontscale_post_header_subtitles_key),
        fontScaleFor(context, R.string.pref_appearance_fontscale_comment_headers_key),
        fontScaleFor(context, R.string.pref_appearance_fontscale_bodytext_key),
        fontScaleFor(context, R.string.pref_appearance_fontscale_linkbuttons_key)
    )

    val deviceId: String
        get() = prefs.getString(KEY_DEVICE_ID, null) ?: "DO_NOT_TRACK_THIS_DEVICE"

    // --- account ---

    var username: String?
        get() = prefs.getString(KEY_USERNAME, null)?.takeIf { it.isNotEmpty() }
        set(value) = prefs.edit().putString(KEY_USERNAME, value ?: "").apply()

    var accessToken: String?
        get() = prefs.getString(KEY_ACCESS_TOKEN, null)?.takeIf { it.isNotEmpty() }
        set(value) = prefs.edit().putString(KEY_ACCESS_TOKEN, value ?: "").apply()

    var refreshToken: String?
        get() = prefs.getString(KEY_REFRESH_TOKEN, null)?.takeIf { it.isNotEmpty() }
        set(value) = prefs.edit().putString(KEY_REFRESH_TOKEN, value ?: "").apply()

    var tokenExpiryEpochSec: Long
        get() = prefs.getLong(KEY_TOKEN_EXPIRY, 0L)
        set(value) = prefs.edit().putLong(KEY_TOKEN_EXPIRY, value).apply()

    fun clearAccount() {
        username = null
        accessToken = null
        refreshToken = null
        tokenExpiryEpochSec = 0L
    }

    /** Client id bundled via assets/reddit_auth.txt ("" when absent). */
    var assetClientId: String
        get() = prefs.getString(KEY_ASSET_CLIENT_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ASSET_CLIENT_ID, value).apply()

    /** Settings override wins over the bundled client id (original behaviour). */
    fun clientId(context: Context): String {
        val override = prefs.getString(
            context.getString(R.string.pref_reddit_client_id_override_key), ""
        ) ?: ""
        return override.ifEmpty { assetClientId }
    }

    // --- appearance / behaviour (copied preference screens) ---

    fun themeRes(context: Context): Int {
        val value = prefs.getString(
            context.getString(R.string.pref_appearance_theme_key), "red"
        ) ?: "red"
        return when (value) {
            "night" -> R.style.RR_Dark
            "night_lowcontrast" -> R.style.RR_Dark_LowContrast
            "green" -> R.style.RR_Light_Green
            "blue" -> R.style.RR_Light_Blue
            "ltblue" -> R.style.RR_Light_LtBlue
            "orange" -> R.style.RR_Light_Orange
            "auto" -> if (isNight(context)) R.style.RR_Dark else R.style.RR_Light_Red
            else -> R.style.RR_Light_Red // "red" and fallback
        }
    }

    fun isDarkTheme(context: Context): Boolean {
        val value = prefs.getString(
            context.getString(R.string.pref_appearance_theme_key), "red"
        ) ?: "red"
        return when (value) {
            "night", "night_lowcontrast" -> true
            "auto" -> isNight(context)
            else -> false
        }
    }

    private fun isNight(context: Context): Boolean {
        val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    fun showNsfw(context: Context): Boolean =
        prefs.getBoolean(context.getString(R.string.pref_behaviour_nsfw_key), false)

    fun hideReadPosts(context: Context): Boolean =
        prefs.getBoolean(context.getString(R.string.pref_behaviour_hide_read_posts_key), false)

    fun markPostsAsRead(context: Context): Boolean =
        prefs.getBoolean(context.getString(R.string.pref_behaviour_mark_posts_as_read_key), true)

    /**
     * Post layout columns from Appearance settings:
     * list -> 1, grid_2 -> 2, grid_3 -> 3, grid_4 -> 4.
     */
    fun postLayoutColumns(context: Context): Int {
        val value = prefs.getString(
            context.getString(R.string.pref_appearance_post_layout_key), "list"
        ) ?: "list"
        return when (value) {
            "grid_2" -> 2
            "grid_3" -> 3
            "grid_4" -> 4
            else -> 1
        }
    }

    /** Post-type filter: all|text|image|video|gif|link (Rust-side classification). */
    var postTypeFilter: String
        get() = prefs.getString(KEY_POST_TYPE_FILTER, "all") ?: "all"
        set(value) = prefs.edit().putString(KEY_POST_TYPE_FILTER, value).apply()

    private const val KEY_POST_TYPE_FILTER = "rr_rust_post_type_filter"

    /** Posts per page request: 25 / 50 / 100 (ALL -> 100, the API maximum). */
    fun postCount(): Int {
        val value = prefs.getString("pref_behaviour_postcount", "ALL") ?: "ALL"
        return when (value) {
            "R25" -> 25
            "R50" -> 50
            else -> 100
        }
    }

    /** Default post sort from settings, split into (sort, timeFilter). */
    fun defaultPostSort(context: Context): Pair<String, String> {
        val value = prefs.getString(
            context.getString(R.string.pref_behaviour_postsort_key), "hot"
        ) ?: "hot"
        return splitSort(value)
    }

    fun defaultCommentSort(context: Context): String {
        val suggested = prefs.getBoolean(
            context.getString(R.string.pref_behaviour_suggested_commentsort_key), false
        )
        if (!suggested) {
            return prefs.getString(
                context.getString(R.string.pref_behaviour_commentsort_key), "best"
            ) ?: "best"
        }
        return prefs.getString(
            context.getString(R.string.pref_behaviour_commentsort_key), "best"
        ) ?: "best"
    }

    /** `controversial_week` -> ("controversial", "week"); `top_day` likewise. */
    fun splitSort(value: String): Pair<String, String> {
        val parts = value.split("_", limit = 2)
        return if (parts.size == 2) parts[0] to parts[1] else value to ""
    }

    var messageNotifications: Boolean
        get() = prefs.getBoolean(KEY_NOTIFICATIONS, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFICATIONS, value).apply()

    // --- favourites / hidden / read (local state) ---

    fun favouriteSubreddits(): MutableList<String> {
        val raw = prefs.getString(KEY_FAVOURITE_SUBS, "") ?: ""
        return if (raw.isEmpty()) mutableListOf() else raw.split("\n").toMutableList()
    }

    fun setFavouriteSubreddits(list: List<String>) {
        prefs.edit().putString(KEY_FAVOURITE_SUBS, list.joinToString("\n")).apply()
    }

    /** One named user-defined subreddit combination (e.g. "pics+funny"). */
    data class CustomSubreddit(val name: String, val subreddits: String)

    fun customSubreddits(): MutableList<CustomSubreddit> {
        val raw = prefs.getString(KEY_CUSTOM_SUBS, "") ?: ""
        if (raw.isEmpty()) return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                CustomSubreddit(
                    obj.optString("name", ""),
                    obj.optString("subreddits", "")
                )
            }.filter { it.name.isNotEmpty() && it.subreddits.isNotEmpty() }.toMutableList()
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun setCustomSubreddits(list: List<CustomSubreddit>) {
        val arr = JSONArray()
        for (entry in list) {
            arr.put(
                JSONObject()
                    .put("name", entry.name)
                    .put("subreddits", entry.subreddits)
            )
        }
        prefs.edit().putString(KEY_CUSTOM_SUBS, arr.toString()).apply()
    }

    fun hiddenPostIds(): Set<String> =
        (prefs.getString(KEY_HIDDEN_POSTS, "") ?: "").split("\n").filter { it.isNotEmpty() }.toSet()

    fun hidePost(id: String) {
        val next = (hiddenPostIds() + id).toList().takeLast(2000)
        prefs.edit().putString(KEY_HIDDEN_POSTS, next.joinToString("\n")).apply()
    }

    fun readPostIds(): Set<String> =
        (prefs.getString(KEY_READ_POSTS, "") ?: "").split("\n").filter { it.isNotEmpty() }.toSet()

    fun markPostRead(id: String) {
        if (!markPostsAsReadCached) return
        val next = (readPostIds() + id).toList().takeLast(5000)
        prefs.edit().putString(KEY_READ_POSTS, next.joinToString("\n")).apply()
    }

    // Set by markPostRead callers via Prefs.markPostsAsRead(context) once at
    // startup; keeps markPostRead(id) cheap. Defaults to true.
    var markPostsAsReadCached: Boolean = true
}
