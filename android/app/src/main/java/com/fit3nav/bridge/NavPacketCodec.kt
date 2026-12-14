package com.fit3nav.bridge

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** Encodes NavData for both Transport A (RAM notice strings) and Transport B (128-byte /user/nav.dat). */
object NavPacketCodec {
    const val MAGIC = 0x3156414E // "NAV1"
    const val PACKET_SIZE = 128

    fun formatBridgeTitle(nav: NavData): String {
        val dist = VietnameseAscii.clean(nav.distance, 23).ifEmpty { if (nav.active) "--" else "DONE" }
        return "F3N:${nav.arrow.id}:${nav.flags}:${nav.seq}|$dist"
    }

    fun formatBridgeText(nav: NavData): String {
        val road = VietnameseAscii.clean(nav.road, 63)
        val eta = VietnameseAscii.clean(nav.eta, 23)
        return if (eta.isNotEmpty()) "$road|$eta" else road
    }

    fun encodePacket(nav: NavData): ByteArray {
        val buf = ByteBuffer.allocate(PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(MAGIC)
        buf.putInt(nav.seq)
        buf.put(nav.arrow.id.toByte())
        buf.put(nav.flags.toByte())
        buf.put(0)
        buf.put(0)
        putFixedAscii(buf, VietnameseAscii.clean(nav.distance, 23), 24)
        putFixedAscii(buf, VietnameseAscii.clean(nav.road, 63), 64)
        putFixedAscii(buf, VietnameseAscii.clean(nav.eta, 23), 24)

        val arr = buf.array()
        val crc = CRC32().apply { update(arr, 0, PACKET_SIZE - 4) }.value.toInt()
        buf.putInt(crc)
        return arr
    }

    private fun putFixedAscii(buf: ByteBuffer, text: String, size: Int) {
        val bytes = text.toByteArray(Charsets.US_ASCII)
        val len = minOf(bytes.size, size - 1)
        buf.put(bytes, 0, len)
        for (i in len until size) buf.put(0)
    }
}
