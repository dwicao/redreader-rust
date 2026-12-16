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

    /** Calls [method] with [args] and returns the result object. */
    fun call(method: String, args: JSONObject = JSONObject()): JSONObject {
        check(available) { "Rust core library (libredreader_core.so) is not available" }
        val raw = nativeCall(method, args.toString())
        val result = runCatching { JSONObject(raw) }
            .getOrElse { throw RustCoreException("Bad Rust result for $method: $raw") }
        result.optString("error").takeIf { it.isNotEmpty() }?.let { throw RustCoreException(it) }
        return result
    }

    fun callOrNull(method: String, args: JSONObject = JSONObject()): JSONObject? =
        runCatching { call(method, args) }.getOrNull()

    fun callString(method: String, args: JSONObject, key: String): String =
        call(method, args).optString(key)

    /** Core version string from Rust, or null when unavailable. */
    fun coreVersion(): String? =
        if (!available) null else callOrNull("core.version")?.optString("version")
}
