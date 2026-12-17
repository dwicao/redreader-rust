package org.quantumbadger.redreader

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.Date
import java.util.TimeZone

/**
 * Crash + diagnostic logging into the public `Download/redreader-rust/`
 * folder, so a failure can be debugged from the files alone:
 * - one `crash-<timestamp>.log` per uncaught exception (full stacktrace),
 * - one rolling `redreader-rust-<yyyy-MM-dd>.log` per day for app logs.
 *
 * API 29+ writes go through MediaStore (no permission needed for files
 * the app creates there); pre-29 uses direct paths (legacy permission
 * is declared capped at SDK 28). Every write is best-effort: logging
 * must never crash the app itself.
 */
object CrashLog {

    private const val TAG = "CrashLog"
    private const val DIR_RELATIVE_PATH = "Download/redreader-rust/"
    private const val DIR_NAME = "redreader-rust"

    private val lock = Any()

    @Volatile
    private var appContext: Context? = null

    /** Install the uncaught-exception handler. Call first in Application.onCreate. */
    fun install(context: Context) {
        appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                writeCrashReport(context.applicationContext, throwable, thread)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to write crash report", e)
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    /** Append one timestamped entry (with optional stacktrace) to today's log. */
    fun log(tag: String, message: String, throwable: Throwable? = null) {
        val context = appContext ?: return
        try {
            val line = buildString {
                append(timestamp()).append(" [").append(tag).append("] ")
                append(message)
                if (throwable != null) {
                    append("\n").append(throwable.stackTraceToString())
                }
            }
            synchronized(lock) {
                appendText(context, rollingLogName(Date()), line + "\n")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to append log", e)
        }
    }

    // --- formatting (implemented in the Rust core; see crashlog.rs) ---------

    private fun offsetSec(epochMs: Long): Int =
        TimeZone.getDefault().getOffset(epochMs) / 1000

    fun timestamp(): String {
        val now = System.currentTimeMillis()
        return RustCore.callString(
            "crashlog.timestamp",
            JSONObject().put("epochMs", now).put("offsetSec", offsetSec(now)),
            "text"
        )
    }

    fun rollingLogName(date: Date): String = RustCore.callString(
        "crashlog.rolling_name",
        JSONObject().put("epochMs", date.time).put("offsetSec", offsetSec(date.time)),
        "text"
    )

    fun crashFileName(date: Date): String = RustCore.callString(
        "crashlog.crash_name",
        JSONObject().put("epochMs", date.time).put("offsetSec", offsetSec(date.time)),
        "text"
    )

    fun formatReport(
        timestamp: String,
        versionName: String,
        versionCode: Int,
        device: String,
        androidVersion: String,
        sdkInt: Int,
        threadName: String,
        throwable: Throwable
    ): String = RustCore.callString(
        "crashlog.report",
        JSONObject()
            .put("timestamp", timestamp)
            .put("versionName", versionName)
            .put("versionCode", versionCode)
            .put("device", device)
            .put("androidVersion", androidVersion)
            .put("sdkInt", sdkInt)
            .put("threadName", threadName)
            .put("stacktrace", throwable.stackTraceToString()),
        "text"
    )

    // --- crash reporting ------------------------------------------------------

    private fun writeCrashReport(context: Context, throwable: Throwable, thread: Thread) {
        val (versionName, versionCode) = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName.orEmpty() to info.longVersionCode.toInt()
        } catch (e: Exception) {
            "?" to 0
        }
        val report = formatReport(
            timestamp = timestamp(),
            versionName = versionName,
            versionCode = versionCode,
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            threadName = thread.name,
            throwable = throwable
        )
        synchronized(lock) {
            writeText(context, crashFileName(Date()), report)
        }
        Log.e(TAG, report)
    }

    // --- storage backends -----------------------------------------------------

    private fun appendText(context: Context, name: String, text: String) {
        if (Build.VERSION.SDK_INT >= 29) {
            val uri = findMediaStoreUri(context, name) ?: createMediaStoreFile(context, name)
            if (uri != null) {
                context.contentResolver.openFileDescriptor(uri, "wa")?.use { pfd ->
                    pfd.fileDescriptor.writeText(text)
                }
                return
            }
        }
        directFile(context, name).appendText(text)
    }

    private fun writeText(context: Context, name: String, text: String) {
        if (Build.VERSION.SDK_INT >= 29) {
            val uri = createMediaStoreFile(context, name) ?: findMediaStoreUri(context, name)
            if (uri != null) {
                context.contentResolver.openFileDescriptor(uri, "w")?.use { pfd ->
                    pfd.fileDescriptor.writeText(text)
                }
                return
            }
        }
        directFile(context, name).writeText(text)
    }

    private fun createMediaStoreFile(context: Context, name: String) =
        try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, DIR_RELATIVE_PATH)
            }
            context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (e: Exception) {
            Log.w(TAG, "MediaStore insert failed for $name", e)
            null
        }

    private fun findMediaStoreUri(context: Context, name: String) =
        try {
            val uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val projection = arrayOf(MediaStore.Downloads._ID)
            val selection = "${MediaStore.Downloads.DISPLAY_NAME}=? AND " +
                "${MediaStore.Downloads.RELATIVE_PATH}=?"
            context.contentResolver.query(
                uri, projection, selection,
                arrayOf(name, DIR_RELATIVE_PATH), null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                    android.content.ContentUris.withAppendedId(uri, cursor.getLong(idIndex))
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "MediaStore query failed for $name", e)
            null
        }

    private fun directFile(context: Context, name: String): File {
        if (Build.VERSION.SDK_INT < 29) {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                DIR_NAME
            )
            dir.mkdirs()
            return File(dir, name)
        }
        // MediaStore unavailable: fall back to the app-specific dir.
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
        val dir = File(base, DIR_NAME)
        dir.mkdirs()
        return File(dir, name)
    }

    private fun java.io.FileDescriptor.writeText(text: String) {
        java.io.FileOutputStream(this).use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }
}
