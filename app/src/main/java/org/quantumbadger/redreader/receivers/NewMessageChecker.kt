package org.quantumbadger.redreader.receivers

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import org.quantumbadger.redreader.AccountManager
import org.quantumbadger.redreader.RustCore
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.activities.InboxListingActivity

/**
 * Periodic unread-message check (port of NewMessageChecker): hourly alarm,
 * fetches /message/unread.json and posts a notification when there are
 * unread messages.
 */
class NewMessageChecker : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        Prefs.init(context)
        schedule(context)
        if (!Prefs.messageNotifications) return
        if (!AccountManager.isLoggedIn()) return
        Thread {
            try {
                val path = RedditApi.listingPath(
                    JSONObject().put("kind", "unread").put("limit", 25)
                )
                val raw = RedditApi.getJsonText(context, path, fresh = true)
                val parsed = RedditApi.parseListing(raw)
                // Diff against the ids seen on previous polls (Rust):
                // only genuinely new messages notify, instead of
                // re-notifying the same unread set every hour.
                val fetchedIds = parsed.messages
                    .map { it.name.ifEmpty { it.id } }
                    .filter { it.isNotEmpty() }
                val newIds = RustCore.call(
                    "inbox.new_ids",
                    JSONObject()
                        .put("known", JSONArray(Prefs.knownMessageIds()))
                        .put("fetched", JSONArray(fetchedIds))
                ).optJSONArray("ids") ?: JSONArray()
                Prefs.setKnownMessageIds(fetchedIds)
                if (newIds.length() > 0) {
                    notifyNewMessages(context, newIds.length())
                }
            } catch (e: Exception) {
                // Silent: token may need a fresh login; next alarm retries.
            }
        }.start()
    }

    private fun notifyNewMessages(context: Context, count: Int) {
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Messages", NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "New Reddit messages" }
            manager.createNotificationChannel(channel)
        }
        val openIntent = Intent(context, InboxListingActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pending = PendingIntent.getActivity(
            context, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_action_sent_messages_dark)
            .setContentTitle("RedReader")
            .setContentText(
                if (count == 1) "You have 1 new message" else "You have $count new messages"
            )
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    companion object {
        private const val CHANNEL_ID = "rr_rust_messages"
        private const val NOTIFICATION_ID = 4201
        private const val INTERVAL_MS = 60L * 60L * 1000L

        fun schedule(context: Context) {
            org.quantumbadger.redreader.Prefs.init(context)
            if (!org.quantumbadger.redreader.Prefs.notificationsEnabled(context)) return
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, NewMessageChecker::class.java)
            val pending = PendingIntent.getBroadcast(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val triggerAt = SystemClock.elapsedRealtime() + INTERVAL_MS
            try {
                alarm.setInexactRepeating(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, INTERVAL_MS, pending
                )
            } catch (e: SecurityException) {
                // SCHEDULE_EXACT_ALARM not required for inexact repeating; ignore.
            }
        }
    }
}
