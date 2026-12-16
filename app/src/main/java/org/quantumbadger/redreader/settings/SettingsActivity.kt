package org.quantumbadger.redreader.settings

import android.content.Intent
import android.os.Bundle
import android.widget.FrameLayout
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.BuildConfig
import org.quantumbadger.redreader.DiskCache
import org.quantumbadger.redreader.ImageLoader
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RustCore
import org.quantumbadger.redreader.UpdateChecker
import org.quantumbadger.redreader.UiHelpers
import org.quantumbadger.redreader.activities.ChangelogActivity
import org.quantumbadger.redreader.activities.HtmlViewActivity

/**
 * Settings screen (port of the original SettingsActivity). Drives the
 * copied `res/xml/prefs_*.xml` screens with PreferenceFragmentCompat;
 * category entries in prefs_root swap in their sub-screen.
 */
class SettingsActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = FrameLayout(this).apply { id = CONTAINER_ID }
        setContentView(container)
        supportActionBar?.title = "Settings"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(CONTAINER_ID, PrefsFragment())
                .commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        // Back from a sub-screen returns to the root settings screen.
        val fragment = supportFragmentManager.findFragmentById(CONTAINER_ID)
        if (fragment is PrefsFragment && fragment.isSubScreen) {
            fragment.showRoot()
            return true
        }
        finish()
        return true
    }

    override fun onBackPressed() {
        val fragment = supportFragmentManager.findFragmentById(CONTAINER_ID)
        if (fragment is PrefsFragment && fragment.isSubScreen) {
            fragment.showRoot()
        } else {
            super.onBackPressed()
        }
    }

    class PrefsFragment : PreferenceFragmentCompat() {

        var isSubScreen: Boolean = false
            private set

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.prefs_root, rootKey)
            wirePreferences()
        }

        fun showRoot() {
            isSubScreen = false
            preferenceScreen = null
            setPreferencesFromResource(R.xml.prefs_root, null)
            wirePreferences()
            (activity as? androidx.appcompat.app.AppCompatActivity)
                ?.supportActionBar?.title = "Settings"
        }

        private fun showScreen(xmlRes: Int, title: String) {
            isSubScreen = true
            preferenceScreen = null
            setPreferencesFromResource(xmlRes, null)
            wirePreferences()
            (activity as? androidx.appcompat.app.AppCompatActivity)
                ?.supportActionBar?.title = title
        }

        private fun screenForKey(key: String): Pair<Int, String>? {
            val ctx = requireContext()
            fun matches(resId: Int) = key == ctx.getString(resId)
            return when {
                matches(R.string.prefs_category_appearance_key) ->
                    R.xml.prefs_appearance to ctx.getString(R.string.prefs_category_appearance)
                matches(R.string.prefs_category_fonts_key) ->
                    R.xml.prefs_fonts to ctx.getString(R.string.prefs_category_fonts)
                matches(R.string.prefs_category_behaviour_key) ->
                    R.xml.prefs_behaviour to ctx.getString(R.string.prefs_category_behaviour)
                matches(R.string.prefs_category_images_video_key) ->
                    R.xml.prefs_images_video to ctx.getString(R.string.prefs_category_images_video)
                matches(R.string.prefs_category_cache_key) ->
                    R.xml.prefs_cache to ctx.getString(R.string.prefs_category_cache)
                matches(R.string.prefs_category_network_key) ->
                    R.xml.prefs_network to ctx.getString(R.string.prefs_category_network)
                matches(R.string.prefs_category_menus_key) ->
                    R.xml.prefs_menus to ctx.getString(R.string.prefs_category_menus)
                matches(R.string.prefs_category_menus_appbar_screen_key) ->
                    R.xml.prefs_menus_appbar_screen to
                        ctx.getString(R.string.prefs_category_menus_appbar_screen)
                matches(R.string.prefs_category_accessibility_key) ->
                    R.xml.prefs_accessibility to ctx.getString(R.string.prefs_category_accessibility)
                matches(R.string.prefs_category_backup_restore_key) ->
                    R.xml.prefs_backup_restore to ctx.getString(R.string.prefs_category_backup_restore)
                matches(R.string.prefs_category_about_key) ->
                    R.xml.prefs_about to ctx.getString(R.string.prefs_category_about)
                matches(R.string.prefs_category_developer_key) ->
                    R.xml.prefs_developer to ctx.getString(R.string.prefs_category_developer)
                else -> null
            }
        }

        private fun wirePreferences() {
            val ctx = requireContext()
            preferenceScreen?.let { screen ->
                // About-screen version summary.
                screen.findPreference<Preference>(ctx.getString(R.string.pref_about_version_key))
                    ?.summary = buildString {
                    append(BuildConfig.VERSION_NAME)
                    append(" (").append(BuildConfig.VERSION_CODE).append(")")
                    append(" • Rust core ")
                    append(RustCore.coreVersion() ?: "unavailable")
                }

                // Cache-clear action is handled in handleClick (the recursive
                // wiring below installs the click listener for every pref).

                // List/multi preferences: keep summaries showing current value.
                for (i in 0 until screen.preferenceCount) {
                    wireRecursively(screen.getPreference(i))
                }
            }
        }

        private fun wireRecursively(pref: Preference) {
            when (pref) {
                is ListPreference -> {
                    pref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
                }
                is MultiSelectListPreference -> {
                    // No SimpleSummaryProvider for multi-select in
                    // androidx.preference; leave summary unset.
                }
            }
            pref.setOnPreferenceClickListener {
                handleClick(pref)
            }
            val children = pref as? androidx.preference.PreferenceGroup ?: return
            for (i in 0 until children.preferenceCount) {
                wireRecursively(children.getPreference(i))
            }
        }

        private fun handleClick(pref: Preference): Boolean {
            val ctx = requireContext()
            val key = pref.key ?: return false

            screenForKey(key)?.let { (xmlRes, title) ->
                showScreen(xmlRes, title)
                return true
            }

            return when (key) {
                ctx.getString(R.string.pref_about_check_update_key) -> {
                    UpdateChecker.check(requireActivity(), manual = true)
                    true
                }
                ctx.getString(R.string.pref_about_changelog_key) -> {
                    startActivity(Intent(ctx, ChangelogActivity::class.java))
                    true
                }
                ctx.getString(R.string.pref_about_license_key) -> {
                    startActivity(
                        HtmlViewActivity.assetIntent(ctx, "License", "license.html")
                    )
                    true
                }
                ctx.getString(R.string.pref_about_github_key) -> {
                    UiHelpers.openExternal(ctx, ctx.getString(R.string.pref_about_github_url))
                    true
                }
                ctx.getString(R.string.pref_cache_clear_key) -> {
                    Thread {
                        DiskCache.clear(ctx)
                        ImageLoader.pruneOld(ctx, 0)
                    }.start()
                    UiHelpers.toast(ctx, "Cache cleared")
                    true
                }
                ctx.getString(R.string.pref_reddit_client_id_override_key) -> {
                    // EditTextPreference dialog handles editing; nothing else needed.
                    false
                }
                else -> false
            }
        }
    }

    companion object {
        private const val CONTAINER_ID = 100001
    }
}
