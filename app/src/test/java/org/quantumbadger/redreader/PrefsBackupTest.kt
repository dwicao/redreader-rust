package org.quantumbadger.redreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the preferences backup envelope (export/import round-trip). */
class PrefsBackupTest {

    @Test
    fun roundTripPreservesTypes() {
        val original = mapOf<String, Any>(
            "str_key" to "hello",
            "bool_key" to true,
            "int_key" to 42,
            "long_key" to 1234567890123L,
            "float_key" to 1.5f,
            "set_key" to setOf("a", "b")
        )
        val restored = UiHelpers.prefsMapFromJson(UiHelpers.prefsMapToJson(original))
        assertEquals(original, restored)
    }

    @Test
    fun foreignJsonIsRejected() {
        assertNull(UiHelpers.prefsMapFromJson("""{"format":"something-else","entries":{}}"""))
        assertNull(UiHelpers.prefsMapFromJson("not json at all"))
        assertNull(UiHelpers.prefsMapFromJson("{}"))
    }

    @Test
    fun unsupportedTypesAreSkipped() {
        val json = UiHelpers.prefsMapToJson(
            mapOf("ok" to "v", "bad" to listOf(1, 2, 3))
        )
        val restored = UiHelpers.prefsMapFromJson(json)
        assertEquals(mapOf<String, Any>("ok" to "v"), restored)
        assertTrue(json.contains("redreader-rust-prefs-1"))
    }
}
