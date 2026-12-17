package org.quantumbadger.redreader

import org.junit.Assert.assertArrayEquals
import org.junit.Test

/**
 * JVM tests for the comment adapter's identity diff (perf phase 2):
 * targeted range notifications must match appends, prepends and
 * collapse removals exactly, with no blanket data-set invalidation.
 */
class CommentAdapterDiffTest {

    private fun rows(n: Int): List<Any> = (0 until n).map { Any() }

    @Test
    fun appendKeepsPrefix() {
        val old = rows(3)
        val new = old + rows(2)
        assertArrayEquals(intArrayOf(3, 0, 2), org.quantumbadger.redreader.adapters.CommentAdapter.diffRange(old, new))
    }

    @Test
    fun prependKeepsSuffix() {
        val old = rows(3)
        val new = rows(2) + old
        assertArrayEquals(intArrayOf(0, 0, 2), org.quantumbadger.redreader.adapters.CommentAdapter.diffRange(old, new))
    }

    @Test
    fun collapseRemovesMiddleKeepsSuffix() {
        val old = rows(5)
        val new = listOf(old[0], old[1], old[4])
        assertArrayEquals(intArrayOf(2, 2, 0), org.quantumbadger.redreader.adapters.CommentAdapter.diffRange(old, new))
    }

    @Test
    fun expandInsertsMiddleKeepsSuffix() {
        val expanded = rows(5)
        val collapsed = listOf(expanded[0], expanded[1], expanded[4])
        assertArrayEquals(intArrayOf(2, 0, 2), org.quantumbadger.redreader.adapters.CommentAdapter.diffRange(collapsed, expanded))
    }

    @Test
    fun noChangeIsAllPrefix() {
        val old = rows(4)
        assertArrayEquals(intArrayOf(4, 0, 0), org.quantumbadger.redreader.adapters.CommentAdapter.diffRange(old, old))
    }

    @Test
    fun emptyOldInsertsEverything() {
        assertArrayEquals(intArrayOf(0, 0, 3), org.quantumbadger.redreader.adapters.CommentAdapter.diffRange(emptyList(), rows(3)))
    }
}
