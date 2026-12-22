package org.quantumbadger.redreader

import androidx.media3.common.Player
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the Kotlin-side model mapping and gallery URL extraction.
 * The pure helpers that used to live here (gallery indicator/clamping,
 * media-kind routing, audio-URL derivation, prefetch trigger, font-scale
 * resolution, inline-image fit, adjacent-main-comment, MIME sniffing,
 * subreddit-combo normalization) now live in the Rust core and are tested
 * there (`cargo test` in `rust/redreader-core/src/util.rs`); the Kotlin
 * wrappers in UiHelpers delegate to them over JNI.
 */
class ViewerHelpersTest {

    @Test
    fun mediaAudioUrlParsesFromJson() {
        val json = JSONObject(
            """
            {"kind":"post","id":"v1","name":"t3_v1","title":"V","author":"u",
             "subreddit":"videos","numComments":0,"score":1,"createdUtc":1700000000.0,
             "mediaVideoUrl":"https://v.redd.it/v1/DASH_720.mp4",
             "mediaAudioUrl":"https://v.redd.it/v1/DASH_audio.mp4"}
            """.trimIndent()
        )
        val post = RustPost.fromJson(json)
        assertEquals("https://v.redd.it/v1/DASH_audio.mp4", post.mediaAudioUrl)
    }

    @Test
    fun dashUrlAndGalleryDimsParseFromJson() {
        val json = JSONObject(
            """
            {"kind":"post","id":"v2","name":"t3_v2","title":"V","author":"u",
             "subreddit":"videos","numComments":0,"score":1,"createdUtc":1700000000.0,
             "mediaDashUrl":"https://v.redd.it/v2/DASHPlaylist.mpd",
             "galleryItems":[
               {"mediaId":"m1","caption":"","url":"https://i.redd.it/1.jpg","width":1080,"height":1350}]}
            """.trimIndent()
        )
        val post = RustPost.fromJson(json)
        assertEquals("https://v.redd.it/v2/DASHPlaylist.mpd", post.mediaDashUrl)
        assertEquals(1080, post.galleryItems[0].width)
        assertEquals(1350, post.galleryItems[0].height)
    }

    @Test
    fun galleryUrlsExtractsItemUrlsInOrder() {
        val json = JSONObject(
            """
            {"kind":"post","id":"g1","name":"t3_g1","title":"Gallery","author":"u",
             "subreddit":"pics","numComments":0,"score":1,"createdUtc":1700000000.0,
             "galleryItems":[
               {"mediaId":"m1","caption":"one","url":"https://i.redd.it/1.jpg"},
               {"mediaId":"m2","caption":"","url":"https://i.redd.it/2.gif"},
               {"mediaId":"m3","caption":"","url":""}]}
            """.trimIndent()
        )
        val post = RustPost.fromJson(json)
        assertEquals(
            listOf("https://i.redd.it/1.jpg", "https://i.redd.it/2.gif"),
            UiHelpers.galleryUrls(post)
        )
    }

    @Test
    fun panLockedUntilFirstZoomIn() {
        // Never zoomed: drags in both axes are dropped — the image
        // must not shift at all on first open (gesture-nav territory).
        assertEquals(Pair(0f, 0f), UiHelpers.gatedPanDelta(false, 10f, 5f))
        assertEquals(Pair(0f, 0f), UiHelpers.gatedPanDelta(false, -7f, -3f))
        assertEquals(Pair(0f, 0f), UiHelpers.gatedPanDelta(false, 0f, 9f))
        // After zooming in once: pans apply normally in both axes.
        assertEquals(Pair(10f, 5f), UiHelpers.gatedPanDelta(true, 10f, 5f))
        assertEquals(Pair(-7f, -3f), UiHelpers.gatedPanDelta(true, -7f, -3f))
    }

