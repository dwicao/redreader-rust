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
            prefs.registerOnSharedPreferenceChangeListener(prefChangeListener)
        }
        // Persist a stable device id for the anonymous OAuth device grant.
        if (!prefs.contains(KEY_DEVICE_ID) || prefs.getString(KEY_DEVICE_ID, null).isNullOrEmpty()) {
            prefs.edit().putString(KEY_DEVICE_ID, UUID.randomUUID().toString()).apply()
        }
        migrateLayoutDefaults(context)
    }

    /**
     * One-time move to the current defaults (2-column grid, indent
     * lines + colourful bars on): installs carrying the former
     * defaults ("list"/off, persisted by the settings screens) are
     * switched once, along with fresh installs that only ever had the
     * getters' fallbacks. An explicit grid_3/grid_4 choice is kept,
     * and the marker ensures a later deliberate choice is untouched.
     */
    private fun migrateLayoutDefaults(context: Context) {
        if (prefs.contains(KEY_LAYOUT_DEFAULTS_MIGRATED)) return
        // Best-effort: a malformed stored value must never block startup
        // (the getters fall back on their own); retry next launch.
        runCatching {
            val layoutKey = context.getString(R.string.pref_appearance_post_layout_key)
            val indentKey = context.getString(R.string.pref_appearance_indentlines_key)
            val colorfulKey = context.getString(
                R.string.pref_appearance_indentlines_colorful_key
            )
            val migrated = migratedLayoutDefaults(
                if (prefs.contains(layoutKey)) prefs.getString(layoutKey, null) else null,
                if (prefs.contains(indentKey)) prefs.getBoolean(indentKey, false) else null,
                if (prefs.contains(colorfulKey)) prefs.getBoolean(colorfulKey, false) else null
            )
            prefs.edit()
                .putString(layoutKey, migrated.layout)
                .putBoolean(indentKey, migrated.indentLines)
                .putBoolean(colorfulKey, migrated.colorfulIndentLines)
                .putBoolean(KEY_LAYOUT_DEFAULTS_MIGRATED, true)
                .apply()
        }
    }

    /** Effective layout-related defaults after [migrateLayoutDefaults]. */
    data class LayoutDefaults(
        val layout: String,
        val indentLines: Boolean,
        val colorfulIndentLines: Boolean
    )

    /**
     * Pure decision behind [migrateLayoutDefaults]: absent or former
     * "list" default becomes "grid_2" (explicit grid_3/grid_4 kept);
     * indent lines end up shown and colourful (absent or former off
     * both flip on, once). Kept Android-free for JVM tests.
     */
    fun migratedLayoutDefaults(
        currentLayout: String?,
        @Suppress("UNUSED_PARAMETER") indentLines: Boolean?,
        @Suppress("UNUSED_PARAMETER") colorfulIndentLines: Boolean?
    ): LayoutDefaults = LayoutDefaults(
        layout = if (currentLayout.isNullOrEmpty() || currentLayout == "list") {
            "grid_2"
        } else {
            currentLayout
        },
        indentLines = true,
        colorfulIndentLines = true
    )

    private const val KEY_DEVICE_ID = "rr_rust_device_id"
    private const val KEY_USERNAME = "rr_rust_username"
    private const val KEY_ACCESS_TOKEN = "rr_rust_access_token"
    private const val KEY_REFRESH_TOKEN = "rr_rust_refresh_token"
    private const val KEY_TOKEN_EXPIRY = "rr_rust_token_expiry"
    private const val KEY_ASSET_CLIENT_ID = "rr_rust_asset_client_id"
    private const val KEY_FAVOURITE_SUBS = "rr_rust_favourite_subreddits"
    private const val KEY_CUSTOM_SUBS = "rr_rust_custom_subreddits"
    private const val KEY_HIDDEN_POSTS = "rr_rust_hidden_post_ids"
    private const val KEY_LOCAL_SAVED_POSTS = "rr_rust_local_saved_posts"
    private const val KEY_READ_POSTS = "rr_rust_read_post_ids"
    private const val KEY_NOTIFICATIONS = "rr_rust_message_notifications"
    private const val KEY_LAYOUT_DEFAULTS_MIGRATED = "rr_rust_layout_defaults_grid2_v1"

    // --- parsed-value snapshot (rust36) ------------------------------------
    // Font scales and the numeric/list settings below were previously
    // parsed one getter at a time (a JNI call each, on every adapter
    // refresh). ensureSnapshot() now fetches them all in ONE Rust call
    // (`prefs.snapshot`); raw values still come from SharedPreferences
    // here. Any preference change invalidates the snapshot. Getters fall
    // back to direct parsing if the snapshot cannot be built.

    private val snapshotLock = Any()

    @Volatile
    private var snapshotValues: JSONObject? = null

    @Volatile
    private var snapshotFonts: JSONArray? = null

    private val prefChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            synchronized(snapshotLock) {
                snapshotValues = null
                snapshotFonts = null
            }
        }

    /** Category font-scale keys in snapshot order (index = fonts index - 1). */
    private val fontCategoryKeys = listOf(
        R.string.pref_appearance_fontscale_posts_key,
        R.string.pref_appearance_fontscale_post_subtitles_key,
        R.string.pref_appearance_fontscale_post_header_titles_key,
        R.string.pref_appearance_fontscale_post_header_subtitles_key,
        R.string.pref_appearance_fontscale_comment_headers_key,
        R.string.pref_appearance_fontscale_bodytext_key,
        R.string.pref_appearance_fontscale_linkbuttons_key
    )

    private fun ensureSnapshot(context: Context) {
        if (snapshotValues != null) return
        synchronized(snapshotLock) {
            if (snapshotValues != null) return
            runCatching {
                val globalRaw = prefs.getString(
                    context.getString(R.string.pref_appearance_fontscale_global_key), null
                ) ?: ""
                val fontVals = JSONArray()
                for (res in fontCategoryKeys) {
                    fontVals.put(prefs.getString(context.getString(res), null) ?: "")
                }
                val nums = JSONArray()
                fun num(
                    id: String, kind: String, raw: String, fallback: Number,
                    raw2: String = ""
                ) {
                    nums.put(
                        JSONObject()
                            .put("id", id)
                            .put("kind", kind)
                            .put("raw", raw)
                            .put("raw2", raw2)
                            .put("fallback", fallback)
                    )
                }
                num(
                    "commentMinScore", "int",
                    stringPref(context, R.string.pref_behaviour_comment_min_key, "-4"), -4
                )
                num(
                    "lineSpacing", "float",
                    stringPref(context, R.string.pref_appearance_linespacing_global_key, "1"), 1.0
                )
                num(
                    "minCommentHeight", "int",
                    stringPref(context, R.string.pref_accessibility_min_comment_height_key, "0"), 0
                )
                num(
                    "cacheListingMs", "hours_ms",
                    stringPref(context, R.string.pref_cache_maxage_listing_key, ""), 1L
                )
                num(
                    "cacheImageMs", "hours_ms",
                    stringPref(context, R.string.pref_cache_maxage_image_key, ""), 720L
                )
                num(
                    "cacheEntryMs", "hours_ms",
                    stringPref(context, R.string.pref_cache_maxage_entry_key, ""), 720L
                )
                num(
                    "thumbRatio", "ratio64",
                    stringPref(context, R.string.pref_images_thumbnail_size_key, "64"), 0
                )
                num(
                    "inlineMaxHeight", "max_height",
                    stringPref(context, R.string.pref_images_inline_comment_media_max_height_key, ""),
                    0,
                    stringPref(
                        context,
                        R.string.pref_images_inline_comment_media_max_height_custom_key, "240"
                    )
                )
                num(
                    "keywordFilter", "split",
                    stringPref(context, R.string.pref_behaviour_keyword_filter_key, ""), 0
                )
                num(
                    "domainFilter", "split",
                    stringPref(context, R.string.pref_behaviour_domain_filter_key, ""), 0
                )
                num(
                    "reactionDomains", "split",
                    stringPref(
                        context, R.string.pref_behaviour_reaction_gif_domains_key,
                        "giphy.com, gph.is, tenor.com"
                    ), 0
                )
                val out = RustCore.call(
                    "prefs.snapshot",
                    JSONObject()
                        .put(
                            "fonts",
                            JSONObject().put("global", globalRaw).put("values", fontVals)
                        )
                        .put("nums", nums)
                )
                snapshotFonts = out.optJSONArray("fonts")
                snapshotValues = out.optJSONObject("values")
            }
        }
    }

    private fun snapshotLong(id: String): Long? =
        snapshotValues?.takeIf { it.has(id) }?.optLong(id)

    private fun snapshotDouble(id: String): Double? =
        snapshotValues?.takeIf { it.has(id) }?.optDouble(id)

    private fun snapshotList(id: String): List<String>? {
        val arr = snapshotValues?.takeIf { it.has(id) }?.optJSONArray(id) ?: return null
        return List(arr.length()) { arr.optString(it) }
    }

    // --- appearance: font scales (Settings -> Fonts, original keys) ---

    /** Global font scale (default 1). */
    fun fontScaleGlobal(context: Context): Float {
        ensureSnapshot(context)
        snapshotFonts?.let { return it.optDouble(0, 1.0).toFloat() }
        val raw = prefs.getString(
            context.getString(R.string.pref_appearance_fontscale_global_key), null
        )
        return UiHelpers.resolveFontScale(raw, null)
    }

    /** Per-category scale; "-1" (use global) and invalid values fall back. */
    fun fontScaleFor(context: Context, keyRes: Int): Float {
        ensureSnapshot(context)
        val index = fontCategoryKeys.indexOf(keyRes)
        if (index >= 0) {
            snapshotFonts?.let { return it.optDouble(index + 1, 1.0).toFloat() }
        }
        val raw = prefs.getString(context.getString(keyRes), null)
        val globalRaw = prefs.getString(
            context.getString(R.string.pref_appearance_fontscale_global_key), null
        )
        return UiHelpers.resolveFontScale(raw, globalRaw)
    }

    /** Snapshot of every category scale, for change detection on resume. */
    fun allFontScales(context: Context): List<Float> {
        ensureSnapshot(context)
        snapshotFonts?.let { fonts ->
            return List(8) { fonts.optDouble(it, 1.0).toFloat() }
        }
        return listOf(
            fontScaleGlobal(context),
            fontScaleFor(context, R.string.pref_appearance_fontscale_posts_key),
            fontScaleFor(context, R.string.pref_appearance_fontscale_post_subtitles_key),
            fontScaleFor(context, R.string.pref_appearance_fontscale_post_header_titles_key),
            fontScaleFor(context, R.string.pref_appearance_fontscale_post_header_subtitles_key),
            fontScaleFor(context, R.string.pref_appearance_fontscale_comment_headers_key),
            fontScaleFor(context, R.string.pref_appearance_fontscale_bodytext_key),
            fontScaleFor(context, R.string.pref_appearance_fontscale_linkbuttons_key)
        )
    }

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
        val kind = RustCore.call(
            "prefs.theme_kind",
            JSONObject().put("value", value).put("isNight", isNight(context))
        ).optString("kind")
        return when (kind) {
            "dark" -> R.style.RR_Dark
            "dark_lowcontrast" -> R.style.RR_Dark_LowContrast
            "light_green" -> R.style.RR_Light_Green
            "light_blue" -> R.style.RR_Light_Blue
            "light_ltblue" -> R.style.RR_Light_LtBlue
            "light_orange" -> R.style.RR_Light_Orange
            else -> R.style.RR_Light_Red // "red" and fallback
        }
    }

    fun isDarkTheme(context: Context): Boolean {
        val value = prefs.getString(
            context.getString(R.string.pref_appearance_theme_key), "red"
        ) ?: "red"
        return RustCore.call(
            "prefs.theme_is_dark",
            JSONObject().put("value", value).put("isNight", isNight(context))
        ).optBoolean("dark")
    }

    private fun isNight(context: Context): Boolean {
        val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    fun showNsfw(context: Context): Boolean =
        prefs.getBoolean(context.getString(R.string.pref_behaviour_nsfw_key), false)

    fun hideReadPosts(context: Context): Boolean =
        prefs.getBoolean(context.getString(R.string.pref_behaviour_hide_read_posts_key), false)

    fun setHideReadPosts(context: Context, hide: Boolean) {
        prefs.edit().putBoolean(
            context.getString(R.string.pref_behaviour_hide_read_posts_key), hide
        ).apply()
    }

    /** Infinity Mode: remembered mute state across videos and restarts. */
    fun infinityMuted(context: Context): Boolean =
        prefs.getBoolean(context.getString(R.string.pref_infinity_muted_key), false)

    fun setInfinityMuted(context: Context, muted: Boolean) {
        prefs.edit().putBoolean(
            context.getString(R.string.pref_infinity_muted_key), muted
        ).apply()
    }

    /** Infinity Mode: whether the right rail buttons are shown
     *  (hidden by default for a clean fullscreen view). */
    fun infinityRailVisible(context: Context): Boolean =
        prefs.getBoolean(context.getString(R.string.pref_infinity_rail_visible_key), false)

    fun setInfinityRailVisible(context: Context, visible: Boolean) {
        prefs.edit().putBoolean(
            context.getString(R.string.pref_infinity_rail_visible_key), visible
        ).apply()
    }

    fun markPostsAsRead(context: Context): Boolean =
        prefs.getBoolean(context.getString(R.string.pref_behaviour_mark_posts_as_read_key), true)

    /**
     * Post layout columns from Appearance settings:
     * list -> 1, grid_2 -> 2, grid_3 -> 3, grid_4 -> 4.
     */
    fun postLayoutColumns(context: Context): Int {
        val value = prefs.getString(
            context.getString(R.string.pref_appearance_post_layout_key), "grid_2"
        ) ?: "grid_2"
        return RustCore.call(
            "prefs.post_layout_columns", JSONObject().put("value", value)
        ).optInt("columns", 1)
    }

    /** Post-type filter: all|text|image|video|gif|link (Rust-side classification). */
    var postTypeFilter: String
        get() = prefs.getString(KEY_POST_TYPE_FILTER, "all") ?: "all"
        set(value) = prefs.edit().putString(KEY_POST_TYPE_FILTER, value).apply()

    private const val KEY_POST_TYPE_FILTER = "rr_rust_post_type_filter"

    /** Posts per page request: 25 / 50 / 100 (ALL -> 100, the API maximum). */
    fun postCount(): Int {
        val value = prefs.getString("pref_behaviour_postcount", "ALL") ?: "ALL"
        return RustCore.call(
            "prefs.post_count", JSONObject().put("value", value)
        ).optInt("count", 100)
    }

    private const val KEY_SORT_DEFAULT_MIGRATED = "rr_rust_sort_default_migrated_v60"

    /**
     * One-time migration (rust60): stored values equal to the old built-in
     * defaults ("hot"/"new") become "top_day" so the new default takes
     * effect on devices that saved the old default. Runs once; afterwards
     * whatever the user picks in Settings is respected, including "hot".
     */
    private fun migrateSortDefaults(context: Context) {
        if (prefs.getBoolean(KEY_SORT_DEFAULT_MIGRATED, false)) return
        val editor = prefs.edit()
        val migrations = listOf(
            R.string.pref_behaviour_postsort_key to "hot",
            R.string.pref_behaviour_user_postsort_key to "new",
            R.string.pref_behaviour_multi_postsort_key to "hot"
        )
        for ((keyRes, oldDefault) in migrations) {
            val key = context.getString(keyRes)
            if (prefs.getString(key, null) == oldDefault) {
                editor.putString(key, "top_day")
            }
        }
        editor.putBoolean(KEY_SORT_DEFAULT_MIGRATED, true).apply()
    }

    /** Default post sort from settings, split into (sort, timeFilter). */
    fun defaultPostSort(context: Context): Pair<String, String> {
        migrateSortDefaults(context)
        val value = prefs.getString(
            context.getString(R.string.pref_behaviour_postsort_key), "top_day"
        ) ?: "top_day"
        return splitSort(value)
    }

    fun defaultCommentSort(context: Context): String =
        prefs.getString(
            context.getString(R.string.pref_behaviour_commentsort_key), "best"
        ) ?: "best"

    /** `controversial_week` -> ("controversial", "week"); `top_day` likewise. */
    fun splitSort(value: String): Pair<String, String> {
        val r = RustCore.call("prefs.split_sort", JSONObject().put("value", value))
        return r.optString("sort") to r.optString("timeFilter")
    }

    var messageNotifications: Boolean
        get() = prefs.getBoolean(KEY_NOTIFICATIONS, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFICATIONS, value).apply()

    // --- preference wiring for the copied Settings screens -----------------
    // Fallbacks preserve the port's current behaviour when a key was never
    // set; once the user changes the setting, the stored value wins.

    private fun boolPref(context: Context, res: Int, fallback: Boolean): Boolean =
        runCatching { prefs.getBoolean(context.getString(res), fallback) }.getOrDefault(fallback)

    private fun stringPref(context: Context, res: Int, fallback: String): String =
        runCatching { prefs.getString(context.getString(res), fallback) }
            .getOrNull() ?: fallback

    private fun stringSetPref(context: Context, res: Int): Set<String>? =
        runCatching { prefs.getStringSet(context.getString(res), null) }.getOrNull()

    fun notificationsEnabled(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_notifications_key, true)

    fun keepScreenAwake(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_keep_screen_awake_key, false)

    fun blockScreenshots(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_block_screenshots_key, false)

    fun screenOrientation(context: Context): String =
        stringPref(context, R.string.pref_behaviour_screenorientation_key, "auto")

    fun swipeRefreshEnabled(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_enable_swipe_refresh_key, true)

    /** link | comments | title_comments (absent keeps the port's tap=user comments). */
    fun postTapAction(context: Context): String =
        stringPref(context, R.string.pref_behaviour_post_tap_action_key, "comments")

    fun selfPostTapAction(context: Context): String =
        stringPref(context, R.string.pref_behaviour_self_post_tap_actions_key, "collapse")

    fun commentTapAction(context: Context): String =
        stringPref(context, R.string.pref_behaviour_actions_comment_tap_key, "collapse")

    fun commentLongClickAction(context: Context): String =
        stringPref(context, R.string.pref_behaviour_actions_comment_longclick_key, "action_menu")

    fun markReadOnScroll(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_mark_posts_as_read_on_scroll_key, false)

    fun hideFewComments(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_hide_few_comments_key, false)

    fun commentMinScore(context: Context): Int {
        ensureSnapshot(context)
        snapshotLong("commentMinScore")?.let { return it.toInt() }
        return stringPref(context, R.string.pref_behaviour_comment_min_key, "-4").trim().toIntOrNull() ?: -4
    }

    fun collapseBotComments(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_collapse_bot_comments_key, false)

    fun collapseStickyMode(context: Context): String =
        stringPref(context, R.string.pref_behaviour_collapse_sticky_comments_key, "only_bots")

    fun collapseReactionGifs(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_collapse_reaction_gifs_key, false)

    fun reactionGifDomains(context: Context): List<String> {
        ensureSnapshot(context)
        val parsed = snapshotList("reactionDomains") ?: run {
            val raw = stringPref(
                context, R.string.pref_behaviour_reaction_gif_domains_key,
                "giphy.com, gph.is, tenor.com"
            )
            raw.split(Regex("[,\\s]+")).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        }
        return parsed.ifEmpty { listOf("giphy.com", "gph.is", "tenor.com") }
    }

    private fun filterTerms(context: Context, res: Int): List<String> =
        stringPref(context, res, "").split(Regex("[,\\s]+"))
            .map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    fun keywordFilterTerms(context: Context): List<String> {
        ensureSnapshot(context)
        return snapshotList("keywordFilter")
            ?: filterTerms(context, R.string.pref_behaviour_keyword_filter_key)
    }

    fun domainFilterTerms(context: Context): List<String> {
        ensureSnapshot(context)
        return snapshotList("domainFilter")
            ?: filterTerms(context, R.string.pref_behaviour_domain_filter_key)
    }

    fun sharingDomain(context: Context): String =
        stringPref(context, R.string.pref_behaviour_sharing_domain_key, "standard_reddit")

    fun sharingIncludeDesc(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_sharing_include_desc_key, false)

    fun useInternalBrowser(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_useinternalbrowser_key, false)

    fun useCustomTabs(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_usecustomtabs_key, false)

    fun userPostSort(context: Context): Pair<String, String> {
        migrateSortDefaults(context)
        return splitSort(
            stringPref(context, R.string.pref_behaviour_user_postsort_key, "top_day")
        )
    }

    fun multiPostSort(context: Context): Pair<String, String> {
        migrateSortDefaults(context)
        return splitSort(
            stringPref(context, R.string.pref_behaviour_multi_postsort_key, "top_day")
        )
    }

    fun hideCommentsFromBlockedUsers(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_hide_comments_from_blocked_users_key, true)

    fun highlightOwnUsername(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_highlight_own_username_key, true)

    fun indentLinesEnabled(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_indentlines_key, true)

    fun indentLinesColorful(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_indentlines_colorful_key, true)

    fun lineSpacing(context: Context): Float {
        ensureSnapshot(context)
        snapshotDouble("lineSpacing")?.let { return it.toFloat() }
        return stringPref(context, R.string.pref_appearance_linespacing_global_key, "1")
            .trim().toFloatOrNull() ?: 1f
    }

    fun linkTextClickable(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_link_text_clickable_key, true)

    fun hideToolbarOnScroll(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_hide_toolbar_on_scroll_key, true)

    fun commentsFloatingToolbar(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_comments_show_floating_toolbar_key, true)

    fun imageViewerFloatingToolbar(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_image_viewer_show_floating_toolbar_key, true)

    fun showCommentsButton(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_post_show_comments_button_key, true)

    fun thumbnailsNsfwShow(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_thumbnails_nsfw_show_key, false)

    fun thumbnailsSpoilerShow(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_thumbnails_spoiler_show_key, false)

    /** always | wifionly | never (absent keeps thumbnails on, as today). */
    fun thumbnailsShowListMode(context: Context): String =
        stringPref(context, R.string.pref_appearance_thumbnails_show_list_key, "always")

    fun subtitleItems(context: Context): List<String>? =
        stringSetPref(context, R.string.pref_appearance_post_subtitle_items_key)?.toList()

    fun commentHeaderItems(context: Context): List<String>? =
        stringSetPref(context, R.string.pref_appearance_comment_header_items_key)?.toList()

    fun cacheMaxAgeListingMs(context: Context): Long {
        ensureSnapshot(context)
        snapshotLong("cacheListingMs")?.let { return it }
        return (stringPref(context, R.string.pref_cache_maxage_listing_key, "").trim().toLongOrNull()
            ?: 1L) * 3_600_000L
    }

    fun cacheMaxAgeImageMs(context: Context): Long {
        ensureSnapshot(context)
        snapshotLong("cacheImageMs")?.let { return it }
        return (stringPref(context, R.string.pref_cache_maxage_image_key, "").trim().toLongOrNull()
            ?: 720L) * 3_600_000L
    }

    fun cacheMaxAgeEntryMs(context: Context): Long {
        ensureSnapshot(context)
        snapshotLong("cacheEntryMs")?.let { return it }
        return (stringPref(context, R.string.pref_cache_maxage_entry_key, "").trim().toLongOrNull()
            ?: 720L) * 3_600_000L
    }

    /** always | wifionly | never (original default: wifionly). */
    fun precacheImagesMode(context: Context): String =
        stringPref(context, R.string.pref_cache_precache_images_list_key, "wifionly")

    /** Thumbnail load-size multiplier from the stored dp value (64 = 1x). */
    fun thumbnailSizeRatio(context: Context): Float {
        ensureSnapshot(context)
        snapshotDouble("thumbRatio")?.let { return it.toFloat() }
        val dp = stringPref(context, R.string.pref_images_thumbnail_size_key, "64")
            .trim().toFloatOrNull() ?: 64f
        return (dp / 64f).coerceIn(0.25f, 4f)
    }

    fun highResThumbnailsMode(context: Context): String =
        stringPref(context, R.string.pref_images_high_res_thumbnails_key, "never")

    /** always | wifionly | never (absent keeps inline media on, as today). */
    fun inlineCommentMediaMode(context: Context): String =
        stringPref(context, R.string.pref_images_inline_comment_media_key, "always")

    fun inlineMediaMaxHeightDp(context: Context): Int {
        ensureSnapshot(context)
        snapshotLong("inlineMaxHeight")?.let { return it.toInt() }
        val raw = stringPref(
            context, R.string.pref_images_inline_comment_media_max_height_key, ""
        ).trim().lowercase()
        return when {
            raw == "none" -> 10000
            raw == "custom" -> stringPref(
                context, R.string.pref_images_inline_comment_media_max_height_custom_key, "240"
            ).trim().toIntOrNull() ?: 240
            else -> raw.toIntOrNull() ?: 240
        }
    }

    fun inlineMediaAutoplay(context: Context): Boolean =
        boolPref(context, R.string.pref_images_inline_media_autoplay_key, true)

    fun videoAutoplay(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_video_autoplay_key, true)

    fun videoLoop(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_video_loop_key, true)

    fun videoMuteDefault(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_video_mute_default_key, true)

    fun videoPlaybackControls(context: Context): Boolean =
        boolPref(context, R.string.pref_behaviour_video_playback_controls_key, true)

    fun aspectRatioIndicator(context: Context): Boolean =
        boolPref(context, R.string.pref_appearance_show_aspect_ratio_indicator_key, false)

    fun minCommentHeightDp(context: Context): Int {
        ensureSnapshot(context)
        snapshotLong("minCommentHeight")?.let { return it.toInt() }
        return stringPref(context, R.string.pref_accessibility_min_comment_height_key, "0")
            .trim().toIntOrNull() ?: 0
    }

    fun isWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    }

    /** Whether a stored always|wifionly|never mode currently allows the work. */
    fun modeAllowsNow(context: Context, mode: String): Boolean = when (mode) {
        "always" -> true
        "wifionly" -> isWifi(context)
        else -> false
    }

    // --- blocked users / subreddits (local mirror; API best-effort) ----------

    private const val KEY_BLOCKED_USERS = "rr_rust_blocked_users"
    private const val KEY_BLOCKED_SUBS = "rr_rust_blocked_subreddits"

    fun blockedUsers(): Set<String> =
        parseIdList(prefs.getString(KEY_BLOCKED_USERS, "") ?: "", filterEmpty = true).toSet()

    fun setBlockedUser(username: String, blocked: Boolean) {
        val next = blockedUsers().toMutableSet()
        if (blocked) next.add(username) else next.remove(username)
        prefs.edit().putString(KEY_BLOCKED_USERS, serializeIdList(next.toList())).apply()
    }

    fun blockedSubreddits(): Set<String> =
        parseIdList(prefs.getString(KEY_BLOCKED_SUBS, "") ?: "", filterEmpty = true).toSet()

    fun setBlockedSubreddit(subreddit: String, blocked: Boolean) {
        val next = blockedSubreddits().toMutableSet()
        if (blocked) next.add(subreddit) else next.remove(subreddit)
        prefs.edit().putString(KEY_BLOCKED_SUBS, serializeIdList(next.toList())).apply()
    }

    // --- known inbox message ids (NewMessageChecker diff state) ----------

    private const val KEY_KNOWN_MESSAGES = "rr_rust_known_message_ids"

    fun knownMessageIds(): List<String> =
        parseIdList(prefs.getString(KEY_KNOWN_MESSAGES, "") ?: "", filterEmpty = true)

    fun setKnownMessageIds(ids: List<String>) {
        prefs.edit().putString(KEY_KNOWN_MESSAGES, serializeIdList(ids)).apply()
    }

    fun markPostUnread(id: String) {
        val next = readPostIds().filter { it != id }
        prefs.edit().putString(KEY_READ_POSTS, serializeIdList(next)).apply()
    }

    // --- favourites / hidden / read (local state) ---

    fun favouriteSubreddits(): MutableList<String> {
        val raw = prefs.getString(KEY_FAVOURITE_SUBS, "") ?: ""
        if (raw.isEmpty()) return mutableListOf()
        return parseIdList(raw, filterEmpty = false)
    }

    fun setFavouriteSubreddits(list: List<String>) {
        prefs.edit().putString(KEY_FAVOURITE_SUBS, serializeIdList(list)).apply()
    }

    private fun parseIdList(text: String, filterEmpty: Boolean): MutableList<String> {
        val arr = RustCore.call(
            "prefs.parse_id_list",
            JSONObject().put("text", text).put("filterEmpty", filterEmpty)
        ).optJSONArray("ids") ?: return mutableListOf()
        return MutableList(arr.length()) { arr.optString(it) }
    }

    private fun serializeIdList(list: List<String>): String =
        RustCore.callString(
            "prefs.serialize_id_list",
            JSONObject().put("ids", JSONArray(list)),
            "text"
        )

    /** One named user-defined subreddit combination (e.g. "pics+funny"). */
    data class CustomSubreddit(val name: String, val subreddits: String)

    fun customSubreddits(): MutableList<CustomSubreddit> {
        val raw = prefs.getString(KEY_CUSTOM_SUBS, "") ?: ""
        if (raw.isEmpty()) return mutableListOf()
        val arr = RustCore.call(
            "prefs.parse_custom_subs", JSONObject().put("text", raw)
        ).optJSONArray("entries") ?: return mutableListOf()
        return MutableList(arr.length()) { i ->
            val obj = arr.optJSONObject(i)
            CustomSubreddit(obj?.optString("name") ?: "", obj?.optString("subreddits") ?: "")
        }
    }

    /**
     * Copy of [list] with the entry at [index] replaced by [entry];
     * null when the index is out of range or the replacement would
     * duplicate an entry kept at another index. Pure (Android-free)
     * so the edit-list flow can be JVM-tested.
     */
    fun replacedCustomSubreddits(
        list: List<CustomSubreddit>,
        index: Int,
        entry: CustomSubreddit
    ): MutableList<CustomSubreddit>? {
        if (index !in list.indices) return null
        if (list.withIndex().any { (other, existing) -> other != index && existing == entry }) {
            return null
        }
        return list.toMutableList().also { it[index] = entry }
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
        val text = RustCore.callString(
            "prefs.serialize_custom_subs",
            JSONObject().put("entries", arr),
            "text"
        )
        prefs.edit().putString(KEY_CUSTOM_SUBS, text).apply()
    }

    fun hiddenPostIds(): Set<String> =
        parseIdList(prefs.getString(KEY_HIDDEN_POSTS, "") ?: "", filterEmpty = true).toSet()

    fun hidePost(id: String) {
        val raw = prefs.getString(KEY_HIDDEN_POSTS, "") ?: ""
        val next = RustCore.callString(
            "prefs.append_id_capped",
            JSONObject().put("text", raw).put("id", id).put("cap", 2000),
            "text"
        )
        prefs.edit().putString(KEY_HIDDEN_POSTS, next).apply()
    }

    // --- local saves (work without an account; mirrored when logged in) ---

    /** Locally saved posts, most recent first (snapshot JSON per post). */
    fun localSavedPosts(): List<RustPost> {
        val raw = prefs.getString(KEY_LOCAL_SAVED_POSTS, "") ?: ""
        if (raw.isEmpty()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<RustPost>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            runCatching { out.add(RustPost.fromJson(obj)) }
        }
        return out.map { post ->
            if (post.saved) post else post.copy(saved = true).also { it.isRead = post.isRead }
        }
    }

    /** Adds/removes [post] from the local saves (cap 200, newest first). */
    fun setLocalSavedPost(post: RustPost, saved: Boolean) {
        val current = localSavedPosts().filter { it.name != post.name }.toMutableList()
        if (saved) current.add(0, post.copy(saved = true))
        val arr = JSONArray()
        current.take(200).forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_LOCAL_SAVED_POSTS, arr.toString()).apply()
    }

    fun readPostIds(): Set<String> =
        parseIdList(prefs.getString(KEY_READ_POSTS, "") ?: "", filterEmpty = true).toSet()

    fun markPostRead(id: String) {
        if (!markPostsAsReadCached) return
        val raw = prefs.getString(KEY_READ_POSTS, "") ?: ""
        val next = RustCore.callString(
            "prefs.append_id_capped",
            JSONObject().put("text", raw).put("id", id).put("cap", 5000),
            "text"
        )
        prefs.edit().putString(KEY_READ_POSTS, next).apply()
    }

    // Set by markPostRead callers via Prefs.markPostsAsRead(context) once at
    // startup; keeps markPostRead(id) cheap. Defaults to true.
    var markPostsAsReadCached: Boolean = true
}
