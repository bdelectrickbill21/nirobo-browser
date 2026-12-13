package org.nirobo.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * "Charging alarm" (about:phone, Store.chargeAlarmOn/chargeAlarmPct): an Android app CANNOT actually
 * stop charging - there is no public API for that, on any phone, without root. This only rings + vibrates
 * on a loop once the battery reaches the chosen percent, as a reminder, until the phone is unplugged or
 * the notification's "Stop ringing" is tapped (tapping it does not disable the feature, just this ring).
 */

/** Manifest-registered: starts/stops ChargeAlarmService as the charger is plugged in/out. */
internal class ChargeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_POWER_CONNECTED -> {
                if (Store(ctx).chargeAlarmOn) {
                    val i = Intent(ctx, ChargeAlarmService::class.java)
                    try {
                        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
                    } catch (e: Exception) {
                    }
                }
            }
            Intent.ACTION_POWER_DISCONNECTED -> {
                try { ctx.stopService(Intent(ctx, ChargeAlarmService::class.java)) } catch (e: Exception) { }
            }
        }
    }
}

internal class ChargeAlarmService : Service() {
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var rung = false

    private val battReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            intent ?: return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            if (level < 0 || scale <= 0) return
            if (plugged == 0) {
                stopSelf()
                return
            }
            val pct = level * 100 / scale
            if (!rung && pct >= Store(this@ChargeAlarmService).chargeAlarmPct) {
                rung = true
                ring()
            }
            try {
                (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .notify(79, notification(pct, rung))
            } catch (e: Exception) {
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(CH, "Charging alarm", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val n = notification(-1, false)
            if (Build.VERSION.SDK_INT >= 34) startForeground(79, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(79, n)
        } catch (e: Exception) {
            stopSelf()
            return
        }
        try { registerReceiver(battReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (e: Exception) { }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getStringExtra("act") == "stop") stopSelf()
        return Service.START_STICKY
    }

    override fun onDestroy() {
        try { unregisterReceiver(battReceiver) } catch (e: Exception) { }
        stopRinging()
        super.onDestroy()
    }

    private fun ring() {
        try {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            val r = RingtoneManager.getRingtone(this, uri)
            if (Build.VERSION.SDK_INT >= 28) {
                r.audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                r.isLooping = true
            }
            r.play()
            ringtone = r
        } catch (e: Exception) {
        }
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            val pattern = longArrayOf(0, 700, 300)
            if (Build.VERSION.SDK_INT >= 26) {
                v?.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                v?.vibrate(pattern, 0)
            }
            vibrator = v
        } catch (e: Exception) {
        }
    }

    private fun stopRinging() {
        try { ringtone?.stop() } catch (e: Exception) { }
        try { vibrator?.cancel() } catch (e: Exception) { }
        ringtone = null
        vibrator = null
    }

    private fun notification(pct: Int, ringing: Boolean): Notification {
        val stopIntent = Intent(this, ChargeAlarmService::class.java).putExtra("act", "stop")
        val stopPi = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (ringing) "Unplug now${if (pct >= 0) " - battery at $pct%" else ""}"
            else "Charging - will alert at ${Store(this).chargeAlarmPct}%${if (pct >= 0) " (now $pct%)" else ""}"
        val b = Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
            .setOngoing(true)
            .setOnlyAlertOnce(!ringing)
            .setContentTitle(title)
            .setContentIntent(widgetTap(this, "charge"))
        if (ringing) {
            b.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_lock_silent_mode),
                    "Stop ringing", stopPi
                ).build()
            )
        }
        return b.build()
    }

    companion object {
        const val CH = "charge_alarm"
    }
}