    @Test
    fun videoScaleGatedUntilFirstZoomIn() {
        // Before the latch: pinch-out at fit is a no-op (floor = 1),
        // pinch-in always works and is what opens the latch.
        assertEquals(1f, UiHelpers.gatedVideoScale(false, 1f, 0.5f), 0.001f)
        assertEquals(1f, UiHelpers.gatedVideoScale(false, 1f, 0.99f), 0.001f)
        assertEquals(1.5f, UiHelpers.gatedVideoScale(false, 1f, 1.5f), 0.001f)
        assertEquals(8f, UiHelpers.gatedVideoScale(false, 1f, 20f), 0.001f)
        // After the latch: zoom-out reaches the image viewer's 0.5 floor.
        assertEquals(0.5f, UiHelpers.gatedVideoScale(true, 1f, 0.4f), 0.001f)
        assertEquals(0.75f, UiHelpers.gatedVideoScale(true, 1.5f, 0.5f), 0.001f)
        assertEquals(8f, UiHelpers.gatedVideoScale(true, 4f, 3f), 0.001f)
        assertEquals(2f, UiHelpers.gatedVideoScale(true, 2f, 1f), 0.001f)
    }

    private fun postFixture(extra: String): RustPost = RustPost.fromJson(
        JSONObject(
            """
            {"kind":"post","id":"v1","name":"t3_v1","title":"T","author":"u",
             "subreddit":"videos","numComments":12,"score":100,"createdUtc":1700000000.0,
             "likes":"none","linkFlairText":"", $extra}
            """.trimIndent()
        )
    )

    @Test
    fun infinityVideoFilter() {
        assertTrue(UiHelpers.isInfinityVideo(postFixture("\"isVideo\":true,\"findUrl\":\"https://v.redd.it/abc/DASH_720.mp4\"")))
        assertTrue(UiHelpers.isInfinityVideo(postFixture("\"isVideo\":false,\"findUrl\":\"https://example.com/clip.mp4?tok=1\"")))
        assertTrue(UiHelpers.isInfinityVideo(postFixture("\"isVideo\":false,\"findUrl\":\"https://example.com/clip.WEBM\"")))
        assertTrue(UiHelpers.isInfinityVideo(postFixture("\"isVideo\":false,\"findUrl\":\"https://example.com/stream.m3u8\"")))
        // GIFs (incl. format=mp4 GIF variants) and embeds are excluded.
        assertFalse(UiHelpers.isInfinityVideo(postFixture("\"isVideo\":false,\"findUrl\":\"https://i.redd.it/x.gif\"")))
        assertFalse(UiHelpers.isInfinityVideo(postFixture("\"isVideo\":false,\"findUrl\":\"https://external-preview.redd.it/x.gif?width=320&format=mp4&s=aa\"")))
        assertFalse(UiHelpers.isInfinityVideo(postFixture("\"isVideo\":false,\"findUrl\":\"https://www.youtube.com/watch?v=abc\"")))
        assertFalse(UiHelpers.isInfinityVideo(postFixture("\"isVideo\":false,\"findUrl\":\"https://i.redd.it/photo.jpg\"")))
    }

    @Test
    fun voteToggleAndDelta() {
        assertEquals(1, UiHelpers.voteToggle("none", 1))
        assertEquals(0, UiHelpers.voteToggle("up", 1))
        assertEquals(-1, UiHelpers.voteToggle("up", -1))
        assertEquals(0, UiHelpers.voteToggle("down", -1))
        assertEquals(1, UiHelpers.voteToggle("down", 1))
        assertEquals(1L, UiHelpers.voteDelta("none", 1))
        assertEquals(-1L, UiHelpers.voteDelta("up", 0))
        assertEquals(-2L, UiHelpers.voteDelta("up", -1))
        assertEquals(2L, UiHelpers.voteDelta("down", 1))
        assertEquals(0L, UiHelpers.voteDelta("none", 0))
    }

    @Test
    fun keepScreenOnOnlyWhilePlaying() {
        assertTrue(UiHelpers.videoKeepScreenOn(true, Player.STATE_READY))
        assertTrue(UiHelpers.videoKeepScreenOn(true, Player.STATE_BUFFERING))
        // Paused: screen may sleep even though the player is ready.
        assertFalse(UiHelpers.videoKeepScreenOn(false, Player.STATE_READY))
        assertFalse(UiHelpers.videoKeepScreenOn(false, Player.STATE_BUFFERING))
        // Ended/idle never hold the screen.
        assertFalse(UiHelpers.videoKeepScreenOn(true, Player.STATE_ENDED))
        assertFalse(UiHelpers.videoKeepScreenOn(true, Player.STATE_IDLE))
    }
}
