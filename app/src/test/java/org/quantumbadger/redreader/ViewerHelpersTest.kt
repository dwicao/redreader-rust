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
    fun audioUrlDerivesDashSibling() {
        assertEquals(
            "https://v.redd.it/abc/DASH_audio.mp4",
            UiHelpers.audioUrlForVideoUrl("https://v.redd.it/abc/DASH_720.mp4?source=fallback")
        )
        assertEquals(
            "https://v.redd.it/abc/DASH_audio.mp4",
            UiHelpers.audioUrlForVideoUrl("https://v.redd.it/abc/DASH_1080.mp4")
        )
        assertEquals(
            "https://v.redd.it/abc/DASH_audio.mp4",
            UiHelpers.audioUrlForVideoUrl("https://v.redd.it/abc/DASH_audio.mp4")
        )
        // No separate track for non-Reddit-DASH sources.
        assertEquals("", UiHelpers.audioUrlForVideoUrl("https://i.redd.it/x.mp4?y=1"))
        assertEquals("", UiHelpers.audioUrlForVideoUrl("https://example.com/DASH_720.mp4"))
        assertEquals("", UiHelpers.audioUrlForVideoUrl("https://v.redd.it/abc/poster.jpg"))
        assertEquals("", UiHelpers.audioUrlForVideoUrl(""))
    }

    @Test
    fun shouldLoadNextPagePrefetchesBeforeEnd() {
        // Aggressive prefetch: 100 items, 8 visible -> threshold is
        // PREFETCH_MIN_ITEMS (30), i.e. trigger 30 items before the end.
        assertEquals(false, UiHelpers.shouldLoadNextPage(100, 60, 8))
        assertEquals(false, UiHelpers.shouldLoadNextPage(100, 69, 8))
        assertEquals(true, UiHelpers.shouldLoadNextPage(100, 70, 8))
        assertEquals(true, UiHelpers.shouldLoadNextPage(100, 99, 8))
        // Large visible window (30): threshold is two screenfuls (60).
        assertEquals(false, UiHelpers.shouldLoadNextPage(100, 39, 30))
        assertEquals(true, UiHelpers.shouldLoadNextPage(100, 40, 30))
        // Short lists are already within threshold.
        assertEquals(true, UiHelpers.shouldLoadNextPage(5, 4, 5))
        assertEquals(true, UiHelpers.shouldLoadNextPage(5, 0, 5))
        // Degenerate inputs never trigger.
        assertEquals(false, UiHelpers.shouldLoadNextPage(0, -1, 0))
        assertEquals(false, UiHelpers.shouldLoadNextPage(10, -1, 3))
    }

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
    fun resolveFontScaleSentinelAndFallback() {
        // Explicit values win.
        assertEquals(1.3f, UiHelpers.resolveFontScale("1.3", "1"), 0.001f)
        assertEquals(0.8f, UiHelpers.resolveFontScale("0.8", "1.3"), 0.001f)
        // "-1" (use global) falls back to the global value.
        assertEquals(1.3f, UiHelpers.resolveFontScale("-1", "1.3"), 0.001f)
        assertEquals(1.3f, UiHelpers.resolveFontScale(null, "1.3"), 0.001f)
        // Invalid/empty everything defaults to 1.
        assertEquals(1f, UiHelpers.resolveFontScale(null, null), 0.001f)
        assertEquals(1f, UiHelpers.resolveFontScale("bogus", "-1"), 0.001f)
        assertEquals(1f, UiHelpers.resolveFontScale("", ""), 0.001f)
        assertEquals(1f, UiHelpers.resolveFontScale("0", "0"), 0.001f)
        // Whitespace tolerated, extremes pass through.
        assertEquals(2f, UiHelpers.resolveFontScale(" 2 ", "1"), 0.001f)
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
        assertEquals("[1/2]", UiHelpers.galleryIndicator(0, UiHelpers.galleryUrls(post).size))
    }

    @Test
    fun inlineImageSizeCapsTallPortraitHeight() {
        // 1000x4000 portrait fitted into 1000x1000: scale 0.25, height capped.
        assertEquals(
            Pair(250, 1000),
            UiHelpers.inlineImageSize(1000, 4000, 1000, 1000)
        )
    }

    @Test
    fun inlineImageSizeKeepsWideImageFullWidth() {
        // 2000x1000 wide image fitted into 1000x2000: scale 0.5, full width.
        assertEquals(
            Pair(1000, 500),
            UiHelpers.inlineImageSize(2000, 1000, 1000, 2000)
        )
    }

    @Test
    fun inlineImageSizeSquareFitsHeightCap() {
        assertEquals(
            Pair(600, 600),
            UiHelpers.inlineImageSize(1200, 1200, 1000, 600)
        )
    }

    @Test
    fun inlineImageSizeUpscalesTinyImageToFit() {
        assertEquals(
            Pair(1000, 500),
            UiHelpers.inlineImageSize(100, 50, 1000, 1000)
        )
    }

    @Test
    fun adjacentMainCommentForwardSkipsNested() {
        // Depths of visible rows; -1 = More row. Main comments at 0, 4, 7.
        val depths = listOf(0, 1, 2, 1, 0, 1, -1, 0)
        assertEquals(4, UiHelpers.adjacentMainComment(depths, 0, forward = true))
        assertEquals(7, UiHelpers.adjacentMainComment(depths, 4, forward = true))
        assertEquals(4, UiHelpers.adjacentMainComment(depths, 2, forward = true))
        assertEquals(0, UiHelpers.adjacentMainComment(depths, -1, forward = true))
        assertEquals(null, UiHelpers.adjacentMainComment(depths, 7, forward = true))
    }

    @Test
    fun adjacentMainCommentBackwardSkipsNested() {
        val depths = listOf(0, 1, 2, 1, 0, 1, -1, 0)
        assertEquals(4, UiHelpers.adjacentMainComment(depths, 7, forward = false))
        assertEquals(0, UiHelpers.adjacentMainComment(depths, 4, forward = false))
        assertEquals(0, UiHelpers.adjacentMainComment(depths, 2, forward = false))
        assertEquals(null, UiHelpers.adjacentMainComment(depths, 0, forward = false))
    }

    @Test
    fun adjacentMainCommentEmptyDepths() {
        assertEquals(null, UiHelpers.adjacentMainComment(emptyList(), -1, forward = true))
        assertEquals(null, UiHelpers.adjacentMainComment(emptyList(), 0, forward = false))
        assertEquals(
            null,
            UiHelpers.adjacentMainComment(listOf(1, 2, -1), 0, forward = true)
        )
    }

    @Test
    fun inlineImageSizeRejectsNonPositiveDimensions() {
        assertEquals(null, UiHelpers.inlineImageSize(0, 100, 1000, 1000))
        assertEquals(null, UiHelpers.inlineImageSize(100, -5, 1000, 1000))
        assertEquals(null, UiHelpers.inlineImageSize(100, 100, 0, 1000))
        assertEquals(null, UiHelpers.inlineImageSize(100, 100, 1000, 0))
    }

    @Test
    fun sniffImageMimeDetectsFormatsByMagicBytes() {
        assertEquals(
            "gif",
            UiHelpers.sniffImageMime(byteArrayOf(0x47, 0x49, 0x46, 0x38, 0x39, 0x61))
        )
        assertEquals(
            "jpeg",
            UiHelpers.sniffImageMime(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
        )
        assertEquals(
            "png",
            UiHelpers.sniffImageMime(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D))
        )
        assertEquals(
            "webp",
            UiHelpers.sniffImageMime(
                byteArrayOf(0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x45, 0x42, 0x50)
            )
        )
    }

    @Test
    fun sniffImageMimeRejectsShortOrUnknownBytes() {
        assertEquals(null, UiHelpers.sniffImageMime(byteArrayOf()))
        assertEquals(null, UiHelpers.sniffImageMime(byteArrayOf(0x47, 0x49)))
        assertEquals(null, UiHelpers.sniffImageMime("hello world!".toByteArray()))
        // RIFF container without the WEBP form type (e.g. WAV) is not an image.
        assertEquals(
            null,
            UiHelpers.sniffImageMime(
                byteArrayOf(0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x41, 0x56, 0x45)
            )
        )
    }

    @Test
    fun normalizeSubredditComboAcceptsValidCombos() {
        assertEquals("pics+funny", UiHelpers.normalizeSubredditCombo("pics+funny"))
        assertEquals("pics+funny", UiHelpers.normalizeSubredditCombo(" pics + funny "))
        assertEquals("pics+funny", UiHelpers.normalizeSubredditCombo("r/pics+r/funny"))
        assertEquals("pics", UiHelpers.normalizeSubredditCombo("pics"))
        assertEquals("a+b", UiHelpers.normalizeSubredditCombo("a++b"))
        assertEquals("AskReddit_2", UiHelpers.normalizeSubredditCombo("AskReddit_2"))
    }

    @Test
    fun normalizeSubredditComboRejectsInvalidCombos() {
        assertEquals(null, UiHelpers.normalizeSubredditCombo(""))
        assertEquals(null, UiHelpers.normalizeSubredditCombo("   "))
        assertEquals(null, UiHelpers.normalizeSubredditCombo("+"))
        assertEquals(null, UiHelpers.normalizeSubredditCombo("bad name!"))
        assertEquals(null, UiHelpers.normalizeSubredditCombo("pics+bad-name"))
        assertEquals(null, UiHelpers.normalizeSubredditCombo("pics/funny"))
    }
}
