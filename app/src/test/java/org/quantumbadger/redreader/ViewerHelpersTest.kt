package org.quantumbadger.redreader

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM tests for the pure viewer/gallery helpers used by the sliding
 * image viewer (indicator, index clamping, per-page media routing).
 * The helpers must stay Android-free so they run on the host JVM.
 */
class ViewerHelpersTest {

    @Test
    fun galleryIndicatorFormatsPosition() {
        assertEquals("[1/4]", UiHelpers.galleryIndicator(0, 4))
        assertEquals("[2/4]", UiHelpers.galleryIndicator(1, 4))
        assertEquals("[4/4]", UiHelpers.galleryIndicator(3, 4))
        assertEquals("[1/1]", UiHelpers.galleryIndicator(0, 1))
    }

    @Test
    fun galleryIndicatorClampsOutOfRangeIndex() {
        assertEquals("[1/4]", UiHelpers.galleryIndicator(-3, 4))
        assertEquals("[4/4]", UiHelpers.galleryIndicator(99, 4))
        assertEquals("", UiHelpers.galleryIndicator(0, 0))
    }

    @Test
    fun clampGalleryIndexStaysInRange() {
        assertEquals(0, UiHelpers.clampGalleryIndex(-1, 4))
        assertEquals(2, UiHelpers.clampGalleryIndex(2, 4))
        assertEquals(3, UiHelpers.clampGalleryIndex(42, 4))
        assertEquals(0, UiHelpers.clampGalleryIndex(5, 0))
    }

    @Test
    fun mediaKindRoutesByUrlIgnoringQuery() {
        assertEquals("video", UiHelpers.mediaKindForUrl("https://v.redd.it/x/DASH_720.mp4?source=fallback"))
        assertEquals("video", UiHelpers.mediaKindForUrl("https://example.com/clip.WEBM?dl=1"))
        assertEquals("gif", UiHelpers.mediaKindForUrl("https://i.imgur.com/a.gif"))
        assertEquals("gif", UiHelpers.mediaKindForUrl("https://i.imgur.com/a.gifv?x=1"))
        assertEquals("image", UiHelpers.mediaKindForUrl("https://i.redd.it/photo.jpg"))
        assertEquals("image", UiHelpers.mediaKindForUrl("https://i.redd.it/photo.png?width=1080"))
        assertEquals("image", UiHelpers.mediaKindForUrl(""))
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
        assertEquals("[1/2]", UiHelpers.galleryIndicator(0, UiHelpers.galleryUrls(post).size))
    }
}
