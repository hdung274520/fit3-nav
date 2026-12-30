package com.fit3nav.bridge

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Mirrors Google Maps' own turn-by-turn notification. A route started in this app takes precedence. */
class MapsNotificationService : NotificationListenerService() {

    private var lastSent: NavData? = null
    private var key: String? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching {
            activeNotifications?.forEach { onNotificationPosted(it) }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Navigation is ongoing; reviews, traffic tips and the like are not.
        if (sbn == null || sbn.packageName != MAPS_PKG || !sbn.isOngoing) return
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
        val eta = VietnameseAscii.cleanUtf8(subText.split('·').take(2).joinToString(" - ") { it.trim() }, 23)
        val urgent = ArrowDetector.isUrgentDistance(dist)

        val prev = lastSent
        val vib = prev == null || prev.arrow != arrow || (urgent && !prev.urgent)
        val candidate = NavData(
            seq = NavDispatcher.nextSeq(),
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
        key = sbn.key
        publish(candidate)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null && sbn.key == key) end()
    }

    override fun onListenerDisconnected() {
        if (lastSent != null) end()
    }

    private fun end() {
        lastSent = null
        key = null
        publish(NavData(NavDispatcher.nextSeq(), ArrowType.NONE, "", "", "", active = false))
    }

    private fun publish(nav: NavData) {
        NavBus.google = nav.takeIf { it.active }
        if (NavBus.destination == null) NavDispatcher.dispatch(this, nav)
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
    }
}
