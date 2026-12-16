package org.quantumbadger.redreader.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.quantumbadger.redreader.DiskCache
import org.quantumbadger.redreader.ImageLoader
import org.quantumbadger.redreader.Prefs

/** Prunes aged HTTP/image cache entries (port of RegularCachePruner). */
class RegularCachePruner : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        Prefs.init(context)
        Thread {
            val maxAgeMs = 30L * 24L * 60L * 60L * 1000L
            DiskCache.prune(context, maxAgeMs)
            ImageLoader.pruneOld(context, maxAgeMs)
        }.start()
    }
}
