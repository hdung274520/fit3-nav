package com.fit3nav.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32

/**
 * Transport B (Default): writes /user/nav.dat (128-byte packet + optional street map) over Fit3's RFCOMM channel 29
 * file-transfer protocol (UUID db764ac8-4b08-7f25-aafe-59d03c27bae3).
 *
 * Works alongside Galaxy Wearable on patched R390XXU0AZA3 firmware ("lets a second client connect").
 * Auto-detects paired Fit3 MAC if unset and coalesces rapid updates (>= 1.5 s interval).
 */
object Fit3RfcommClient {
    private val SPP_UUID: UUID = UUID.fromString("db764ac8-4b08-7f25-aafe-59d03c27bae3")
    private const val CHANNEL = 29
    private const val TARGET_PATH = "/user/nav.dat"
    private const val MIN_INTERVAL_MS = 1500L

    private val worker = Executors.newSingleThreadExecutor()
    private val pending = AtomicReference<NavData?>(null)
    @Volatile private var running = false
    @Volatile private var lastSendMs = 0L

    @SuppressLint("MissingPermission")
    fun resolveFit3Mac(ctx: Context, configured: String): String {
        val clean = configured.trim().uppercase()
        if (clean.matches(Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$"))) return clean
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) return ""
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return ""
        val fit3 = adapter.bondedDevices.firstOrNull { (it.name ?: "").contains("Fit3", ignoreCase = true) }
        return fit3?.address?.also { NavPrefs.setMac(ctx, it) }.orEmpty()
    }

    fun enqueue(ctx: Context, mac: String, nav: NavData) {
        val appCtx = ctx.applicationContext
        val targetMac = resolveFit3Mac(appCtx, mac)
        if (targetMac.isEmpty()) {
            NavBus.report("RFCOMM skipped: pick Galaxy Fit3 MAC")
            return
        }
        pending.updateAndGet { nav.replacing(it) }
        if (running) return
        running = true
        worker.execute { drainLoop(appCtx, targetMac) }
    }

    private fun drainLoop(ctx: Context, initialMac: String) {
        try {
            while (true) {
                val nav = pending.getAndSet(null) ?: break
                val wait = MIN_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastSendMs)
                if (wait > 0) Thread.sleep(wait)
                val latest = pending.getAndSet(null)?.replacing(nav) ?: nav
                val mac = resolveFit3Mac(ctx, NavPrefs.getMac(ctx).ifEmpty { initialMac })
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
                val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Fit3Nav:Rfcomm")
                wl.acquire(10_000L)
                try {
                    pushWithRetry(ctx, mac, NavPacketCodec.encodePacket(latest, NavBus.map))
                    lastSendMs = SystemClock.elapsedRealtime()
                    NavBus.report("SPP ok (#${latest.seq})")
                } catch (e: Exception) {
                    lastSendMs = SystemClock.elapsedRealtime()
                    NavBus.report("SPP err: ${e.message ?: e.javaClass.simpleName}")
                } finally {
                    if (wl.isHeld) wl.release()
                }
            }
        } finally {
            running = false
            if (pending.get() != null) {
                val next = pending.getAndSet(null)
                if (next != null) enqueue(ctx, NavPrefs.getMac(ctx), next)
            }
        }
    }

    private fun pushWithRetry(ctx: Context, mac: String, payload: ByteArray) {
        try {
            pushFile(ctx, mac, payload)
        } catch (first: IOException) {
            Thread.sleep(400)
            pushFile(ctx, mac, payload)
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
