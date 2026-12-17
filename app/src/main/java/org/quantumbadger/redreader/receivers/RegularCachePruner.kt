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
            DiskCache.prune(context, Prefs.cacheMaxAgeEntryMs(context))
            ImageLoader.pruneOld(context, Prefs.cacheMaxAgeImageMs(context))
        }.start()
    }
}
