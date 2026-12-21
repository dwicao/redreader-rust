package org.quantumbadger.redreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * JVM tests for the pure helpers behind the layout-default migration,
 * the custom-subreddit edit flow, and combined-feed subreddit parsing.
 */
class PrefsHelpersTest {

    @Test
    fun migratedLayoutDefaultsFreshInstall() {
        assertEquals(
            Prefs.LayoutDefaults("grid_2", true, true),
            Prefs.migratedLayoutDefaults(null, null, null)
        )
        assertEquals(
            Prefs.LayoutDefaults("grid_2", true, true),
            Prefs.migratedLayoutDefaults("", null, null)
        )
    }

    @Test
    fun migratedLayoutDefaultsFlipsFormerDefaults() {
        assertEquals(
            Prefs.LayoutDefaults("grid_2", true, true),
            Prefs.migratedLayoutDefaults("list", false, false)
        )
    }

    @Test
    fun migratedLayoutDefaultsKeepsExplicitGridChoice() {
        assertEquals(
            Prefs.LayoutDefaults("grid_3", true, true),
            Prefs.migratedLayoutDefaults("grid_3", true, false)
        )
        assertEquals(
            Prefs.LayoutDefaults("grid_4", true, true),
            Prefs.migratedLayoutDefaults("grid_4", false, true)
        )
        assertEquals(
            Prefs.LayoutDefaults("grid_2", true, true),
            Prefs.migratedLayoutDefaults("grid_2", true, true)
        )
    }

    @Test
    fun replacedCustomSubredditsReplacesInPlace() {
        val list = listOf(
            Prefs.CustomSubreddit("Mix", "pics+funny"),
            Prefs.CustomSubreddit("Tech", "technology+android")
        )
        assertEquals(
            listOf(
                Prefs.CustomSubreddit("Mix", "pics+funny"),
                Prefs.CustomSubreddit("Renamed", "androidrstudio")
            ),
            Prefs.replacedCustomSubreddits(
                list, 1, Prefs.CustomSubreddit("Renamed", "androidrstudio")
            )
        )
        // Replacing with the entry's own current value is not a duplicate.
        assertEquals(
            list,
            Prefs.replacedCustomSubreddits(list, 0, Prefs.CustomSubreddit("Mix", "pics+funny"))
        )
        // The source list is untouched.
        assertEquals(Prefs.CustomSubreddit("Tech", "technology+android"), list[1])
    }

    @Test
    fun replacedCustomSubredditsRejectsDuplicatesAndBadIndex() {
        val list = listOf(
            Prefs.CustomSubreddit("Mix", "pics+funny"),
            Prefs.CustomSubreddit("Tech", "technology+android")
        )
        assertNull(
            Prefs.replacedCustomSubreddits(
                list, 1, Prefs.CustomSubreddit("Mix", "pics+funny")
            )
        )
        assertNull(
            Prefs.replacedCustomSubreddits(list, 2, Prefs.CustomSubreddit("New", "news"))
        )
        assertNull(
            Prefs.replacedCustomSubreddits(list, -1, Prefs.CustomSubreddit("New", "news"))
        )
        assertNull(
            Prefs.replacedCustomSubreddits(
                emptyList(), 0, Prefs.CustomSubreddit("New", "news")
            )
        )
    }

    @Test
    fun combinationSubsParsesDedupesAndCaps() {
        assertEquals(
            listOf("indonesia", "wkwkwkland", "finansial", "karir"),
            RedditApi.combinationSubs("indonesia+wkwkwkland+finansial+karir")
        )
        assertEquals(listOf("pics", "funny"), RedditApi.combinationSubs(" pics + funny "))
        assertEquals(listOf("pics", "funny"), RedditApi.combinationSubs("pics+funny+pics"))
        assertEquals(listOf("pics"), RedditApi.combinationSubs("pics++pics+"))
        assertEquals(emptyList<String>(), RedditApi.combinationSubs(""))
        assertEquals(emptyList<String>(), RedditApi.combinationSubs(" + + "))
        val eleven = (1..11).joinToString("+") { "sub$it" }
        assertEquals(10, RedditApi.combinationSubs(eleven).size)
        assertEquals("sub1", RedditApi.combinationSubs(eleven).first())
        assertEquals("sub10", RedditApi.combinationSubs(eleven).last())
    }
}

/** JVM tests for the hide-read-posts page filter. */
class VisiblePostsTest {

    private fun post(id: String, read: Boolean): RustPost {
        val parsed = RustPost.fromJson(
            org.json.JSONObject(
                """{"kind":"post","id":"$id","name":"t3_$id","title":"T$id","author":"u",""" +
                    """"subreddit":"pics","numComments":0,"score":1,"createdUtc":1700000000.0}"""
            )
        )
        return parsed.also { it.isRead = read }
    }

    @Test
    fun hideReadDropsReadPosts() {
        val posts = listOf(post("a", read = true), post("b", read = false), post("c", read = true))
        assertEquals(listOf("b"), UiHelpers.visiblePosts(posts, hideRead = true).map { it.id })
        assertEquals(
            listOf("a", "b", "c"),
            UiHelpers.visiblePosts(posts, hideRead = false).map { it.id }
        )
        assertEquals(
            emptyList<String>(),
            UiHelpers.visiblePosts(emptyList(), hideRead = true).map { it.id }
        )
    }
}
