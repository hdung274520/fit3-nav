package com.fit3nav.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.PI

/** route.json is a real Valhalla answer: Lê Lợi -> Nguyễn Văn Cừ, with a U-turn on the same street at the start. */
class RouteTest {
    private fun route() = Route.parse(javaClass.getResource("/route.json")!!.readText(), "Nhà")

    private fun lat(y: Double) = RoadTile.latOf(y)
    private fun lon(x: Double) = x / 16384 * 360 - 180

    /** Rides the whole route in 8 m steps: position (tile units) and heading. */
    private fun ride(r: Route, each: (x: Double, y: Double, heading: Double) -> Unit) {
        val m = 1 / MapBlock.tileMeters(lat(r.pts[1]))
        for (i in 0..r.pts.size - 4 step 2) {
            val dx = r.pts[i + 2] - r.pts[i]
            val dy = r.pts[i + 3] - r.pts[i + 1]
            val n = (hypot(dx, dy) / (8 * m)).toInt() + 1
            for (k in 0 until n) each(r.pts[i] + dx * k / n, r.pts[i + 1] + dy * k / n, atan2(dx, -dy) * 180 / PI)
        }
        each(r.pts[r.pts.size - 2], r.pts[r.pts.size - 1], 0.0)
    }

    @Test fun parsesInstructions() {
        val r = route()
        assertEquals(3171.0, r.length, 30.0)
        val nav = r.nav(1, false)
        assertEquals(ArrowType.UTURN_LEFT, nav.arrow)
        assertEquals("120 m", nav.distance)
        assertEquals("Rẽ trái hình chữ U để tiếp tục đi trên Lê Lợi", nav.road.take(45))
        assertEquals("10 phút - 3.2 km", nav.eta)
    }

    @Test fun everyTurnIsAnnouncedInOrderDespiteGpsNoise() {
        for (seed in 1L..20L) rideWithNoise(Random(seed))
    }

    private fun rideWithNoise(noise: Random) {
        val r = route()
        val m = 1 / MapBlock.tileMeters(10.77)
        val arrows = mutableListOf<ArrowType>()
        var last: Route.Step? = null
        ride(r) { x, y, heading ->
            val off = r.follow(lat(y + noise.nextGaussian() * 5 * m), lon(x + noise.nextGaussian() * 5 * m), (heading + noise.nextGaussian() * 15).toFloat())
            assertTrue(off < Route.OFF_ROUTE_M)
            if (r.next !== last) arrows += r.next.arrow
            last = r.next
        }
        assertEquals(
            listOf(
                ArrowType.UTURN_LEFT, ArrowType.SLIGHT_LEFT, ArrowType.SLIGHT_RIGHT, ArrowType.RIGHT, ArrowType.LEFT, ArrowType.SLIGHT_LEFT,
                ArrowType.ROUNDABOUT, ArrowType.ROUNDABOUT, ArrowType.RIGHT, ArrowType.SLIGHT_LEFT, ArrowType.ARRIVE
            ),
            arrows
        )
        assertTrue(r.arrived)
    }

    @Test fun leavingTheRouteDoesNotMoveProgress() {
        val r = route()
        r.follow(lat(r.pts[1]), lon(r.pts[0]), null)
        assertTrue(r.follow(10.7800, 106.7100, null) > 500)
        assertEquals(0.0, r.along, 1.0)
    }

    @Test fun distances() {
        assertEquals(listOf("10 m", "90 m", "300 m", "950 m", "1.0 km", "12.3 km"), listOf(2.0, 87.0, 296.0, 960.0, 985.0, 12345.0).map(Route::meters))
    }

    @Test fun readsGoogleMapsLinks() {
        val desktop = "https://www.google.com/maps/place/Tonkin+Specialty+Coffee/@10.774197,106.6986582,17.34z/data=!4m6!3m5!1s0x31:0xd1!8m2!3d10.7743893!4d106.6978901!16s"
        Places.fromUrl(desktop)!!.let { assertEquals("Tonkin Specialty Coffee", it.name); assertEquals(10.7743893, it.lat, 0.0); assertEquals(106.6978901, it.lon, 0.0) }
        assertEquals(106.7, Places.fromUrl("https://www.google.com/maps?q=10.77,106.7&entry=gps")!!.lon, 0.0)
        val phone = "https://www.google.com/maps?q=B%C3%A1nh+M%C3%AC+Huynh+Hoa,+26+%C4%90.+L%C3%AA+Th%E1%BB%8B+Ri%C3%AAng,+Qu%E1%BA%ADn+1,+H%E1%BB%93+Ch%C3%AD+Minh,+Vietnam&ftid=0x3"
        assertNull(Places.fromUrl(phone))
        assertEquals(
            listOf("Bánh Mì Huynh Hoa, 26 Lê Thị Riêng, Quận 1, Hồ Chí Minh", "Bánh Mì Huynh Hoa, Hồ Chí Minh", "26 Lê Thị Riêng, Hồ Chí Minh"),
            Places.queries(Places.nameInUrl(phone)!!)
        )
        assertEquals(listOf("Chợ Bến Thành"), Places.queries("Chợ Bến Thành"))
    }

    /** Not a check: asks the live services and writes files for tools/sim_watch.py when FIT3_SIM_OUT is set. */
    @Test fun writeSimulatorFiles() {
        val out = System.getenv("FIT3_SIM_OUT")
        assumeTrue(out != null)
        val near = 10.7724 to 106.6993
        for (q in listOf(
            "https://maps.app.goo.gl/99JvMH5TuWAE1AiN9", "Bánh Mì Huynh Hoa\nhttps://maps.app.goo.gl/aZU5R7usxhNDjTod9", "Landmark 81",
            "Bệnh viện Chợ Rẫy, 201B Nguyễn Chí Thanh, Phường 12, Quận 5, Hồ Chí Minh", "10.7626, 106.6822"
        )) {
            println("find: ${q.replace("\n", " ")} -> ${Places.find(q, near).take(2).map { "${it.name} | ${it.address.take(60)} | ${it.lat},${it.lon}" }}")
            Thread.sleep(1100)
        }
        val live = Route.fetch(10.7724, 106.6993, 40f, Place("Landmark 81", "", 10.7950, 106.7219))
        println("find: live route ${live.length.toInt()} m, ${live.nav(1, false)}")

        val template = Regex("https://[^\"]*\\.pbf").find(String(Http.bytes("https://tiles.openfreemap.org/planet")))!!.value
        val tiles = HashMap<Pair<Int, Int>, List<Road>>()
        val r = route()
        val want = mutableMapOf("uturn" to 40.0, "turn" to 780.0, "round" to 1600.0, "last" to 2450.0)
        ride(r) { x, y, heading ->
            r.follow(lat(y), lon(x), heading.toFloat())
            val (name, _) = want.entries.firstOrNull { r.along >= it.value } ?: return@ride
            want -= name
            val tx = floor(x).toInt()
            val ty = floor(y).toInt()
            val roads = (tx - 1..tx + 1).flatMap { a -> (ty - 1..ty + 1).flatMap { b -> tiles.getOrPut(a to b) {
                RoadTile.parse(Http.bytes(template.replace("{z}/{x}/{y}", "14/$a/$b")), a, b)
            } } }
            val block = MapBlock.build(roads + r.ahead(), lat(y), lon(x), heading.toFloat(), true)
            println("find: $name.dat ${block.size} B")
            File(out, "$name.dat").writeBytes(NavPacketCodec.encodePacket(r.nav(77, true), block))
        }
    }
}
