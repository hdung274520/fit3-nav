package com.fit3nav.bridge

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Transport A (Default): posts an Alerting-category notification backed by a 0 dB silent WAV
 * resource so Android/Samsung One UI does NOT classify the channel as Silent (Galaxy Wearable
 * ignores silent channels and never forwards them to Fit3), while keeping the phone completely
 * quiet and non-vibrating.
 */
object BridgeNotifier {
    private const val CHANNEL_ID = "fit3nav_bridge_v3"
    private const val ID_A = 1001
    private const val ID_B = 1002
    @Volatile private var curId = ID_A

    private fun ensureChannel(ctx: Context): NotificationManager {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val silentUri = Uri.parse("android.resource://${ctx.packageName}/${R.raw.silence}")
            val audioAttr = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Fit3Nav Watch Sync",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setSound(silentUri, audioAttr)
                enableVibration(true)
                vibrationPattern = longArrayOf(0L)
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

        val silentUri = Uri.parse("android.resource://${ctx.packageName}/${R.raw.silence}")
        val notif = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav_small)
            .setContentTitle(NavPacketCodec.formatBridgeTitle(nav))
            .setContentText(NavPacketCodec.formatBridgeText(nav))
            .setSound(silentUri)
            .setVibrate(longArrayOf(0L))
            .setOnlyAlertOnce(false)
            .setOngoing(false)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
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
