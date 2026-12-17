package org.quantumbadger.redreader

import org.junit.Assert.assertEquals
import org.junit.Test

/** JVM tests for the pure filename/mime derivation used when saving media. */
class MediaSaverTest {

    @Test
    fun imageUrlKeepsNameAndMime() {
        val (name, mime) = MediaSaver.fileNameAndMime(
            "https://i.redd.it/abc123.jpg?width=1080", null
        )
        assertEquals("abc123.jpg", name)
        assertEquals("image/jpeg", mime)
    }

    @Test
    fun gifWithWebpParamsStaysGif() {
        val (name, mime) = MediaSaver.fileNameAndMime(
            "https://external-preview.redd.it/D9gIb.gif?auto=webp&s=4285", null
        )
        assertEquals("D9gIb.gif", name)
        assertEquals("image/gif", mime)
    }

    @Test
    fun gifNamedMp4QuerySavesAsVideo() {
        // preview.redd.it GIF posts: bytes are MP4 behind a .gif name.
        val (name, mime) = MediaSaver.fileNameAndMime(
            "https://preview.redd.it/geepu510f28i1.gif?width=720&format=mp4&s=1f08", null
        )
        assertEquals("geepu510f28i1.mp4", name)
        assertEquals("video/mp4", mime)
    }

    @Test
    fun videoUrlIsVideoMime() {
        val (name, mime) = MediaSaver.fileNameAndMime(
            "https://v.redd.it/xyz/DASH_720.mp4?source=fallback", null
        )
        assertEquals("DASH_720.mp4", name)
        assertEquals("video/mp4", mime)
    }

    @Test
    fun extensionlessFallsBackToContentType() {
        val (name, mime) = MediaSaver.fileNameAndMime(
            "https://preview.redd.it/noext", "image/png"
        )
        assertEquals("image/png", mime)
        assertEquals("noext.png", name)
    }
}
