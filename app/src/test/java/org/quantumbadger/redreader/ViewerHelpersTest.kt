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
    fun swipeLockedUntilFirstZoomIn() {
        // First open (never zoomed): no paging at any scale.
        assertFalse(UiHelpers.viewerSwipeAllowed(false, 1f, 3))
        assertFalse(UiHelpers.viewerSwipeAllowed(false, 0.8f, 3))
        assertFalse(UiHelpers.viewerSwipeAllowed(false, 2f, 3))
        // After zooming in once: paging at natural/zoomed-out scale.
        assertTrue(UiHelpers.viewerSwipeAllowed(true, 1f, 3))
        assertTrue(UiHelpers.viewerSwipeAllowed(true, 0.5f, 3))
        // While zoomed in it stays pan-only even with the latch set.
        assertFalse(UiHelpers.viewerSwipeAllowed(true, 1.01f, 3))
        // Single-page galleries never page.
        assertFalse(UiHelpers.viewerSwipeAllowed(true, 1f, 1))
        assertFalse(UiHelpers.viewerSwipeAllowed(true, 1f, 0))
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
