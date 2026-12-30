package com.fit3nav.bridge

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger

/** Sends navigation updates to the Fit3 over the transports the user selected. */
object NavDispatcher {
    private val seq = AtomicInteger(1)
    private var bridged: NavData? = null

    fun nextSeq() = seq.incrementAndGet()

    /** map: street map sent along over RFCOMM, null = no map (the Notification Bridge has no room for one). */
    @Synchronized
    fun dispatch(ctx: Context, nav: NavData, map: ByteArray? = NavBus.map) {
        val mode = NavPrefs.getMode(ctx)
        val parts = mutableListOf<String>()
        NavBus.map = map
        if (mode != TransportMode.RFCOMM && (nav.active || bridged?.active == true) && !nav.sameContent(bridged)) {
            parts += if (BridgeNotifier.send(ctx, nav)) "Bridge ok (#${nav.seq})" else "Bridge need POST_NOTIFICATIONS"
            if (!nav.active) BridgeNotifier.clear(ctx)
            bridged = nav
        }
        if (mode != TransportMode.BRIDGE) parts += "RFCOMM queued (#${nav.seq})"
        else if (map != null) parts += "Bản đồ cần kênh RFCOMM hoặc Cả hai"
        NavBus.publish(nav, parts.joinToString(" | "))
        if (mode != TransportMode.BRIDGE) Fit3RfcommClient.enqueue(ctx, NavPrefs.getMac(ctx), nav)
    }
}
