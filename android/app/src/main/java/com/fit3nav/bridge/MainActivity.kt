package com.fit3nav.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvPermStatus: TextView
    private lateinit var tvPreview: TextView
    private lateinit var tvLog: TextView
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

        tvPermStatus = findViewById(R.id.tvPermStatus)
        tvPreview = findViewById(R.id.tvPreview)
        tvLog = findViewById(R.id.tvLog)
        etMac = findViewById(R.id.etMac)
        rgMode = findViewById(R.id.rgMode)

        val resolvedMac = Fit3RfcommClient.resolveFit3Mac(this, NavPrefs.getMac(this))
        etMac.setText(resolvedMac)
        when (NavPrefs.getMode(this)) {
            TransportMode.BRIDGE -> findViewById<RadioButton>(R.id.rbBridge).isChecked = true
            TransportMode.RFCOMM -> findViewById<RadioButton>(R.id.rbRfcomm).isChecked = true
            TransportMode.BOTH -> findViewById<RadioButton>(R.id.rbBoth).isChecked = true
        }

        rgMode.setOnCheckedChangeListener { _, id ->
            val mode = when (id) {
                R.id.rbRfcomm -> TransportMode.RFCOMM
                R.id.rbBoth -> TransportMode.BOTH
                else -> TransportMode.BRIDGE
            }
            NavPrefs.setMode(this, mode)
        }

        findViewById<Button>(R.id.btnListenerPerm).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.btnRuntimePerm).setOnClickListener { requestRuntimePerms() }
        findViewById<Button>(R.id.btnAppInfo).setOnClickListener { openAppInfo() }
        findViewById<Button>(R.id.btnPickBt).setOnClickListener { pickPairedWatch() }

        findViewById<Button>(R.id.btnTestSend).setOnClickListener {
            NavPrefs.setMac(this, etMac.text.toString())
            val (arr, dist, road) = testCases[testIdx++ % testCases.size]
            val nav = NavData(
                seq = MapsNotificationService.SEQ.incrementAndGet(),
                arrow = arr,
                distance = dist,
                road = VietnameseAscii.clean(road, 63),
                eta = "8 min - 2.4 km",
                active = true,
                vibrate = true,
                urgent = ArrowDetector.isUrgentDistance(dist)
            )
            MapsNotificationService.dispatch(this, nav)
        }

        findViewById<Button>(R.id.btnTestClear).setOnClickListener {
            NavPrefs.setMac(this, etMac.text.toString())
            val stop = NavData(
                seq = MapsNotificationService.SEQ.incrementAndGet(),
                arrow = ArrowType.NONE,
                distance = "DONE",
                road = "Stopped",
                eta = "",
                active = false
            )
            MapsNotificationService.dispatch(this, stop)
            BridgeNotifier.clear(this)
        }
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

    private fun refreshUi() {
        val listenerOk = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        val notifOk = Build.VERSION.SDK_INT < 33 || hasPerm(Manifest.permission.POST_NOTIFICATIONS)
        val btOk = Build.VERSION.SDK_INT < 31 || hasPerm(Manifest.permission.BLUETOOTH_CONNECT)
        tvPermStatus.text = "Listener: ${if (listenerOk) "OK" else "MISSING"}  |  Notif: ${if (notifOk) "OK" else "MISSING"}  |  BT: ${if (btOk) "OK" else "MISSING"}"

        if (btOk && etMac.text.isNullOrBlank()) {
            val autoMac = Fit3RfcommClient.resolveFit3Mac(this, "")
            if (autoMac.isNotEmpty()) etMac.setText(autoMac)
        }

        val cur = NavBus.latest
        tvPreview.text = if (cur == null) {
            "Waiting for Google Maps...\n(Tap 'Send Test Turn' to test watch)"
        } else {
            "${cur.arrow.symbol}  ${cur.distance}   [${cur.arrow.name}]\n${cur.road}\n${cur.eta}\n\nBridge title: ${NavPacketCodec.formatBridgeTitle(cur)}"
        }
        tvLog.text = "Status: ${NavBus.status}"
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
