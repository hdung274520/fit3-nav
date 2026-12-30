package com.fit3nav.bridge

import org.junit.Assert.assertEquals
import org.junit.Test

/** maps_icons.txt: icons from real Google Maps notifications, 126x126, one bit per solid pixel, as hex. */
class ArrowDetectorTest {
    private val mirror = mapOf(
        ArrowType.LEFT to ArrowType.RIGHT, ArrowType.RIGHT to ArrowType.LEFT,
        ArrowType.SLIGHT_LEFT to ArrowType.SLIGHT_RIGHT, ArrowType.SHARP_LEFT to ArrowType.SHARP_RIGHT,
        ArrowType.UTURN_LEFT to ArrowType.UTURN_RIGHT, ArrowType.STRAIGHT to ArrowType.STRAIGHT
    )

    @Test
    fun readsRealMapsIconsAndTheirMirrorImages() {
        javaClass.getResource("/maps_icons.txt")!!.readText().lines().filter { it.isNotBlank() }.forEach { line ->
            val (name, hex) = line.split(' ')
            val want = ArrowType.valueOf(name)
            val on = { x: Int, y: Int -> (y * 126 + x).let { hex[it / 4].digitToInt(16) shr (3 - it % 4) and 1 == 1 } }
            assertEquals(want, ArrowDetector.detectFromPixels(126, 126, on))
            assertEquals(mirror[want], ArrowDetector.detectFromPixels(126, 126) { x, y -> on(125 - x, y) })
        }
    }

    @Test
    fun iconWithoutArrowheadIsNotATurn() {
        assertEquals(ArrowType.STRAIGHT, ArrowDetector.detectFromPixels(126, 126) { _, _ -> false })
        assertEquals(ArrowType.STRAIGHT, ArrowDetector.detectFromPixels(126, 126) { _, _ -> true })
        assertEquals(ArrowType.STRAIGHT, ArrowDetector.detectFromPixels(126, 126) { x, y -> (x - 63) * (x - 63) + (y - 63) * (y - 63) < 1600 })
    }
}
