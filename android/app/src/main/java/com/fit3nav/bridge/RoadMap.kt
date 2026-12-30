package com.fit3nav.bridge

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.tan

/** One polyline in zoom-14 tile units (x0, y0, x1, y1, ...). cls is 0 for name-only geometry, 4 for the route. */
class Road(val cls: Int, val name: String, val pts: DoubleArray)

/** Reads the road layers of an OpenMapTiles vector tile (https://openmaptiles.org/schema/). */
object RoadTile {
    const val ZOOM = 14

    fun tileX(lon: Double) = (lon + 180) / 360 * (1 shl ZOOM)
    fun tileY(lat: Double) = (1 - asinh(tan(lat * PI / 180)) / PI) / 2 * (1 shl ZOOM)

    fun latOf(tileY: Double) = atan(sinh(PI * (1 - 2 * tileY / (1 shl ZOOM)))) * 180 / PI

    fun parse(tile: ByteArray, tx: Int, ty: Int): List<Road> {
        val out = mutableListOf<Road>()
        Pbf(tile).fields { tag, p ->
            if (tag == 3) layer(p.message(), tx, ty, out) else p.skip()
        }
        return out
    }

    private fun layer(layer: Pbf, tx: Int, ty: Int, out: MutableList<Road>) {
        var name = ""
        var extent = 4096
        val features = mutableListOf<Pbf>()
        val keys = mutableListOf<String>()
        val values = mutableListOf<String>()
        layer.fields { tag, p ->
            when (tag) {
                1 -> name = p.string()
                2 -> features += p.message()
                3 -> keys += p.string()
                4 -> {
                    var s = ""
                    p.message().fields { t, v -> if (t == 1) s = v.string() else v.skip() }
                    values += s
                }
                5 -> extent = p.varint().toInt()
                else -> p.skip()
            }
        }
        if (name != "transportation" && name != "transportation_name") return
        for (f in features) {
            var type = 0
            var geom: Pbf? = null
            val attrs = HashMap<String, String>()
            f.fields { tag, p ->
                when (tag) {
                    2 -> p.message().let { while (it.more()) attrs[keys[it.varint().toInt()]] = values[it.varint().toInt()] }
                    3 -> type = p.varint().toInt()
                    4 -> geom = p.message()
                    else -> p.skip()
                }
            }
            val g = geom
            if (type != 2 || g == null) continue
            val cls = when (attrs["class"]) {
                "motorway", "trunk", "primary" -> 3
                "secondary", "tertiary" -> 2
                "minor", "service", "track" -> 1
                else -> continue
            }
            val label = attrs["name"].orEmpty()
            val named = name == "transportation_name"
            if (named && label.isEmpty()) continue
            lines(g) { pts ->
                for (i in pts.indices) pts[i] = pts[i] / extent + if (i % 2 == 0) tx else ty
                out += Road(if (named) 0 else cls, label, pts)
            }
        }
    }

    private fun lines(g: Pbf, emit: (DoubleArray) -> Unit) {
        var x = 0
        var y = 0
        var cur = mutableListOf<Double>()
        while (g.more()) {
            val cmd = g.varint().toInt()
            if (cmd and 7 == 7) continue
            repeat(cmd shr 3) {
                if (cmd and 7 == 1) {
                    if (cur.size >= 4) emit(cur.toDoubleArray())
                    cur = mutableListOf()
                }
                x += g.zigzag()
                y += g.zigzag()
                cur += x.toDouble()
                cur += y.toDouble()
            }
        }
        if (cur.size >= 4) emit(cur.toDoubleArray())
    }

    /** Minimal protobuf reader over a slice of the tile. */
    private class Pbf(val b: ByteArray, var pos: Int = 0, val end: Int = b.size) {
        private var wire = 0
        fun more() = pos < end
        fun varint(): Long {
            var v = 0L
            var shift = 0
            while (true) {
                val c = b[pos++].toInt()
                v = v or ((c and 0x7f).toLong() shl shift)
                if (c >= 0) return v
                shift += 7
            }
        }
        fun zigzag(): Int = varint().toInt().let { (it ushr 1) xor -(it and 1) }
        fun message(): Pbf {
            val n = varint().toInt()
            require(n >= 0 && n <= end - pos) { "damaged tile" }
            return Pbf(b, pos, pos + n).also { pos += n }
        }
        fun string(): String = message().let { String(b, it.pos, it.end - it.pos, Charsets.UTF_8) }
        fun skip() {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> message()
                5 -> pos += 4
                else -> error("damaged tile")
            }
        }
        fun fields(read: (Int, Pbf) -> Unit) {
            while (more()) {
                val k = varint().toInt()
                wire = k and 7
                read(k ushr 3, this)
            }
        }
    }
}

/** Builds the map block of watch/nav_map.h: roads rotated heading-up, clipped and packed into < 1.8 KB. */
object MapBlock {
    const val MAGIC = 0x3150414D // "MAP1"
    const val W = 256
    const val H = 240
    const val POS_X = 128
    const val POS_Y = 168
    const val M_PER_PX = 3.0 // the watch can show the middle at 2x
    const val HEADER = 12
    const val BODY_MAX = 1780

    /** Metres of a zoom-14 tile side at this latitude. */
    fun tileMeters(lat: Double) = 40_075_016.686 * cos(lat * PI / 180) / (1 shl RoadTile.ZOOM)

