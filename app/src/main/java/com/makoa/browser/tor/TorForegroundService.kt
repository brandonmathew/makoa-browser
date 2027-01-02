package com.makoa.browser.tor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.makoa.browser.MainActivity
import com.makoa.browser.R

/**
 * Foreground keepalive for the embedded Tor daemon.
 *
 * tor-android's own TorService is a plain background service
 * (verified in the 0.4.9.18.1 AAR manifest: no
 * foregroundServiceType, no startForeground call). Without a
 * foreground service in the process, Android Doze / app standby /
 * OEM battery managers (Samsung) may kill the process while the
 * app is backgrounded, taking Tor down with it — the device
 * symptom "Tor keeps disconnecting". Orbot solves this by hosting
 * Tor inside its VPN foreground service; Makoa has no VPN, so
 * this specialUse foreground service holds process importance
 * while Tor is desired on. It does no networking itself.
 */
class TorForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: DEFAULT_TEXT
        startForegroundWith(text)
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // specialUse has no system time limit; if a future Android
        // imposes one, stop cleanly — TorController health checks
        // will restart Tor (and this service) while desired on.
        stopSelf()
    }

    private fun startForegroundWith(text: String) {
        val notification = buildNotification(this, text)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "makoa_tor"
        private const val NOTIFICATION_ID = 9150
        private const val EXTRA_TEXT = "text"
        const val DEFAULT_TEXT = "Tor is connecting…"

        /** Start (or update) the keepalive. Safe to call repeatedly. */
        fun start(context: Context, text: String = DEFAULT_TEXT) {
            val intent = Intent(context, TorForegroundService::class.java)
                .putExtra(EXTRA_TEXT, text)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(
                    Intent(context, TorForegroundService::class.java),
                )
            }
        }

        /** Update notification text without restarting the service. */
        fun updateText(context: Context, text: String) {
            val manager = context.getSystemService(NotificationManager::class.java)
                ?: return
            runCatching {
                manager.notify(NOTIFICATION_ID, buildNotification(context, text))
            }
        }

        private fun buildNotification(context: Context, text: String): Notification {
            val manager =
                context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26 && manager != null &&
                manager.getNotificationChannel(CHANNEL_ID) == null
            ) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Tor connection",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description =
                            "Keeps the Tor connection alive while browsing"
                        setShowBadge(false)
                    },
                )
            }
            val openApp = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE,
            )
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(context, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }
            return builder
                .setContentTitle("Makoa Browser")
                .setContentText(text)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(openApp)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
        }
    }
}
