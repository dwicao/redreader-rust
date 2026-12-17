package org.quantumbadger.redreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * JVM tests for resolving which inline media (if any) sits under a
 * long-press offset in a comment body — the lookup behind the
 * comment media menu's Save media action.
 */
class InlineMediaSpanTest {

    private val ranges = listOf(
        Triple(10, 20, "https://i.redd.it/a.jpg"),
        Triple(30, 45, "https://preview.redd.it/b.gif")
    )

    @Test
    fun hitsInsideRangeIncludingStartExcludingEnd() {
        assertEquals("https://i.redd.it/a.jpg", UiHelpers.inlineMediaUrlAtOffset(ranges, 10))
        assertEquals("https://i.redd.it/a.jpg", UiHelpers.inlineMediaUrlAtOffset(ranges, 19))
        assertEquals("https://preview.redd.it/b.gif", UiHelpers.inlineMediaUrlAtOffset(ranges, 30))
        assertEquals("https://preview.redd.it/b.gif", UiHelpers.inlineMediaUrlAtOffset(ranges, 44))
    }

    @Test
    fun missesPlainTextAndRangeEnds() {
        assertNull(UiHelpers.inlineMediaUrlAtOffset(ranges, 9))
        assertNull(UiHelpers.inlineMediaUrlAtOffset(ranges, 20))
        assertNull(UiHelpers.inlineMediaUrlAtOffset(ranges, 29))
        assertNull(UiHelpers.inlineMediaUrlAtOffset(ranges, 45))
        assertNull(UiHelpers.inlineMediaUrlAtOffset(ranges, 1000))
    }

    @Test
    fun emptySourceSpanNeverMatches() {
        val sourceless = listOf(Triple(0, 5, ""), Triple(10, 15, "https://i.redd.it/c.png"))
        assertNull(UiHelpers.inlineMediaUrlAtOffset(sourceless, 2))
        assertEquals("https://i.redd.it/c.png", UiHelpers.inlineMediaUrlAtOffset(sourceless, 12))
    }

    @Test
    fun noRangesNoMatch() {
        assertNull(UiHelpers.inlineMediaUrlAtOffset(emptyList(), 0))
    }
}
