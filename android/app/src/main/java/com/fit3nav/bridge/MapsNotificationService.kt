package com.fit3nav.bridge

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.atomic.AtomicInteger

/**
 * Listens to Google Maps turn-by-turn notifications on Galaxy A36 5G and dispatches compact
 * updates to Galaxy Fit3 via Notification Bridge (default) and/or RFCOMM Ch.29.
 */
class MapsNotificationService : NotificationListenerService() {

    private var lastSent: NavData? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching {
            activeNotifications?.firstOrNull {
                it.packageName == MAPS_PKG && (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
            }?.let { onNotificationPosted(it) }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != MAPS_PKG) return
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        val extras = notif.extras ?: return

        val title = (extras.getCharSequence(Notification.EXTRA_TITLE)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG))
            ?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
            ?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        val iconBmp = extractLargeIcon(this, notif)
        val arrow = ArrowDetector.detect(title, text, iconBmp)
        val cleanTitle = VietnameseAscii.cleanUtf8(title, 63)
        val cleanText = VietnameseAscii.cleanUtf8(text, 63)
        val (dist, road) = splitMapsTitleAndRoad(cleanTitle, cleanText)
        val eta = VietnameseAscii.cleanUtf8(subText, 23)
        val urgent = ArrowDetector.isUrgentDistance(dist)

        val prev = lastSent
        val vib = prev == null || prev.arrow != arrow || (urgent && !prev.urgent)
        val candidate = NavData(
            seq = SEQ.incrementAndGet(),
            arrow = arrow,
            distance = dist,
            road = road,
            eta = eta,
            active = true,
            vibrate = vib,
            urgent = urgent
        )
        if (candidate.sameContent(prev)) return
        lastSent = candidate
        dispatch(this, candidate)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != MAPS_PKG) return
        if ((sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (lastSent == null) return
        lastSent = null
        val stop = NavData(
            seq = SEQ.incrementAndGet(),
            arrow = ArrowType.NONE,
            distance = "DONE",
            road = "Navigation ended",
            eta = "",
            active = false
        )
        dispatch(this, stop)
        BridgeNotifier.clear(this)
    }

    private fun splitMapsTitleAndRoad(cleanTitle: String, cleanText: String): Pair<String, String> {
        val distOnlyRe = Regex("^([0-9]+(?:[.,][0-9]+)?\\s*(?:km|m|mi|ft|yd))$", RegexOption.IGNORE_CASE)
        // Google Maps often combines distance and instruction in EXTRA_TITLE, e.g. "60 m - Rẽ trái"
        val sepMatch = Regex("^([0-9]+(?:[.,][0-9]+)?\\s*(?:km|m|mi|ft|yd))\\s*[-/]+\\s*(.+)$", RegexOption.IGNORE_CASE)
            .find(cleanTitle)
        if (sepMatch != null) {
            val d = VietnameseAscii.clean(sepMatch.groupValues[1], 23)
            val tail = sepMatch.groupValues[2].trim()
            val r = VietnameseAscii.cleanUtf8(when {
                cleanText.isEmpty() -> tail
                cleanText.equals(tail, ignoreCase = true) -> tail
                else -> "$tail - $cleanText"
            }, 63)
            return d to r
        }
        if (distOnlyRe.matches(cleanTitle)) {
            return VietnameseAscii.clean(cleanTitle, 23) to VietnameseAscii.cleanUtf8(cleanText, 63)
        }
        if (distOnlyRe.matches(cleanText)) {
            return VietnameseAscii.clean(cleanText, 23) to VietnameseAscii.cleanUtf8(cleanTitle, 63)
        }
        val combined = VietnameseAscii.cleanUtf8(when {
            cleanTitle.isEmpty() -> cleanText
            cleanText.isEmpty() -> cleanTitle
            cleanText.equals(cleanTitle, ignoreCase = true) -> cleanTitle
            else -> "$cleanTitle - $cleanText"
        }, 63)
        return "NOW" to combined
    }

    private fun extractLargeIcon(ctx: Context, notif: Notification): Bitmap? {
        val icon = notif.getLargeIcon() ?: return null
        val drawable = icon.loadDrawable(ctx) ?: return null
        if (drawable is BitmapDrawable && drawable.bitmap != null) return drawable.bitmap
        val w = drawable.intrinsicWidth.coerceIn(16, 128)
        val h = drawable.intrinsicHeight.coerceIn(16, 128)
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, w, h)
            drawable.draw(canvas)
        }
    }

    companion object {
        const val MAPS_PKG = "com.google.android.apps.maps"
        val SEQ = AtomicInteger(1)

        fun dispatch(ctx: Context, nav: NavData) {
            val mode = NavPrefs.getMode(ctx)
            val parts = mutableListOf<String>()
            if (mode == TransportMode.BRIDGE || mode == TransportMode.BOTH) {
                val ok = BridgeNotifier.send(ctx, nav)
                parts += if (ok) "Bridge ok (#${nav.seq})" else "Bridge need POST_NOTIFICATIONS"
            }
            if (mode == TransportMode.RFCOMM || mode == TransportMode.BOTH) {
                Fit3RfcommClient.enqueue(ctx, NavPrefs.getMac(ctx), nav)
                parts += "RFCOMM queued"
            }
            NavBus.publish(nav, parts.joinToString(" | "))
        }
    }
}
