package org.quantumbadger.redreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * JVM tests for [ArchiveApi] response parsing. Fixtures mirror the
 * live shapes verified against both archives: Arctic Shift
 * `/api/comments/ids` and PullPush `/reddit/search/comment/` return
 * `{"data":[{id, body, author, created_utc, ...}]}`.
 */
class ArchiveApiTest {

    private val arcticFixture = """
        {"data":[{
          "id":"fcsrerv","body":"Just sitting in a room....",
          "author":"Nightroad_Rider13","created_utc":1577923199,
          "link_id":"t3_einagg","subreddit":"AskReddit","score":1
        }]}
    """.trimIndent()

    private val pullpushFixture = """
        {"data":[{
          "id":"fcsrerv","body":"Just sitting in a room....",
          "author":"Nightroad_Rider13","created_utc":1577923199
        }],"metadata":{},"error":null}
    """.trimIndent()

    @Test
    fun parsesArcticShiftResponse() {
        val recovered = ArchiveApi.parseArchiveJson(arcticFixture, "fcsrerv", "Arctic Shift")
        assertEquals("Just sitting in a room....", recovered?.body)
        assertEquals("Nightroad_Rider13", recovered?.author)
        assertEquals(1577923199.0, recovered?.createdUtc ?: -1.0, 0.0)
        assertEquals("Arctic Shift", recovered?.source)
    }

    @Test
    fun parsesPullPushResponse() {
        val recovered = ArchiveApi.parseArchiveJson(pullpushFixture, "fcsrerv", "PullPush")
        assertEquals("Just sitting in a room....", recovered?.body)
        assertEquals("PullPush", recovered?.source)
    }

    @Test
    fun removedPlaceholderIsNotRecovered() {
        val json = """{"data":[{"id":"abc","body":"[removed]","author":"u1","created_utc":1}]}"""
        assertNull(ArchiveApi.parseArchiveJson(json, "abc", "Arctic Shift"))
    }

    @Test
    fun deletedPlaceholderIsNotRecovered() {
        val json = """{"data":[{"id":"abc","body":"[deleted]","author":"[deleted]","created_utc":1}]}"""
        assertNull(ArchiveApi.parseArchiveJson(json, "abc", "Arctic Shift"))
    }

    @Test
    fun emptyDataIsNotRecovered() {
        assertNull(ArchiveApi.parseArchiveJson("""{"data":[]}""", "abc", "PullPush"))
    }

    @Test
    fun malformedJsonIsNotRecovered() {
        assertNull(ArchiveApi.parseArchiveJson("not json", "abc", "Arctic Shift"))
        assertNull(ArchiveApi.parseArchiveJson("""{"error":"boom"}""", "abc", "Arctic Shift"))
    }

    @Test
    fun picksEntryMatchingExpectedId() {
        val json = """{"data":[
          {"id":"other","body":"wrong one","author":"u1","created_utc":1},
          {"id":"abc","body":"the right one","author":"u2","created_utc":2}
        ]}"""
        val recovered = ArchiveApi.parseArchiveJson(json, "abc", "Arctic Shift")
        assertEquals("the right one", recovered?.body)
    }

    @Test
    fun fallsBackToFirstUsableEntry() {
        // First entry was captured only after removal; second is usable
        // but does not carry the expected id.
        val json = """{"data":[
          {"id":"abc","body":"[removed]","author":"u1","created_utc":1},
          {"id":"zzz","body":"usable body","author":"u1","created_utc":1}
        ]}"""
        val recovered = ArchiveApi.parseArchiveJson(json, "abc", "Arctic Shift")
        assertEquals("usable body", recovered?.body)
    }

    @Test
    fun blankBodyIsNotRecovered() {
        val json = """{"data":[{"id":"abc","body":"  ","author":"u1","created_utc":1}]}"""
        assertNull(ArchiveApi.parseArchiveJson(json, "abc", "Arctic Shift"))
    }

    @Test
    fun parsesWaybackSnapshotUrl() {
        val json = """{"url":"reddit.com/r/x/comments/y/z/",
          "archived_snapshots":{"closest":{
            "status":"200","available":true,
            "url":"https://web.archive.org/web/20200101000000/https://www.reddit.com/r/x/comments/y/z/",
            "timestamp":"20200101000000"}}}"""
        assertEquals(
            "https://web.archive.org/web/20200101000000/https://www.reddit.com/r/x/comments/y/z/",
            ArchiveApi.parseWaybackJson(json)
        )
    }

    @Test
    fun waybackWithoutSnapshotIsNull() {
        assertNull(ArchiveApi.parseWaybackJson("""{"archived_snapshots":{}}"""))
        assertNull(ArchiveApi.parseWaybackJson("not json"))
    }

    @Test
    fun removedBodyDetection() {
        assertTrue(ArchiveApi.isRemovedBody("[removed]"))
        assertTrue(ArchiveApi.isRemovedBody("[deleted]"))
        assertTrue(ArchiveApi.isRemovedBody(""))
        assertFalse(ArchiveApi.isRemovedBody("actual text"))
        assertFalse(ArchiveApi.isRemovedBody("[removed] and more"))
    }
}
