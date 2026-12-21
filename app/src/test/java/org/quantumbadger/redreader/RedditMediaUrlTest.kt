package org.quantumbadger.redreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the media-CDN helpers behind the logged-in thumbnail
 * fix: session Authorization is attached only for Reddit media hosts,
 * and a rejected signed preview URL falls back to the unsigned
 * `i.redd.it` original of the same file.
 */
class RedditMediaUrlTest {

    @Test
    fun plainPreviewNameMapsToIReddIt() {
        assertEquals(
            "https://i.redd.it/wus247v3t58i1.png",
            reddItOriginalUrl(
                "https://preview.redd.it/wus247v3t58i1.png?width=140&height=92&auto=webp&s=abc"
            )
        )
    }

    @Test
    fun sluggedPreviewNameDropsSlugSegment() {
        assertEquals(
            "https://i.redd.it/6vsx2oyvyq8i1.jpeg",
            reddItOriginalUrl(
                "https://preview.redd.it/thats-it-guys-v0-6vsx2oyvyq8i1.jpeg?width=320&crop=smart&auto=webp&s=abc"
            )
        )
    }

    @Test
    fun externalPreviewMapsToIReddItGif() {
        assertEquals(
            "https://i.redd.it/XeheCNTX5SG4.gif",
            reddItOriginalUrl(
                "https://external-preview.redd.it/XeheCNTX5SG4.gif?width=356&format=mp4&s=abc"
            )
        )
    }

    @Test
    fun nonPreviewHostsHaveNoFallback() {
        assertNull(reddItOriginalUrl("https://i.redd.it/already-original.jpg"))
        assertNull(reddItOriginalUrl("https://www.reddit.com/r/pics/comments/x/"))
        assertNull(reddItOriginalUrl("https://v.redd.it/abc123/DASH_720.mp4"))
        assertNull(reddItOriginalUrl("https://example.com/a.jpg"))
    }

    @Test
    fun previewWithoutFileNameHasNoFallback() {
        assertNull(reddItOriginalUrl("https://preview.redd.it/"))
        assertNull(reddItOriginalUrl("https://preview.redd.it/?s=abc"))
        assertNull(reddItOriginalUrl("not a url"))
    }

    @Test
    fun mediaHostDetection() {
        assertTrue(isRedditMediaHost("https://preview.redd.it/a.png?s=x"))
        assertTrue(isRedditMediaHost("https://external-preview.redd.it/a.gif?s=x"))
        assertTrue(isRedditMediaHost("https://i.redd.it/a.jpg"))
        assertTrue(isRedditMediaHost("https://v.redd.it/abc/DASH_720.mp4"))
        assertTrue(isRedditMediaHost("https://b.thumbs.redditmedia.com/a.jpg"))
        assertFalse(isRedditMediaHost("https://www.reddit.com/r/pics/"))
        assertFalse(isRedditMediaHost("https://evilredd.it/a.jpg"))
        assertFalse(isRedditMediaHost("https://i.redd.it.evil.com/a.jpg"))
        assertFalse(isRedditMediaHost("not a url"))
    }

}
