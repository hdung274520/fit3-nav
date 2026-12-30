package com.fit3nav.bridge

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class RoadMapTest {
    private val lat = 10.7727
    private val lon = 106.6980
    private val x = RoadTile.tileX(lon)
    private val y = RoadTile.tileY(lat)
    private val m = 1 / MapBlock.tileMeters(lat) // one metre in tile units

    private fun road(cls: Int, name: String, vararg metres: Double) =
        Road(cls, name, DoubleArray(metres.size) { (if (it % 2 == 0) x else y) + metres[it] * m })

    private fun lines(block: ByteArray) =
        mutableListOf<Pair<Int, List<Int>>>().also { l -> MapBlock.forEachLine(block) { c, p -> l += c to p.toList() } }

    @Test fun headingIsUpAndRoadsAreClipped() {
        // Riding east on a street that runs far beyond the map in both directions.
        val east = road(2, "", -5000.0, 0.0, 5000.0, 0.0)
        assertEquals(listOf(2 to listOf(128, 239, 128, 0)), lines(MapBlock.build(listOf(east), lat, lon, 90f, true)))
        val far = road(2, "", 1800.0, 1800.0, 1900.0, 1800.0)
        assertEquals(MapBlock.HEADER, MapBlock.build(listOf(far), lat, lon, 0f, true).size)
    }

    @Test fun routeIsDrawnFirstAndStreetIsNamed() {
        val roads = listOf(road(3, "", -50.0, -60.0, 50.0, -60.0), road(0, "Lê Lợi", 0.0, 50.0, 0.0, -50.0), road(4, "", 0.0, 0.0, 0.0, -50.0))
        assertEquals(listOf(4, 3), lines(MapBlock.build(roads, lat, lon, 0f, true)).map { it.first })
        assertEquals("Lê Lợi", MapBlock.currentStreet(roads, lat, lon))
    }

    @Test fun googleMapsStreetIsHighlightedByWholeName() {
        val roads = listOf(
            road(0, "Lê Lợi", -50.0, -60.0, 50.0, -60.0),
            road(0, "Lê", -50.0, -90.0, 50.0, -90.0),
            road(0, "Đường Nguyễn Trãi", 0.0, 60.0, 0.0, -60.0)
        )
        fun next(s: String) = lines(MapBlock.build(roads, lat, lon, 0f, true, s)).map { it.second[1] }
        assertEquals(listOf(148), next("Rẽ phải vào Lê Lợi"))
        assertEquals(listOf(188), next("Rẽ trái vào Đ. Nguyễn Trãi"))
        assertEquals(emptyList<Int>(), next("Rẽ trái vào Lê Lợi2"))
        assertEquals(emptyList<Int>(), next(""))
    }

    @Test fun denseMapStaysWithinBudgetAndKeepsMainRoads() {
        fun ring(cls: Int, r: Double) = road(cls, "", *DoubleArray(80) { if (it % 2 == 0) r * cos(it / 12.0) else r * sin(it / 12.0) })
        val roads = (1..90).map { ring(1, 330.0 - 3 * it) } + ring(3, 180.0)
        val block = MapBlock.build(roads, lat, lon, 30f, true)
        assertTrue(block.size <= MapBlock.HEADER + MapBlock.BODY_MAX)
        assertEquals(listOf(3, 1), lines(block).map { it.first }.distinct())
        // the nearest side street (60 m = 20 px) is kept, the farthest (327 m = 109 px) is not
        val radii = lines(block).filter { it.first == 1 }.map { (_, p) -> hypot(p[0] - 128.0, p[1] - 168.0) }
        assertEquals(20.0, radii.first(), 1.0)
        assertTrue(radii.last() < 100)
        val nav = NavData(7, ArrowType.LEFT, "150 m", "Lê Lợi", "8 phút")
        val file = NavPacketCodec.encodePacket(nav, block)
        assertEquals(128 + block.size, file.size)
        assertEquals(block.size, (file[10].toInt() and 0xff) or ((file[11].toInt() and 0xff) shl 8))
    }

    @Test fun parsesVectorTile() {
        fun len(tag: Int, vararg parts: ByteArray) = ByteArrayOutputStream().apply {
            val n = parts.sumOf { it.size }
            write(tag shl 3 or 2); write(n); parts.forEach { write(it) }
        }.toByteArray()
        fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
        // MoveTo(2,2) LineTo(+8,0)(0,-4), class=primary
        val feature = len(2, len(2, b(0, 0)), b(0x18, 2), len(4, b(9, 4, 4, 18, 16, 0, 0, 7)))
        val tile = len(3, len(1, "transportation".toByteArray()), feature, len(3, "class".toByteArray()),
            len(4, len(1, "primary".toByteArray())), b(0x28, 16))
        val r = RoadTile.parse(tile, 100, 200).single()
        assertEquals(3, r.cls)
        assertArrayEquals(doubleArrayOf(100.125, 200.125, 100.625, 200.125, 100.625, 199.875), r.pts, 1e-9)
    }

    @Test fun unsentVibrationSurvivesMapUpdate() {
        val turn = NavData(1, ArrowType.LEFT, "80 m", "", "", vibrate = true)
        assertTrue(turn.copy(seq = 2, vibrate = false).replacing(turn).vibrate)
    }
}
