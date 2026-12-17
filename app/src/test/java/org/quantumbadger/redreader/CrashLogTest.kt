package org.quantumbadger.redreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale

/** JVM tests for the pure CrashLog formatting/naming pieces. */
class CrashLogTest {

    @Test
    fun formatReportContainsContextAndStacktrace() {
        val report = CrashLog.formatReport(
            timestamp = "2026-12-17 09:00:00.000",
            versionName = "1.63-rust9",
            versionCode = 177,
            device = "Google Pixel 8",
            androidVersion = "16",
            sdkInt = 36,
            threadName = "main",
            throwable = RuntimeException("boom")
        )
        assertTrue(report.contains("Time: 2026-12-17 09:00:00.000"))
        assertTrue(report.contains("Version: 1.63-rust9 (177)"))
        assertTrue(report.contains("Device: Google Pixel 8"))
        assertTrue(report.contains("Android: 16 (SDK 36)"))
        assertTrue(report.contains("Thread: main"))
        assertTrue(report.contains("RuntimeException: boom"))
        assertTrue(report.contains("CrashLogTest"))
    }

    @Test
    fun logFileNamesUseDate() {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .parse("2026-12-17 09:30:15")!!
        assertEquals("redreader-rust-2026-12-17.log", CrashLog.rollingLogName(date))
        assertEquals("crash-20261217-093015.log", CrashLog.crashFileName(date))
    }
}
