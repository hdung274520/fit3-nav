package com.fit3nav.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var pillGps: TextView
    private lateinit var pillBt: TextView
    private lateinit var pillNotif: TextView
    private lateinit var cardPerms: View
    private lateinit var watchMirror: WatchPreviewView
    private lateinit var tvLog: TextView
    private lateinit var btnMap: Button
    private lateinit var etDest: EditText
    private lateinit var btnFind: Button
    private lateinit var tvDest: TextView
    private lateinit var btnStopNav: Button
    private var afterLocationPerm: (() -> Unit)? = null
    private lateinit var etMac: EditText
    private lateinit var rgMode: RadioGroup
    private var testIdx = 0

    private val testCases = listOf(
        Triple(ArrowType.LEFT, "150 m", "Nguyễn Trãi"),
        Triple(ArrowType.RIGHT, "60 m", "Rẽ phải vào Lê Lợi"),
        Triple(ArrowType.ROUNDABOUT, "300 m", "Vòng xuyến Ngã Sáu"),
        Triple(ArrowType.UTURN_LEFT, "80 m", "Quay đầu tại Trần Hưng Đạo"),
        Triple(ArrowType.ARRIVE, "10 m", "Đã đến điểm đến")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.scrollRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        pillGps = findViewById(R.id.pillGps)
        pillBt = findViewById(R.id.pillBt)
        pillNotif = findViewById(R.id.pillNotif)
        cardPerms = findViewById(R.id.cardPerms)
        watchMirror = findViewById(R.id.watchMirror)
        tvLog = findViewById(R.id.tvLog)
        btnMap = findViewById(R.id.btnMap)
        etDest = findViewById(R.id.etDest)
        btnFind = findViewById(R.id.btnFind)
        tvDest = findViewById(R.id.tvDest)
        btnStopNav = findViewById(R.id.btnStopNav)
        etMac = findViewById(R.id.etMac)
        rgMode = findViewById(R.id.rgMode)

        val resolvedMac = Fit3RfcommClient.resolveFit3Mac(this, NavPrefs.getMac(this))
        etMac.setText(resolvedMac)
        etMac.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val txt = s?.toString()?.trim()?.uppercase().orEmpty()
                if (txt.matches(Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$"))) {
                    NavPrefs.setMac(this@MainActivity, txt)
                }
            }
        })

        when (NavPrefs.getMode(this)) {
            TransportMode.BRIDGE -> findViewById<RadioButton>(R.id.rbBridge).isChecked = true
            TransportMode.RFCOMM -> findViewById<RadioButton>(R.id.rbRfcomm).isChecked = true
            TransportMode.BOTH -> findViewById<RadioButton>(R.id.rbBoth).isChecked = true
        }

        rgMode.setOnCheckedChangeListener { _, id ->
            val mode = when (id) {
                R.id.rbBridge -> TransportMode.BRIDGE
                R.id.rbBoth -> TransportMode.BOTH
                else -> TransportMode.RFCOMM
            }
            NavPrefs.setMode(this, mode)
            refreshUi()
        }

        pillGps.setOnClickListener { requestRuntimePerms() }
        pillBt.setOnClickListener { requestRuntimePerms() }
        pillNotif.setOnClickListener { requestRuntimePerms() }

        findViewById<Button>(R.id.btnRuntimePerm).setOnClickListener { requestRuntimePerms() }
        findViewById<Button>(R.id.btnAppInfo).setOnClickListener { openAppInfo() }
        findViewById<Button>(R.id.btnPickBt).setOnClickListener { pickPairedWatch() }

        btnMap.setOnClickListener {
            if (MapService.running) MapService.stop(this) else withLocation { MapService.start(this) }
        }
        btnFind.setOnClickListener { findDestination() }
        etDest.setOnEditorActionListener { _, _, _ -> findDestination(); true }
        findViewById<Button>(R.id.btnGoogle).setOnClickListener { withLocation { followGoogleMaps() } }
        btnStopNav.setOnClickListener { MapService.cancelRoute(this) }
        if (savedInstanceState == null) onShared(intent)

        findViewById<Button>(R.id.btnTestSend).setOnClickListener {
            NavPrefs.setMac(this, etMac.text.toString())
            val (arr, dist, road) = testCases[testIdx++ % testCases.size]
            val nav = NavData(
                seq = NavDispatcher.nextSeq(),
                arrow = arr,
                distance = dist,
                road = VietnameseAscii.cleanUtf8(road, 63),
                eta = VietnameseAscii.cleanUtf8("8 phút - 2.4 km", 23),
                active = true,
                vibrate = true,
                urgent = dist.removeSuffix(" m").toInt() <= 100
            )
            NavDispatcher.dispatch(this, nav)
        }

        findViewById<Button>(R.id.btnTestClear).setOnClickListener {
            NavPrefs.setMac(this, etMac.text.toString())
            val stop = NavData(
                seq = NavDispatcher.nextSeq(),
                arrow = ArrowType.NONE,
                distance = "DONE",
                road = "Stopped",
                eta = "",
                active = false
            )
            NavDispatcher.dispatch(this, stop)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        onShared(intent)
    }

    /** "Share" in Google Maps (or any app) sends the place as text. */
    private fun onShared(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        etDest.setText(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim())
        findDestination()
    }

    private fun findDestination() {
        val text = etDest.text.toString().trim()
        if (text.isEmpty() || !btnFind.isEnabled) return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(etDest.windowToken, 0)
        btnFind.isEnabled = false
        btnFind.text = "Đang tìm"
        val near = lastPosition()
        thread {
            val found = runCatching { Places.find(text, near) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                btnFind.isEnabled = true
                btnFind.text = "Tìm"
                val places = found.getOrNull()
                val message = when {
                    places == null -> "Không tìm được, hãy kiểm tra mạng"
                    places.isEmpty() -> "Không thấy địa điểm này. Thử tên ngắn hơn, tên đường, hoặc tọa độ"
                    else -> null
                }
                if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                else choose(places!!)
            }
        }
    }

    /** Google Maps searches and navigates; its notification drives the watch, and our map runs next to it. */
    private fun followGoogleMaps() {
        if (!NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)) {
            AlertDialog.Builder(this)
                .setTitle("Cho phép đọc chỉ đường của Google Maps")
                .setMessage(
                    "Bật quyền truy cập thông báo cho Fit3Nav, rồi quay lại bấm nút này lần nữa.\n\n" +
                        "Nếu máy báo \"Cài đặt bị hạn chế\": mở App Info → ⋮ → Cho phép cài đặt bị hạn chế."
                )
                .setPositiveButton("Mở cài đặt") { _, _ -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                .setNeutralButton("App Info") { _, _ -> openAppInfo() }
                .setNegativeButton("Hủy", null)
                .show()
            return
        }
        if (NavBus.destination != null) MapService.cancelRoute(this) else MapService.start(this)
        val query = etDest.text.toString().trim()
        val open = if (query.isEmpty()) packageManager.getLaunchIntentForPackage(MapsNotificationService.MAPS_PKG)
            else Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(query)}")).setPackage(MapsNotificationService.MAPS_PKG)
        if (open?.resolveActivity(packageManager) != null) startActivity(open)
        else Toast.makeText(this, "Máy chưa có Google Maps", Toast.LENGTH_LONG).show()
    }

    private fun choose(places: List<Place>) {
        AlertDialog.Builder(this)
            .setTitle("Dẫn đường đến")
            .setItems(places.map { "${it.name}\n${it.address}" }.toTypedArray()) { _, i ->
                withLocation { MapService.navigate(this, places[i]) }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun lastPosition(): Pair<Double, Double>? {
        if (!hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) return null
        val lm = getSystemService(LocationManager::class.java)
        return lm.allProviders.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }?.let { it.latitude to it.longitude }
    }

    private fun withLocation(run: () -> Unit) {
        if (hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) return run()
        afterLocationPerm = run
        ActivityCompat.requestPermissions(this, LOCATION_PERMS, REQ_LOCATION)
    }

    override fun onResume() {
        super.onResume()
        NavBus.listener = { runOnUiThread { refreshUi() } }
        refreshUi()
    }

    override fun onPause() {
        NavPrefs.setMac(this, etMac.text.toString())
        NavBus.listener = null
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshUi()
        if (requestCode == REQ_LOCATION) {
            if (hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) afterLocationPerm?.invoke()
            else tvLog.text = "Cần quyền Vị trí chính xác (App Info → Quyền → Vị trí)"
            afterLocationPerm = null
            return
        }
        if (requestCode == 100 && grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
            val anyBlocked = permissions.any { !hasPerm(it) && !ActivityCompat.shouldShowRequestPermissionRationale(this, it) }
            if (anyBlocked) openAppInfo()
        }
    }

    private fun openAppInfo() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
        )
    }

    private fun stylePill(tv: TextView, label: String, ok: Boolean) {
        tv.text = if (ok) "$label: OK" else "$label: !"
        tv.setTextColor(if (ok) Color.parseColor("#00E676") else Color.parseColor("#FFC107"))
    }

    private fun refreshUi() {
        val gpsOk = hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)
        val notifOk = Build.VERSION.SDK_INT < 33 || hasPerm(Manifest.permission.POST_NOTIFICATIONS)
        val btOk = Build.VERSION.SDK_INT < 31 || hasPerm(Manifest.permission.BLUETOOTH_CONNECT)

        stylePill(pillGps, "GPS", gpsOk)
        stylePill(pillBt, "BT", btOk)
        stylePill(pillNotif, "Notif", notifOk)
        cardPerms.visibility = if (gpsOk && notifOk && btOk) View.GONE else View.VISIBLE

        if (btOk && etMac.text.isNullOrBlank()) {
            val autoMac = Fit3RfcommClient.resolveFit3Mac(this, "")
            if (autoMac.isNotEmpty()) etMac.setText(autoMac)
        }

        watchMirror.update(NavBus.latest, NavPrefs.getMode(this))
        tvLog.text = NavBus.status
        btnMap.text = if (MapService.running) "Tắt bản đồ" else "Bật bản đồ trên Fit3"
        val dest = NavBus.destination
        tvDest.text = "Đang dẫn đến $dest"
        tvDest.visibility = if (dest == null) View.GONE else View.VISIBLE
        btnStopNav.visibility = tvDest.visibility
    }

    private companion object {
        const val REQ_LOCATION = 101
        val LOCATION_PERMS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private fun hasPerm(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun requestRuntimePerms() {
        val need = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 && !hasPerm(Manifest.permission.POST_NOTIFICATIONS)) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        if (Build.VERSION.SDK_INT >= 31 && !hasPerm(Manifest.permission.BLUETOOTH_CONNECT)) {
            need += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (!hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) need += LOCATION_PERMS
        if (need.isNotEmpty()) ActivityCompat.requestPermissions(this, need.toTypedArray(), 100)
        else refreshUi()
    }

    @SuppressLint("MissingPermission")
    private fun pickPairedWatch() {
        if (Build.VERSION.SDK_INT >= 31 && !hasPerm(Manifest.permission.BLUETOOTH_CONNECT)) {
            requestRuntimePerms(); return
        }
        val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return
        val devices = adapter.bondedDevices.sortedByDescending { (it.name ?: "").contains("Fit3", true) }
        if (devices.isEmpty()) {
            tvLog.text = "No paired Bluetooth devices found."
            return
        }
        val labels = devices.map { "${it.name ?: "Unknown"}\n${it.address}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select Galaxy Fit3")
            .setItems(labels) { _, idx ->
                val mac = devices[idx].address
                etMac.setText(mac)
                NavPrefs.setMac(this, mac)
            }
            .show()
    }
}
