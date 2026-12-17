package org.quantumbadger.redreader

import org.json.JSONObject

/** Thrown when the Rust core reports an error (`{"error": ...}`). */
class RustCoreException(message: String) : IllegalStateException(message)

/**
 * JNI bridge to the Rust core (`libredreader_core.so`, crate
 * `redreader-core`). All ported logic (Reddit JSON parsing, URL routing,
 * markdown/HTML, filtering, time formatting, OAuth request building) lives
 * in Rust and is reached through the single [nativeCall] dispatcher:
 * `method` + JSON args -> JSON result.
 */
object RustCore {

    val available: Boolean

    init {
        available = try {
            System.loadLibrary("redreader_core")
            true
        } catch (t: Throwable) {
            false
        }
    }

    /** JNI entry point implemented in Rust (`Java_org_quantumbadger_redreader_RustCore_nativeCall`). */
    external fun nativeCall(method: String, argsJson: String): String

    // --- Typed JNI exports (hot scalar helpers, no JSON round-trip) ---------
    external fun nativeSampleSize(width: Int, height: Int, maxDimension: Int): Int

    external fun nativeCacheFileName(url: String): String

    external fun nativeContrastColor(background: Long): Int

    /** Bitmap sample size; 1 when the native core is unavailable. */
    fun sampleSize(width: Int, height: Int, maxDimension: Int): Int =
        if (available) nativeSampleSize(width, height, maxDimension) else 1

    /** `<sha256hex>.<ext>` cache file name for [url] (single typed call). */
    fun cacheFileName(url: String): String =
        if (available) nativeCacheFileName(url) else callString(
            "util.sha256_hex", JSONObject().put("text", url), "text"
        )

    /** Black/white contrast colour for an ARGB background (as unsigned long). */
    fun contrastColorArgb(background: Long): Int {
        if (available) return nativeContrastColor(background)
        val r = (background shr 16 and 0xFF).toDouble()
        val g = (background shr 8 and 0xFF).toDouble()
        val b = (background and 0xFF).toDouble()
        val luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        return if (luminance > 0.55) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }

    // --- Performance counters (Fase 0 audit baseline) ---------------------
    // count + total nanos per JNI method, dumped to Download/redreader-rust/
    // via CrashLog when the app backgrounds (MainActivity.onPause) so
    // before/after optimisation rounds can be compared on-device.
    private val perfStats = java.util.concurrent.ConcurrentHashMap<String, LongArray>()

    private fun recordPerf(method: String, elapsedNs: Long) {
        val slot = perfStats.computeIfAbsent(method) { LongArray(2) }
        synchronized(slot) {
            slot[0]++
            slot[1] += elapsedNs
        }
    }

    fun perfSnapshot(): String {
        val rows = perfStats.entries.map { (method, slot) ->
            val (count, totalNs) = synchronized(slot) { slot[0] to slot[1] }
            Triple(method, count, totalNs)
        }.sortedByDescending { it.third }
        return rows.joinToString("\n") { (method, count, totalNs) ->
            val avgMs = if (count > 0) totalNs / 1_000_000.0 / count else 0.0
            "jni $method count=$count avgMs=${"%.3f".format(avgMs)} totalMs=${totalNs / 1_000_000}"
        }
    }

    /** Write the accumulated counters to the daily log and reset them. */
    fun dumpPerf() {
        if (perfStats.isEmpty()) return
        val snapshot = perfSnapshot()
        perfStats.values.forEach { slot -> synchronized(slot) { slot[0] = 0; slot[1] = 0 } }
        if (snapshot.isNotEmpty()) {
            CrashLog.log("Perf", "\n$snapshot")
        }
    }

    /** Calls [method] with [args] and returns the result object. */
    fun call(method: String, args: JSONObject = JSONObject()): JSONObject {
        check(available) { "Rust core library (libredreader_core.so) is not available" }
        val startNs = System.nanoTime()
        try {
            val raw = nativeCall(method, args.toString())
            val result = runCatching { JSONObject(raw) }
                .getOrElse { throw RustCoreException("Bad Rust result for $method: $raw") }
            result.optString("error").takeIf { it.isNotEmpty() }?.let { throw RustCoreException(it) }
            return result
        } finally {
            recordPerf(method, System.nanoTime() - startNs)
        }
    }

    fun callOrNull(method: String, args: JSONObject = JSONObject()): JSONObject? =
        runCatching { call(method, args) }.getOrNull()

    fun callString(method: String, args: JSONObject, key: String): String =
        call(method, args).optString(key)

    /** Core version string from Rust, or null when unavailable. */
    fun coreVersion(): String? =
        if (!available) null else callOrNull("core.version")?.optString("version")
}
