package com.fit3nav.bridge

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** A route and the rider's progress on it. Points are in zoom-14 tile units, like Road. */
class Route(val pts: DoubleArray, private val steps: List<Step>) {
    /** at: metres from the start of the route; secondsLeft: travel time from here to the destination. */
    class Step(val at: Double, val arrow: ArrowType, val text: String, val secondsLeft: Double)

    private val cum = distances(pts)
    val length get() = cum.last()
    var along = 0.0
        private set
    val arrived get() = length - along < 25
    val next: Step get() = steps.firstOrNull { it.at > along + 5 } ?: steps.last()
    val metresToNext get() = (next.at - along).coerceAtLeast(0.0)

    /** Moves along the route to the point nearest to the rider and returns how far away that point is, in metres. */
    fun follow(lat: Double, lon: Double, heading: Float?): Double {
        // Close to the last position first: a route may cross itself or come back on the same street after a U-turn.
        val near = nearest(lat, lon, heading, along - 15, along + 300)
        val hit = if (near.second <= OFF_ROUTE_M) near else nearest(lat, lon, heading, along - 15, length)
        if (hit.second <= OFF_ROUTE_M) along = maxOf(along, hit.first)
        return hit.second
    }

    private fun nearest(lat: Double, lon: Double, heading: Float?, from: Double, to: Double): Pair<Double, Double> {
        val k = MapBlock.tileMeters(lat)
        val cx = RoadTile.tileX(lon)
        val cy = RoadTile.tileY(lat)
        var best = 0.0 to Double.MAX_VALUE
        var bestScore = Double.MAX_VALUE
        for (i in 0 until cum.size - 1) {
            val len = cum[i + 1] - cum[i]
            if (len == 0.0 || cum[i + 1] < from || cum[i] > to) continue
            val ax = (pts[2 * i] - cx) * k
            val ay = (pts[2 * i + 1] - cy) * k
            val dx = (pts[2 * i + 2] - cx) * k - ax
            val dy = (pts[2 * i + 3] - cy) * k - ay
            val t = (-(ax * dx + ay * dy) / (dx * dx + dy * dy))
                .coerceIn(((from - cum[i]) / len).coerceIn(0.0, 1.0), ((to - cum[i]) / len).coerceIn(0.0, 1.0))
            val d = hypot(ax + t * dx, ay + t * dy)
            val at = cum[i] + t * len
            // The other direction of the same street can be just as near: prefer our heading, then the earlier part.
            val against = heading != null && dx * sin(heading * PI / 180) - dy * cos(heading * PI / 180) < 0
            val score = d + (at - along).coerceAtLeast(0.0) / 20 + if (against) 30 else 0
            if (score < bestScore) { bestScore = score; best = at to d }
        }
        return best
    }

    /** What is left of the route, for the map. */
    fun ahead(): Road {
        val i = (0 until cum.size - 1).last { cum[it] <= along }
        val len = cum[i + 1] - cum[i]
        val t = if (len == 0.0) 0.0 else ((along - cum[i]) / len).coerceIn(0.0, 1.0)
        val start = doubleArrayOf(
            pts[2 * i] + t * (pts[2 * i + 2] - pts[2 * i]),
            pts[2 * i + 1] + t * (pts[2 * i + 3] - pts[2 * i + 1])
        )
        return Road(4, "", start + pts.copyOfRange(2 * i + 2, pts.size))
    }

