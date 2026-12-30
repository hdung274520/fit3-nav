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
        val road = VietnameseAscii.cleanUtf8(nav.road, 63)
        val eta = VietnameseAscii.cleanUtf8(nav.eta, 23)
        return if (eta.isNotEmpty()) "$road|$eta" else road
    }

    /** The 128-byte packet, followed by the map block when there is one. */
    fun encodePacket(nav: NavData, map: ByteArray? = null): ByteArray {
        val buf = ByteBuffer.allocate(PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(MAGIC)
        buf.putInt(nav.seq)
        buf.put(nav.arrow.id.toByte())
        buf.put(nav.flags.toByte())
        buf.putShort((map?.size ?: 0).toShort())
        putFixedBytes(buf, VietnameseAscii.clean(nav.distance, 23).toByteArray(Charsets.US_ASCII), 24)
        putFixedBytes(buf, VietnameseAscii.cleanUtf8(nav.road, 63).toByteArray(Charsets.UTF_8), 64)
        putFixedBytes(buf, VietnameseAscii.cleanUtf8(nav.eta, 23).toByteArray(Charsets.UTF_8), 24)

        val arr = buf.array()
        val crc = CRC32().apply { update(arr, 0, PACKET_SIZE - 4) }.value.toInt()
        buf.putInt(crc)
        return if (map == null) arr else arr + map
    }

    private fun putFixedBytes(buf: ByteBuffer, bytes: ByteArray, size: Int) {
        val len = minOf(bytes.size, size - 1)
        buf.put(bytes, 0, len)
        for (i in len until size) buf.put(0)
    }
}