    fun build(roads: List<Road>, lat: Double, lon: Double, bearing: Float, near: Boolean, instruction: String = ""): ByteArray {
        val k = tileMeters(lat) / M_PER_PX
        val cx = RoadTile.tileX(lon)
        val cy = RoadTile.tileY(lat)
        val c = cos(bearing * PI / 180)
        val s = sin(bearing * PI / 180)
        val body = ByteBuffer.allocate(BODY_MAX)

        val next = if (instruction.isEmpty()) null else nextRoad(roads, instruction)
        val runs = mutableListOf<Pair<Int, List<Int>>>()
        for (r in roads) {
            val cls = if (r.cls == 0 && r.name == next) 4 else r.cls
            if (cls == 0) continue
            val xy = DoubleArray(r.pts.size)
            for (i in r.pts.indices step 2) {
                val dx = (r.pts[i] - cx) * k
                val dy = (r.pts[i + 1] - cy) * k
                xy[i] = POS_X + dx * c + dy * s
                xy[i + 1] = POS_Y - dx * s + dy * c
            }
            clip(xy) { runs += cls to it.toList() }
        }
        // Most important first, then nearest: whatever does not fit is a side street far away.
        fun distance(run: List<Int>) = run.chunked(2).minOf { (x, y) -> hypot((x - POS_X).toDouble(), (y - POS_Y).toDouble()) }
        for ((cls, run) in runs.sortedWith(compareBy({ -it.first }, { distance(it.second) }))) {
            if (body.remaining() < 2 + run.size) continue
            body.put(cls.toByte()).put((run.size / 2).toByte())
            run.forEach { body.put(it.toByte()) }
        }

        val len = body.position()
        val crc = CRC32().apply { update(body.array(), 0, len) }.value.toInt()
        return ByteBuffer.allocate(HEADER + len).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(MAGIC).putShort(len.toShort()).putShort(if (near) 1 else 0).putInt(crc)
            .put(body.array(), 0, len).array()
    }

    fun isNear(block: ByteArray) = block[6].toInt() == 1

    /** Calls draw(cls, points) for each polyline of a block; points are x, y pairs in map pixels. */
    fun forEachLine(block: ByteArray, draw: (Int, IntArray) -> Unit) {
        var i = HEADER
        while (i < block.size) {
            val n = block[i + 1].toInt() and 0xff
            draw(block[i].toInt(), IntArray(2 * n) { block[i + 2 + it].toInt() and 0xff })
            i += 2 + 2 * n
        }
    }

    /** Name of the street within 25 m of the position, or "". */
    fun currentStreet(roads: List<Road>, lat: Double, lon: Double): String {
        val k = tileMeters(lat)
        val cx = RoadTile.tileX(lon)
        val cy = RoadTile.tileY(lat)
        var best = 25.0
        var name = ""
        for (r in roads) if (r.name.isNotEmpty()) for (i in 0..r.pts.size - 4 step 2) {
            val ax = (r.pts[i] - cx) * k
            val ay = (r.pts[i + 1] - cy) * k
            val dx = (r.pts[i + 2] - cx) * k - ax
            val dy = (r.pts[i + 3] - cy) * k - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val d = hypot(ax + t * dx, ay + t * dy)
            if (d < best) { best = d; name = r.name }
        }
        return name
    }

    /** The longest street name in a Google Maps instruction: Google does not share its route, only this. */
    private fun nextRoad(roads: List<Road>, instruction: String): String? {
        val text = " ${words(instruction)} "
        return roads.map { it.name }.distinct()
            .filter { val w = words(it); w.length >= 3 && text.contains(" $w ") }
            .maxByOrNull { it.length }
    }

    private fun words(s: String) = VietnameseAscii.cleanUtf8(s, 200).lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().removePrefix("đường ").removePrefix("phố ")

    /** Cuts a polyline to the map area and thins points closer than 2 px. */
    private fun clip(p: DoubleArray, emit: (List<Int>) -> Unit) {
        val run = mutableListOf<Int>()
        fun flush() {
            if (run.size >= 4) emit(run)
            run.clear()
        }
        for (i in 0..p.size - 4 step 2) {
            val dx = p[i + 2] - p[i]
            val dy = p[i + 3] - p[i + 1]
            var t0 = 0.0
            var t1 = 1.0
            for ((d, q) in arrayOf(-dx to p[i], dx to W - 1 - p[i], -dy to p[i + 1], dy to H - 1 - p[i + 1])) {
                if (d == 0.0) { if (q < 0) t1 = -1.0 }
                else if (d < 0) t0 = maxOf(t0, q / d)
                else t1 = minOf(t1, q / d)
            }
            if (t0 > t1) { flush(); continue }
            if (t0 > 0) flush()
            if (run.isEmpty()) { run += (p[i] + t0 * dx).roundToInt(); run += (p[i + 1] + t0 * dy).roundToInt() }
            val x = (p[i] + t1 * dx).roundToInt()
            val y = (p[i + 1] + t1 * dy).roundToInt()
            val last = t1 < 1 || i == p.size - 4
            val far = hypot((x - run[run.size - 2]).toDouble(), (y - run[run.size - 1]).toDouble())
            if (far >= 2 || (last && far > 0)) { run += x; run += y }
            if (last) flush()
            else if (run.size == 510) { flush(); run += x; run += y }
        }
    }
}