    fun nav(seq: Int, vibrate: Boolean): NavData {
        val n = next
        val i = steps.indexOf(n)
        val from = if (i > 0) steps[i - 1] else null
        val legStart = from?.at ?: 0.0
        val legSeconds = (from?.secondsLeft ?: startSeconds) - n.secondsLeft
        val seconds = n.secondsLeft + legSeconds * (metresToNext / (n.at - legStart).coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
        val minutes = (seconds / 60).roundToInt().coerceAtLeast(1)
        val time = if (minutes < 60) "$minutes phút" else "${minutes / 60}h${"%02d".format(minutes % 60)}"
        return NavData(
            seq, n.arrow, meters(metresToNext), VietnameseAscii.cleanUtf8(n.text, 63),
            VietnameseAscii.cleanUtf8("$time - ${meters(length - along)}", 23),
            vibrate = vibrate, urgent = metresToNext <= 100
        )
    }

    private var startSeconds = 0.0

    companion object {
        const val OFF_ROUTE_M = 40.0

        fun meters(m: Double): String {
            val r = if (m < 300) (m / 10).roundToInt() * 10 else (m / 50).roundToInt() * 50
            return if (r < 1000) "${r.coerceAtLeast(10)} m" else String.format(Locale.US, "%.1f km", m / 1000)
        }

        private fun distances(p: DoubleArray): DoubleArray {
            val k = MapBlock.tileMeters(RoadTile.latOf(p[1]))
            val out = DoubleArray(p.size / 2)
            for (i in 1 until out.size) out[i] = out[i - 1] + hypot(p[2 * i] - p[2 * i - 2], p[2 * i + 1] - p[2 * i - 1]) * k
            return out
        }

        /** shortcut: always routes for a scooter, add a choice (costing "auto") if someone drives a car. */
        fun fetch(lat: Double, lon: Double, heading: Float?, to: Place): Route {
            val from = JSONObject().put("lat", lat).put("lon", lon)
            if (heading != null) from.put("heading", heading.roundToInt() % 360)
            val body = JSONObject()
                .put("locations", JSONArray().put(from).put(JSONObject().put("lat", to.lat).put("lon", to.lon)))
                .put("costing", "motor_scooter")
                .put("language", "vi-VN")
            return parse(String(Http.bytes("https://valhalla1.openstreetmap.de/route", body.toString())), to.name)
        }

        fun parse(json: String, destination: String): Route {
            val leg = JSONObject(json).getJSONObject("trip").getJSONArray("legs").getJSONObject(0)
            val pts = decode(leg.getString("shape"))
            val cum = distances(pts)
            val ms = leg.getJSONArray("maneuvers")
            var left = 0.0
            val steps = mutableListOf<Step>()
            for (i in ms.length() - 1 downTo 0) {
                val m = ms.getJSONObject(i)
                left += m.getDouble("time")
                val arrow = arrow(m.getInt("type")) ?: continue
                val text = if (arrow == ArrowType.ARRIVE) destination else text(m)
                steps.add(0, Step(cum[m.getInt("begin_shape_index")], arrow, text, left))
            }
            return Route(pts, steps).apply { startSeconds = left }
        }

        /** OSM lists a street twice ("Lê Lai/Đường Lê Lai"): keep the first name. */
        private fun text(m: JSONObject): String {
            var s = m.getString("instruction").removeSuffix(".")
            for (key in listOf("begin_street_names", "street_names")) {
                val names = m.optJSONArray(key) ?: continue
                s = s.replace((0 until names.length()).joinToString("/") { names.getString(it) }, names.getString(0))
            }
            return s
        }

        /** Valhalla maneuver types; null = nothing to do for the rider (start, street changes its name). */
        private fun arrow(type: Int): ArrowType? = when (type) {
            0, 1, 2, 3, 7, 8 -> null
            4, 5, 6 -> ArrowType.ARRIVE
            9, 18, 20, 23, 37 -> ArrowType.SLIGHT_RIGHT
            10 -> ArrowType.RIGHT
            11 -> ArrowType.SHARP_RIGHT
            12 -> ArrowType.UTURN_RIGHT
            13 -> ArrowType.UTURN_LEFT
            14 -> ArrowType.SHARP_LEFT
            15 -> ArrowType.LEFT
            16, 19, 21, 24, 38 -> ArrowType.SLIGHT_LEFT
            26, 27 -> ArrowType.ROUNDABOUT
            else -> ArrowType.STRAIGHT
        }

        /** Encoded polyline with 6 decimals -> tile units. */
        private fun decode(s: String): DoubleArray {
            val out = mutableListOf<Double>()
            var pos = 0
            val v = intArrayOf(0, 0)
            while (pos < s.length) {
                for (axis in 0..1) {
                    var shift = 0
                    var n = 0
                    do {
                        val c = s[pos++].code - 63
                        n = n or ((c and 31) shl shift)
                        shift += 5
                    } while (c >= 32)
                    v[axis] += (n ushr 1) xor -(n and 1)
                }
                out += RoadTile.tileX(v[1] / 1e6)
                out += RoadTile.tileY(v[0] / 1e6)
            }
            require(out.size >= 4) { "tuyến đường rỗng" }
            return out.toDoubleArray()
        }
    }
}
