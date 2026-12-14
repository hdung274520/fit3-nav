package com.fit3nav.bridge

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Transport A (Default): posts a silent, single-ID notification formatted for Fit3Nav's
 * RAM notice table scanner (0x2c0ed1f8). Enable "Fit3Nav Bridge" notifications in Galaxy Wearable
 * so Samsung's normal BT connection syncs updates instantly with zero NAND wear.
 */
object BridgeNotifier {
    private const val CHANNEL_ID = "fit3nav_bridge"
    private const val NOTIF_ID = 1001

    private fun ensureChannel(ctx: Context): NotificationManager {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Fit3Nav Watch Sync",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                description = "Bridges Google Maps turn data to Galaxy Fit3"
            }
            nm.createNotificationChannel(ch)
        }
        return nm
    }

    fun send(ctx: Context, nav: NavData): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return false

        val nm = ensureChannel(ctx)
        val notif = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav_small)
            .setContentTitle(NavPacketCodec.formatBridgeTitle(nav))
            .setContentText(NavPacketCodec.formatBridgeText(nav))
            .setSilent(true)
            .setOnlyAlertOnce(false) // must alert Wearable plugin so updated text syncs to Fit3 RAM
            .setOngoing(false)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .build()
        nm.notify(NOTIF_ID, notif)
        return true
    }

    fun clear(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIF_ID)
    }
}
