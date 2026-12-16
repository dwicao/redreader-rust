package org.quantumbadger.redreader.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.quantumbadger.redreader.Prefs

/** Re-schedules the inbox checker after reboot (port of BootReceiver). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        Prefs.init(context)
        NewMessageChecker.schedule(context)
    }
}
