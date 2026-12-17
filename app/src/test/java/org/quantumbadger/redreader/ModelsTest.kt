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
    fun displayAndFullImagePreferHdOverThumbnail() {
        // Regression: tapped grid thumbnails opened blurred because
        // displayImageUrl preferred the small Reddit thumbnail over the
        // full-size preview source the Rust core provides.
        val json = JSONObject(
            """
            {"kind":"post","id":"p3","name":"t3_p3","title":"T","author":"u",
             "subreddit":"android","numComments":0,"score":1,"createdUtc":1700000000.0,
             "thumbnail":"https://i.redd.it/tiny-thumb.jpg",
             "previewSource":"https://i.redd.it/full-size.jpg",
             "fullImageUrl":"https://i.redd.it/full-size.jpg",
             "findUrl":"https://i.redd.it/full-size.jpg"}
            """.trimIndent()
        )
        val post = RustPost.fromJson(json)
        assertEquals("https://i.redd.it/full-size.jpg", post.displayImageUrl)
        assertEquals("https://i.redd.it/full-size.jpg", post.fullImageUrl)
    }

    @Test
    fun selftextPlainParsesFromRustPayload() {
        val json = JSONObject(
            """
            {"kind":"post","id":"p5","name":"t3_p5","title":"T","author":"u",
             "subreddit":"android","numComments":0,"score":1,"createdUtc":1700000000.0,
             "selftext":"**bold** body","selftextPlain":"bold body"}
            """.trimIndent()
        )
        val post = RustPost.fromJson(json)
        assertEquals("bold body", post.selftextPlain)
    }

    @Test
    fun displayImageFallsBackToThumbnailLast() {
        val json = JSONObject(
            """
            {"kind":"post","id":"p4","name":"t3_p4","title":"T","author":"u",
             "subreddit":"android","numComments":0,"score":1,"createdUtc":1700000000.0,
             "thumbnail":"https://i.redd.it/only-thumb.jpg",
             "findUrl":"https://example.com/article"}
            """.trimIndent()
        )
        val post = RustPost.fromJson(json)
        assertEquals("https://i.redd.it/only-thumb.jpg", post.displayImageUrl)
        assertEquals("", post.fullImageUrl)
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
    fun previewResolutionDetailsParseWidths() {
        val json = JSONObject(
            """
            {"kind":"post","id":"p2","name":"t3_p2","title":"T","author":"u",
             "subreddit":"android","numComments":0,"score":1,"createdUtc":1700000000.0,
             "previewSource":"https://i.redd.it/full.jpg",
             "previewResolutions":[
               "https://i.redd.it/108.jpg",
               "https://i.redd.it/540.jpg",
               "https://i.redd.it/1080.jpg"],
             "previewResolutionDetails":[
               {"url":"https://i.redd.it/108.jpg","width":108,"height":81},
               {"url":"https://i.redd.it/540.jpg","width":540,"height":405},
               {"url":"https://i.redd.it/1080.jpg","width":1080,"height":810}]}
            """.trimIndent()
        )
        val post = RustPost.fromJson(json)
        assertEquals(3, post.previewResolutionDetails.size)
        assertEquals(540, post.previewResolutionDetails[1].width)
        assertEquals("https://i.redd.it/540.jpg", post.previewResolutionDetails[1].url)
        assertEquals(3, post.previewResolutions.size)
    }
}
