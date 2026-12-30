package com.fit3nav.bridge

import org.json.JSONArray
import java.net.URLDecoder
import java.net.URLEncoder

class Place(val name: String, val address: String, val lat: Double, val lon: Double)

/** Turns what the user typed, or shared from Google Maps, into destinations. Does network I/O. */
object Places {
    private const val NUM = "(-?\\d{1,3}\\.\\d+)"
    private val MAPS_LINK = Regex("https://(maps\\.app\\.goo\\.gl|goo\\.gl/maps|maps\\.google\\.com|(www\\.)?google\\.com(\\.vn)?/maps)[/?]\\S+")
    private val COUNTRY = Regex("(?i)vi[eệ]t ?nam")

    fun find(input: String, near: Pair<Double, Double>?): List<Place> {
        val text = input.trim()
        point(text)?.let { return listOf(it) }
        val link = MAPS_LINK.find(text)?.value ?: return search(text, near)
        val url = Http.open(link) { it.responseCode; it.url.toString() }
        fromUrl(url)?.let { return listOf(it) }
        return search(nameInUrl(url) ?: text.replace(link, " ").trim(), near)
    }

    /** "10.7726, 106.6980" */
    private fun point(s: String) = Regex("$NUM\\s*,\\s*$NUM").matchEntire(s)?.let { place("Vị trí đã chọn", it) }

    /** The exact place, if the link has it. "@lat,lon" is only the middle of the sender's screen, so it is not used. */
    fun fromUrl(url: String): Place? {
        val u = decode(url)
        val m = Regex("!3d$NUM!4d$NUM").findAll(u).lastOrNull()
            ?: Regex("[?&](?:q|query|ll|destination)=(?:loc:)?$NUM,\\s*$NUM").find(u)
        return m?.let { place(nameInUrl(url) ?: "Vị trí được chia sẻ", it) }
    }

    fun nameInUrl(url: String): String? =
        (Regex("/maps/place/([^/@?]+)").find(url) ?: Regex("[?&](?:q|query)=([^&]+)").find(url))
            ?.let { decode(it.groupValues[1]).trim() }?.ifEmpty { null }

    private fun place(name: String, m: MatchResult): Place? {
        val (lat, lon) = m.destructured
        return Place(name, "$lat, $lon", lat.toDouble(), lon.toDouble()).takeIf { it.lat in -85.0..85.0 && it.lon in -180.0..180.0 }
    }

    private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    /** OSM rarely knows a full "name, number, ward, city" line, so shorter forms are tried after it. */
    fun queries(text: String): List<String> {
        val parts = text.split(",", "\n")
            .map { it.replace(Regex("^\\s*(Đ|P|Q)\\.\\s*|\\b\\d{5,6}\\b"), "").replace(Regex("(\\d)\\s+Đ\\.\\s*"), "$1 ").trim() }
            .filter { it.isNotEmpty() && !COUNTRY.matches(it) }
        if (parts.size < 3) return listOf(parts.joinToString(", ")).filter { it.isNotEmpty() }
        return listOf(parts.joinToString(", "), "${parts[0]}, ${parts.last()}", "${parts[1]}, ${parts.last()}")
    }

    /** shortcut: Vietnam only, drop countrycodes to navigate elsewhere. */
    private fun search(text: String, near: Pair<Double, Double>?): List<Place> {
        val box = near?.let { (la, lo) -> "&viewbox=${lo - 0.5},${la + 0.5},${lo + 0.5},${la - 0.5}" }.orEmpty()
        queries(text).forEachIndexed { i, q ->
            if (i > 0) Thread.sleep(1100) // Nominatim allows one request per second
            val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=6&countrycodes=vn&accept-language=vi$box&q="
            val found = JSONArray(String(Http.bytes(url + URLEncoder.encode(q, "UTF-8"))))
            if (found.length() > 0) return (0 until found.length()).map { k ->
                val o = found.getJSONObject(k)
                val full = o.getString("display_name")
                val name = o.optString("name").ifEmpty { full.split(", ").take(2).joinToString(" ") }
                Place(name, full.removePrefix("$name, ").removeSuffix(", Việt Nam"), o.getDouble("lat"), o.getDouble("lon"))
            }
        }
        return emptyList()
    }
}
