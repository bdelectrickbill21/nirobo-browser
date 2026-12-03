package org.nirobo.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The "Close private tabs" notification, shown while a private window exists.
 * It never shows a page name or address.
 */
internal object PrivateNotice {
    private const val ID = 7301
    private const val CHANNEL = "private_tabs"

    /** Set by the private window while it exists (same process as the receiver below). */
    var closer: (() -> Unit)? = null

    fun show(ctx: Context) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Private tabs", NotificationManager.IMPORTANCE_LOW))
            val tap = PendingIntent.getBroadcast(
                ctx, ID, Intent(ctx, PrivateCloseReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val n = Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("Nirobo (Private)")
                .setContentText("Close private tabs")
                .setContentIntent(tap)
                .setOngoing(true)
                .setShowWhen(false)
                .build()
            nm.notify(ID, n)
        } catch (e: Exception) {
        }
    }

    fun hide(ctx: Context) {
        try {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID)
        } catch (e: Exception) {
        }
    }
}

class PrivateCloseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        PrivateNotice.closer?.invoke()
        PrivateNotice.hide(context)
    }
}
