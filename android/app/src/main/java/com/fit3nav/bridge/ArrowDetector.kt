package com.fit3nav.bridge

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

/**
 * Hybrid Google Maps maneuver detector:
 *   1. Vietnamese & English text keywords (highest precision when present).
 *   2. Geometric pixel classifier on Notification.getLargeIcon() bitmap (crucial when Maps puts
 *      only the street name in EXTRA_TEXT and shows the arrow purely via largeIcon).
 */
object ArrowDetector {

    fun detect(title: String, text: String, icon: Bitmap?): ArrowType {
        detectFromText("$title $text")?.let { return it }
        if (icon != null) return detectFromBitmap(icon)
        return ArrowType.STRAIGHT
    }

    fun isUrgentDistance(distanceAscii: String): Boolean {
        val s = distanceAscii.lowercase().trim()
        if (s.contains("km") || s.contains("mi")) return false
        val digits = Regex("(\\d+)").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: return false
        return (s.endsWith("m") || s.contains(" m") || s.contains("ft")) && digits <= 100
    }

    fun detectFromText(raw: String): ArrowType? {
        val s = VietnameseAscii.clean(raw, 160).lowercase()
        return when {
            s.contains("quay dau") || s.contains("u-turn") || s.contains("make a u") -> {
                if (s.contains("phai") || s.contains("right")) ArrowType.UTURN_RIGHT else ArrowType.UTURN_LEFT
            }
            s.contains("vong xuyen") || s.contains("bung binh") || s.contains("roundabout") || s.contains("rotary") -> ArrowType.ROUNDABOUT
            s.contains("da den") || s.contains("diem den") || s.contains("arrive") || s.contains("destination") -> ArrowType.ARRIVE
            s.contains("ngoat trai") || s.contains("re gap trai") || s.contains("sharp left") -> ArrowType.SHARP_LEFT
            s.contains("ngoat phai") || s.contains("re gap phai") || s.contains("sharp right") -> ArrowType.SHARP_RIGHT
            s.contains("chech trai") || s.contains("di ve ben trai") || s.contains("slight left") || s.contains("keep left") || s.contains("bear left") -> ArrowType.SLIGHT_LEFT
            s.contains("chech phai") || s.contains("di ve ben phai") || s.contains("slight right") || s.contains("keep right") || s.contains("bear right") -> ArrowType.SLIGHT_RIGHT
            s.contains("re trai") || s.contains("turn left") || s.contains("ben trai") -> ArrowType.LEFT
            s.contains("re phai") || s.contains("turn right") || s.contains("ben phai") -> ArrowType.RIGHT
            s.contains("di thang") || s.contains("tiep tuc") || s.contains("head ") || s.contains("continue") || s.contains("straight") -> ArrowType.STRAIGHT
            else -> null
        }
    }

    /**
     * Classifies Google Maps white-on-transparent/dark turn arrow bitmap by analyzing foreground
     * pixel distribution across quadrants and stem/head symmetry.
     */
    private fun detectFromBitmap(src: Bitmap): ArrowType {
        val bmp = if (src.width > 48 || src.height > 48) {
            Bitmap.createScaledBitmap(src, 32, 32, true)
        } else src
        val w = bmp.width
        val h = bmp.height
        if (w < 8 || h < 8) return ArrowType.STRAIGHT

        var total = 0
        var sumX = 0.0
        var topLeft = 0; var topRight = 0
        var botLeft = 0; var botRight = 0
        var topBand = 0; var midBand = 0; var botBand = 0
        var leftEdge = 0; var rightEdge = 0; var centerHole = 0

        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = bmp.getPixel(x, y)
                val a = Color.alpha(p)
                val lum = (Color.red(p) * 3 + Color.green(p) * 6 + Color.blue(p)) / 10
                val fg = a > 120 && lum > 160
                if (fg) {
                    total++
                    sumX += (x.toDouble() / (w - 1)) - 0.5
                    if (y < h / 2) {
                        if (x < w / 2) topLeft++ else topRight++
                    } else {
                        if (x < w / 2) botLeft++ else botRight++
                    }
                    when {
                        y < h / 3 -> topBand++
                        y < 2 * h / 3 -> midBand++
                        else -> botBand++
                    }
                    if (x < w / 4) leftEdge++
                    if (x >= 3 * w / 4) rightEdge++
                } else if (x in (w * 3 / 8)..(w * 5 / 8) && y in (h * 3 / 8)..(h * 5 / 8)) {
                    centerHole++
                }
            }
        }
        if (total < 12) return ArrowType.STRAIGHT

        val meanX = sumX / total
        val topBias = (topRight - topLeft).toDouble() / (topLeft + topRight + 1)
        val botBias = (botRight - botLeft).toDouble() / (botLeft + botRight + 1)
        val edgeDiff = (rightEdge - leftEdge).toDouble() / total
        val centerArea = (w / 4 + 1) * (h / 4 + 1)

        // Roundabout: hollow center + balanced left/right
        if (centerHole > centerArea * 0.7 && abs(meanX) < 0.08 && midBand > topBand) {
            return ArrowType.ROUNDABOUT
        }
        // U-turn: heavy bottom presence on both sides with top arch
        if (botLeft > total * 0.18 && botRight > total * 0.18 && topBand > total * 0.20) {
            return if (botBias < 0) ArrowType.UTURN_LEFT else ArrowType.UTURN_RIGHT
        }
        // Strong lateral turn (head sticks far to one edge)
        if (edgeDiff < -0.14 || topBias < -0.28) {
            return if (botLeft > topLeft * 0.9 && leftEdge > 0) ArrowType.SHARP_LEFT else ArrowType.LEFT
        }
        if (edgeDiff > 0.14 || topBias > 0.28) {
            return if (botRight > topRight * 0.9 && rightEdge > 0) ArrowType.SHARP_RIGHT else ArrowType.RIGHT
        }
        // Slight turn
        if (topBias < -0.12) return ArrowType.SLIGHT_LEFT
        if (topBias > 0.12) return ArrowType.SLIGHT_RIGHT
        return ArrowType.STRAIGHT
    }
}
