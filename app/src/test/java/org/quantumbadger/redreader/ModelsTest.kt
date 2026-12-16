package org.quantumbadger.redreader

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for the pure-Kotlin model mapping and sort splitting.
 * The heavy logic (Reddit JSON parsing, filtering) is tested in Rust
 * (`cargo test` in CI); these cover the shell-side contracts.
 */
class ModelsTest {

    @Test
    fun postFromJsonMapsFields() {
        val json = JSONObject(
            """
            {"kind":"post","id":"abc","name":"t3_abc","title":"Hello","author":"u",
             "subreddit":"android","domain":"example.com","url":"https://example.com/x",
             "findUrl":"https://example.com/x","permalink":"/r/android/comments/abc",
             "numComments":7,"score":42,"createdUtc":1700000000.0,"over18":true,
             "likes":"up","thumbnail":"https://i.redd.it/t.jpg",
             "previewResolutions":["https://i.redd.it/small.jpg"]}
            """.trimIndent()
        )
        val post = RustPost.fromJson(json)
        assertEquals("t3_abc", post.name)
        assertEquals("Hello", post.title)
        assertEquals(42L, post.score)
        assertEquals("up", post.likes)
        assertTrue(post.over18)
        assertEquals("https://i.redd.it/t.jpg", post.thumbnail)
        assertEquals(listOf("https://i.redd.it/small.jpg"), post.previewResolutions)
    }

    @Test
    fun commentFromJsonMapsDepth() {
        val json = JSONObject(
            """{"kind":"comment","id":"c1","name":"t1_c1","author":"a","body":"hi",
               "score":3,"depth":2,"createdUtc":1700000000.0,"likes":"none"}"""
        )
        val comment = RustComment.fromJson(json)
        assertEquals(2, comment.depth)
        assertEquals("t1_c1", comment.name)
    }

    @Test
    fun splitSortSplitsTimeFilter() {
        assertEquals("controversial" to "week", Prefs.splitSort("controversial_week"))
        assertEquals("hot" to "", Prefs.splitSort("hot"))
        assertEquals("top" to "day", Prefs.splitSort("top_day"))
    }
}
