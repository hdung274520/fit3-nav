package com.fit3nav.bridge

enum class ArrowType(val id: Int, val symbol: String) {
    NONE(0, "•"),
    STRAIGHT(1, "↑"),
    LEFT(2, "←"),
    RIGHT(3, "→"),
    SLIGHT_LEFT(4, "↖"),
    SLIGHT_RIGHT(5, "↗"),
    SHARP_LEFT(6, "↙"),
    SHARP_RIGHT(7, "↘"),
    UTURN_LEFT(8, "↶"),
    UTURN_RIGHT(9, "↷"),
    ROUNDABOUT(10, "↻"),
    ARRIVE(11, "⚑")
}

enum class TransportMode { BRIDGE, RFCOMM, BOTH }

data class NavData(
    val seq: Int,
    val arrow: ArrowType,
    val distance: String,
    val road: String,
    val eta: String,
    val active: Boolean = true,
    val vibrate: Boolean = false,
    val urgent: Boolean = false
) {
    val flags: Int
        get() = (if (active) 1 else 0) or (if (vibrate) 2 else 0) or (if (urgent) 4 else 0)

    fun sameContent(other: NavData?): Boolean =
        other != null &&
            arrow == other.arrow &&
            distance == other.distance &&
            road == other.road &&
            eta == other.eta &&
            active == other.active &&
            urgent == other.urgent
}

object NavPrefs {
    private const val PREF = "fit3nav_prefs"
    private const val KEY_MODE = "mode"
    private const val KEY_MAC = "mac"

    fun getMode(ctx: android.content.Context): TransportMode {
        val raw = ctx.getSharedPreferences(PREF, 0).getString(KEY_MODE, TransportMode.RFCOMM.name)
        return runCatching { TransportMode.valueOf(raw ?: "") }.getOrDefault(TransportMode.RFCOMM)
    }

    fun setMode(ctx: android.content.Context, mode: TransportMode) {
        ctx.getSharedPreferences(PREF, 0).edit().putString(KEY_MODE, mode.name).apply()
    }

    fun getMac(ctx: android.content.Context): String =
        ctx.getSharedPreferences(PREF, 0).getString(KEY_MAC, "") ?: ""

    fun setMac(ctx: android.content.Context, mac: String) {
        ctx.getSharedPreferences(PREF, 0).edit().putString(KEY_MAC, mac.trim().uppercase()).apply()
    }
}

object NavBus {
    @Volatile var latest: NavData? = null
    @Volatile var status: String = "Idle"
    @Volatile var listener: (() -> Unit)? = null

    fun publish(data: NavData?, msg: String) {
        latest = data
        status = msg
        listener?.invoke()
    }
}
