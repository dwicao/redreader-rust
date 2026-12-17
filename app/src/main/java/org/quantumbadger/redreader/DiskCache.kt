package org.quantumbadger.redreader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Simple on-disk HTTP cache (the Rust port replaces the original
 * `CacheManager`/`CacheDbManager` SQLite index with content-addressed
 * files; entries expire by age and are pruned by RegularCachePruner).
 */
object DiskCache {

    private fun dir(context: Context): File =
        File(context.cacheDir, "http").apply { mkdirs() }

    private fun keyFor(url: String, account: String): String =
        RustCore.callString(
            "util.sha256_hex",
            JSONObject().put("text", "$account\n$url"),
            "text"
        )

    private fun isFresh(nowMs: Long, lastModifiedMs: Long, maxAgeMs: Long): Boolean =
        RustCore.call(
            "util.cache_fresh",
            JSONObject()
                .put("nowMs", nowMs)
                .put("lastModifiedMs", lastModifiedMs)
                .put("maxAgeMs", maxAgeMs)
        ).optBoolean("fresh")

    /** Returns the body when a fresh-enough entry exists, else null. */
    fun get(context: Context, url: String, maxAgeMs: Long): String? {
        val file = File(dir(context), keyFor(url, currentAccount()))
        if (!file.exists()) return null
        if (!isFresh(System.currentTimeMillis(), file.lastModified(), maxAgeMs)) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    fun put(context: Context, url: String, body: String) {
        runCatching {
            File(dir(context), keyFor(url, currentAccount()))
                .writeText(body, Charsets.UTF_8)
        }
    }

    /** Deletes a single entry (e.g. a poisoned non-listing body). */
    fun delete(context: Context, url: String) {
        runCatching { File(dir(context), keyFor(url, currentAccount())).delete() }
    }

    fun clear(context: Context) {
        dir(context).listFiles()?.forEach { runCatching { it.delete() } }
    }

    /** Deletes entries not touched within [maxAgeMs]; returns freed bytes. */
    fun prune(context: Context, maxAgeMs: Long): Long {
        val files = dir(context).listFiles()?.toList().orEmpty()
        if (files.isEmpty()) return 0L
        // One batched Rust call decides the whole directory's fate
        // (same freshness rule as isFresh) instead of one JNI call per file.
        val entries = JSONArray()
        files.forEach { file ->
            entries.put(
                JSONObject()
                    .put("name", file.name)
                    .put("modified", file.lastModified())
            )
        }
        val delete = RustCore.call(
            "cache.prune_plan",
            JSONObject()
                .put("entries", entries)
                .put("nowMs", System.currentTimeMillis())
                .put("maxAgeMs", maxAgeMs)
        ).optJSONArray("delete") ?: return 0L
        val names = mutableSetOf<String>()
        for (i in 0 until delete.length()) names.add(delete.optString(i))
        var freed = 0L
        files.forEach { file ->
            if (file.name in names) {
                freed += file.length()
                runCatching { file.delete() }
            }
        }
        return freed
    }

    private fun currentAccount(): String = Prefs.username ?: "anonymous"
}
