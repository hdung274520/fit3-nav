package com.fit3nav.bridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.SystemClock
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32

/**
 * Transport B (Optional): writes the 128-byte /user/nav.dat packet over Fit3's RFCOMM channel 29
 * file-transfer protocol (UUID db764ac8-4b08-7f25-aafe-59d03c27bae3).
 *
 * Throttled to at most one write every 2.5 s (latest-wins coalescing) to stay gentle on NAND.
 */
object Fit3RfcommClient {
    private val SPP_UUID: UUID = UUID.fromString("db764ac8-4b08-7f25-aafe-59d03c27bae3")
    private const val CHANNEL = 29
    private const val TARGET_PATH = "/user/nav.dat"
    private const val MIN_INTERVAL_MS = 2500L

    private val worker = Executors.newSingleThreadExecutor()
    private val pending = AtomicReference<NavData?>(null)
    @Volatile private var running = false
    @Volatile private var lastSendMs = 0L

    fun enqueue(ctx: Context, mac: String, nav: NavData) {
        if (!mac.matches(Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$"))) {
            NavBus.publish(nav, "RFCOMM skipped: invalid Fit3 MAC")
            return
        }
        pending.set(nav)
        if (running) return
        running = true
        val appCtx = ctx.applicationContext
        worker.execute { drainLoop(appCtx, mac) }
    }

    private fun drainLoop(ctx: Context, mac: String) {
        try {
            while (true) {
                val nav = pending.getAndSet(null) ?: break
                val wait = MIN_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastSendMs)
                if (wait > 0) Thread.sleep(wait)
                val latest = pending.getAndSet(null) ?: nav
                try {
                    pushFile(ctx, mac, NavPacketCodec.encodePacket(latest))
                    lastSendMs = SystemClock.elapsedRealtime()
                    NavBus.publish(latest, "RFCOMM ok (#${latest.seq})")
                } catch (e: Exception) {
                    lastSendMs = SystemClock.elapsedRealtime()
                    NavBus.publish(latest, "RFCOMM err: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        } finally {
            running = false
            if (pending.get() != null) {
                val next = pending.getAndSet(null)
                if (next != null) enqueue(ctx, mac, next)
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Throws(IOException::class)
    private fun pushFile(ctx: Context, mac: String, payload: ByteArray) {
        val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter: BluetoothAdapter = bm.adapter ?: throw IOException("No Bluetooth adapter")
        val dev = adapter.getRemoteDevice(mac)
        val sock: BluetoothSocket = try {
            dev.createInsecureRfcommSocketToServiceRecord(SPP_UUID).also { it.connect() }
        } catch (_: IOException) {
            @Suppress("DiscouragedPrivateApi")
            val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
            (m.invoke(dev, CHANNEL) as BluetoothSocket).also { it.connect() }
        }

        sock.use { s ->
            val out = s.outputStream
            val inp = s.inputStream

            fun sendAscii(cmd: String) {
                out.write(cmd.toByteArray(Charsets.US_ASCII))
                out.flush()
            }

            fun expect(want: String) {
                val buf = ByteArray(want.length)
                var got = 0
                while (got < buf.size) {
                    val n = inp.read(buf, got, buf.size - got)
                    if (n < 0) throw IOException("EOF waiting for $want")
                    got += n
                }
                val resp = String(buf, Charsets.US_ASCII)
                if (resp != want) throw IOException("Expected $want got $resp")
            }

            Thread.sleep(150)
            sendAscii("300"); expect("300")
            sendAscii("33bin,$TARGET_PATH,${payload.size}"); expect("330")

            val crc = CRC32().apply { update(payload) }.value.toInt()
            val frame = ByteBuffer.allocate(payload.size + 4).order(ByteOrder.LITTLE_ENDIAN)
                .put(payload).putInt(crc).array()
            out.write(frame); out.flush(); expect("310")

            sendAscii("32"); expect("320")
            Thread.sleep(250)
            sendAscii("34"); expect("340")
        }
    }
}
