package com.fit3nav.bridge

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Hybrid Google Maps maneuver detector:
 *   1. Vietnamese & English text keywords (highest precision when present).
 *   2. Direction of the arrowhead in Notification.getLargeIcon(): Maps usually puts only the street
 *      name in the text.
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

    private fun detectFromBitmap(src: Bitmap): ArrowType {
        val bmp = if (src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) else src
        val w = bmp.width
        val px = IntArray(w * bmp.height).also { bmp.getPixels(it, 0, w, 0, 0, w, bmp.height) }
        return detectFromPixels(w, bmp.height) { x, y -> px[y * w + x] ushr 24 > 200 }
    }

    /**
     * Finds which of 8 ways the arrowhead points: a tip with a shaft straight behind it, a barb 45 degrees
     * either side and gaps between. Roads not taken are translucent in Maps icons, so only solid pixels count.
     * No arrowhead gives STRAIGHT, never a guessed turn.
     */
    internal fun detectFromPixels(w: Int, h: Int, solid: (Int, Int) -> Boolean): ArrowType {
        val pts = (0 until w * h).map { it % w to it / w }.filter { (x, y) -> solid(x, y) }
        if (pts.isEmpty()) return ArrowType.STRAIGHT

        fun score(turn: Int, tip: Pair<Int, Int>): Double {
            val a = turn * PI / 4
            // Share of solid pixels on a line running back from the tip, `off` away from the shaft.
            fun fill(off: Double, from: Double, to: Double): Double = (0..10).count {
                val r = w * (from + (to - from) * it / 10)
                val x = (tip.first - w * 0.07 * sin(a) - r * sin(a + off)).roundToInt()
                val y = (tip.second + w * 0.07 * cos(a) + r * cos(a + off)).roundToInt()
                x in 0 until w && y in 0 until h && solid(x, y)
            } / 11.0
            val drawn = listOf(0.0, PI / 4, -PI / 4).minOf { fill(it, 0.0, 0.22) }
            return drawn - maxOf(fill(PI / 8, 0.2, 0.24), fill(-PI / 8, 0.2, 0.24))
        }

        // In a U-turn the stem ends lower than the tip, so every outline pixel is a candidate, not only the extreme one.
        val (best, turn, tipX) = (0..7).flatMap { t ->
            val dx = (w * 0.03 * sin(t * PI / 4)).roundToInt()
            val dy = (-w * 0.03 * cos(t * PI / 4)).roundToInt()
            pts.filter { (x, y) -> x + dx !in 0 until w || y + dy !in 0 until h || !solid(x + dx, y + dy) }
                .map { Triple(score(t, it), t, it.first) }
        }.maxBy { it.first }
        if (best < 0.6) return ArrowType.STRAIGHT
        return when (turn) {
            1 -> ArrowType.SLIGHT_RIGHT
            2 -> ArrowType.RIGHT
            3 -> ArrowType.SHARP_RIGHT
            4 -> if (tipX < pts.map { it.first }.average()) ArrowType.UTURN_LEFT else ArrowType.UTURN_RIGHT
            5 -> ArrowType.SHARP_LEFT
            6 -> ArrowType.LEFT
            7 -> ArrowType.SLIGHT_LEFT
            else -> ArrowType.STRAIGHT
        }
    }
}
