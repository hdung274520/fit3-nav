package com.fit3nav.bridge

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class HttpError(val code: Int, body: String) : IOException("HTTP $code $body")

object Http {
    /** GET, or POST when there is a body. The OpenStreetMap services ask apps to identify themselves. */
    fun <T> open(url: String, body: String? = null, read: (HttpURLConnection) -> T): T {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "Fit3NavBridge/2.2")
        return try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            if (c.responseCode >= 400) throw HttpError(c.responseCode, c.errorStream?.use { String(it.readBytes()).take(200) }.orEmpty())
            read(c)
        } finally {
            c.disconnect()
        }
    }

    fun bytes(url: String, body: String? = null): ByteArray = open(url, body) { c -> c.inputStream.use { it.readBytes() } }
}
