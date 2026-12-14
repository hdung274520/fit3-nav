package com.fit3nav.bridge

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Transport A (Default): posts a non-silent notification (channel muted, vibration off) formatted
 * for Fit3Nav's RAM notice table scanner (0x2c0ed1f8).
 *
 * Note: Samsung Galaxy Wearable drops notifications marked with setSilent(true) or
 * CATEGORY_NAVIGATION, and may ignore in-place updates on the same ID; rotating between two IDs
 * ensures Wearable syncs every turn update to Fit3 RAM immediately.
 */
object BridgeNotifier {
    private const val CHANNEL_ID = "fit3nav_bridge_v2"
    private const val ID_A = 1001
    private const val ID_B = 1002
    @Volatile private var curId = ID_A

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
                setShowBadge(false)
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
        val nextId = if (curId == ID_A) ID_B else ID_A
        val prevId = curId
        curId = nextId

        val notif = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav_small)
            .setContentTitle(NavPacketCodec.formatBridgeTitle(nav))
            .setContentText(NavPacketCodec.formatBridgeText(nav))
            .setOnlyAlertOnce(false)
            .setOngoing(false)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        nm.notify(nextId, notif)
        nm.cancel(prevId)
        return true
    }

    fun clear(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(ID_A)
        nm.cancel(ID_B)
    }
}
