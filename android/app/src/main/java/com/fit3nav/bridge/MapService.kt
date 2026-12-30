package com.fit3nav.bridge

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.IBinder
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** Follows the phone's GPS: navigates to the destination and keeps the watch's street map up to date, until the user stops it. */
class MapService : Service() {

    private val tiles = object : LinkedHashMap<String, List<Road>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<Road>>) = size > 9
    }
    private var tileUrl: String? = null
    private var bearing = 0f
    private var sent: Location? = null
    private var sentNav: NavData? = null
    private var sentStep: Route.Step? = null
    private var sentGoogleRoad = ""
    private var sentBearing = 0f
    private var sentMs = 0L

    // Only touched on the worker thread, like the fields above.
    private var destination: Place? = null
    private var route: Route? = null
    private var offRoute = 0
    private var routedMs = 0L
    private var arrivedMs = 0L

    private val listener = LocationListener { loc ->
        if (running) runCatching { onLocation(loc) }.onFailure { NavBus.report("Lỗi: ${it.message}") }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission") // MainActivity starts the service only with ACCESS_FINE_LOCATION
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_GO) {
            val to = Place(
                intent.getStringExtra("name").orEmpty(), "", intent.getDoubleExtra("lat", 0.0), intent.getDoubleExtra("lon", 0.0)
            )
            NavBus.destination = to.name
            worker.execute { setDestination(to) }
        } else if (intent?.action == ACTION_CANCEL) {
            NavBus.destination = null
            worker.execute { setDestination(null) }
        }
        startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        if (running) {
            NavBus.report(if (NavBus.destination != null) "Đang tìm đường" else "Đã dừng dẫn đường")
            return START_NOT_STICKY
        }
        running = true
        val lm = getSystemService(LocationManager::class.java)
        val provider = if (lm.hasProvider(LocationManager.FUSED_PROVIDER)) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER
        lm.requestLocationUpdates(
            provider,
            LocationRequest.Builder(2000L).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build(),
            worker,
            listener
        )
        NavBus.report("Đang chờ GPS")
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        NavBus.destination = null
        getSystemService(LocationManager::class.java).removeUpdates(listener)
        // After any update still in flight, so that it cannot bring the map back.
        worker.execute { destination = null; NavDispatcher.dispatch(this, googleTurn() ?: NavData(NavDispatcher.nextSeq(), ArrowType.NONE, "DONE", "", "", active = false), null) }
        super.onDestroy()
    }

    private fun googleTurn() =
        if (destination == null) NavBus.google?.copy(seq = NavDispatcher.nextSeq(), vibrate = false) else null

    private fun setDestination(to: Place?) {
        destination = to
        route = null
        offRoute = 0
        routedMs = 0
        arrivedMs = 0
        sent = null
    }

    private fun onLocation(loc: Location) {
        if (loc.accuracy > 50) {
            NavBus.report("GPS yếu (±${loc.accuracy.roundToInt()} m), hãy ra chỗ thoáng")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (arrivedMs != 0L && now - arrivedMs < 15_000) return // leave "arrived" on the watch for a moment
        val moving = loc.hasBearing() && loc.speed > 1
        if (moving) bearing = loc.bearing
        val kmh = (loc.speed * 3.6f).roundToInt()
        val problem = updateRoute(loc, moving, now)

        val r = route
        val step = r?.next
        val nav = when {
            r == null -> null
            r.arrived -> NavData(NavDispatcher.nextSeq(), ArrowType.ARRIVE, "10 m", VietnameseAscii.cleanUtf8("Đã đến ${destination?.name}", 63), "", vibrate = true)
            else -> r.nav(NavDispatcher.nextSeq(), vibrate = step !== sentStep || (r.metresToNext <= 100 && sentNav?.urgent != true))
        }

        val googleRoad = NavBus.google?.takeIf { destination == null }?.road.orEmpty()

        // Every update is a NAND write on the watch: skip those that would not change the picture.
        val turn = abs((bearing - sentBearing + 540) % 360 - 180)
        val last = sent
        if (last != null && last.distanceTo(loc) < 6 && turn < 10 && (kmh == 0) == (last.speed < 0.14f) &&
            (nav == null || nav.sameContent(sentNav)) && googleRoad == sentGoogleRoad
        ) return
        val pause = if (r != null && r.metresToNext < 200) 1500 else 3000
        if (nav?.vibrate != true && now - sentMs < pause) return

        // Without streets (no network yet) the route and the turns still work.
        val tiles = runCatching { roadsAround(loc.latitude, loc.longitude) }
        val roads = tiles.getOrDefault(emptyList())
        val map = MapBlock.build(if (r == null) roads else roads + r.ahead(), loc.latitude, loc.longitude, bearing, near = kmh <= 45, googleRoad)
        val street = MapBlock.currentStreet(roads, loc.latitude, loc.longitude)
        NavDispatcher.dispatch(
            this,
            // Read again: Google Maps may have announced another turn while the streets were loading.
            nav ?: googleTurn() ?: NavData(NavDispatcher.nextSeq(), ArrowType.NONE, "$kmh km/h", VietnameseAscii.cleanUtf8(street, 63), "", active = false),
            map
        )
        (problem ?: tiles.exceptionOrNull()?.let { "Chưa tải được bản đồ: ${it.message}" })?.let { NavBus.report(it) }
        sent = loc
        sentNav = nav
        sentStep = step
        sentGoogleRoad = googleRoad
        sentBearing = bearing
        sentMs = now
        if (r?.arrived == true) {
            setDestination(null)
            NavBus.destination = null
            NavBus.report("Đã đến nơi")
            arrivedMs = now
        }
    }

    /** Follows the route, or asks for a new one at most every 10 s. Returns a message if that failed. */
    private fun updateRoute(loc: Location, moving: Boolean, now: Long): String? {
        val to = destination ?: return null
        val heading = if (moving) bearing else null
        val off = route?.follow(loc.latitude, loc.longitude, heading)
        offRoute = if (off != null && off > Route.OFF_ROUTE_M) offRoute + 1 else 0
        if (route != null && offRoute < 3 || routedMs != 0L && now - routedMs < 10_000) return null
        routedMs = now
        return try {
            route = Route.fetch(loc.latitude, loc.longitude, heading, to)
                .also { it.follow(loc.latitude, loc.longitude, heading) }
            offRoute = 0
            sentStep = null
            null
        } catch (e: HttpError) {
            if (e.code == 429 || e.code >= 500) return "Máy chủ chỉ đường đang bận, sẽ thử lại"
            setDestination(null) // no way to get there: asking again will not help
            NavBus.destination = null
            "Không tìm được đường đến ${to.name}"
        } catch (e: IOException) {
            "Chưa tính được đường (mất mạng?), sẽ thử lại"
        }
    }

    private fun roadsAround(lat: Double, lon: Double): List<Road> {
        val r = 212 * MapBlock.M_PER_PX / MapBlock.tileMeters(lat) // farthest map corner, in tiles
        val x = RoadTile.tileX(lon)
        val y = RoadTile.tileY(lat)
        return (floor(x - r).toInt()..floor(x + r).toInt()).flatMap { tx ->
            (floor(y - r).toInt()..floor(y + r).toInt()).flatMap { ty ->
                tiles.getOrPut("$tx-$ty") { RoadTile.parse(tileBytes(tx, ty), tx, ty) }
            }
        }
    }

    /** shortcut: a cached tile is kept until Android clears the cache, add an expiry if outdated streets matter. */
    private fun tileBytes(x: Int, y: Int): ByteArray {
        val dir = File(cacheDir, "tiles").apply { mkdirs() }
        val file = File(dir, "$x-$y.pbf")
        if (file.exists()) return file.readBytes()
        val url = tileUrl ?: JSONObject(String(Http.bytes(TILE_JSON))).getJSONArray("tiles").getString(0).also { tileUrl = it }
        val data = Http.bytes(url.replace("{z}", "${RoadTile.ZOOM}").replace("{x}", "$x").replace("{y}", "$y"))
        val tmp = File(dir, "tmp")
        tmp.writeBytes(data)
        tmp.renameTo(file)
        return data
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Bản đồ trên Fit3", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 0, Intent(this, MapService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav_small)
            .setContentTitle(NavBus.destination?.let { "Đang dẫn đến $it" } ?: "Đang gửi bản đồ sang Fit3")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Tắt", stop).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        private val worker = Executors.newSingleThreadExecutor()
        private const val TILE_JSON = "https://tiles.openfreemap.org/planet"
        private const val CHANNEL_ID = "fit3nav_map"
        private const val NOTIF_ID = 1003
        private const val ACTION_STOP = "stop"
        private const val ACTION_GO = "go"
        private const val ACTION_CANCEL = "cancel"

        @Volatile var running = false
            private set

        fun start(ctx: Context) = ctx.startForegroundService(Intent(ctx, MapService::class.java))

        /** Starts (or changes) turn-by-turn navigation; also turns the map on. */
        fun navigate(ctx: Context, to: Place) = ctx.startForegroundService(
            Intent(ctx, MapService::class.java).setAction(ACTION_GO)
                .putExtra("name", to.name).putExtra("lat", to.lat).putExtra("lon", to.lon)
        )

        /** Ends the route but keeps the map. */
        fun cancelRoute(ctx: Context) = ctx.startForegroundService(Intent(ctx, MapService::class.java).setAction(ACTION_CANCEL))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, MapService::class.java))
    }
}
