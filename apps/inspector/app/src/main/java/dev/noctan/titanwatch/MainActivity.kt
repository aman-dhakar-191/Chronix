package dev.noctan.titanwatch

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat

/**
 * Scan for the watch, tap it, get a read-only dump of its Bluetooth services
 * and a guess at which SDK and chip it uses, then share the dump.
 */
@SuppressLint("MissingPermission")
class MainActivity : AppCompatActivity() {

    private val main = Handler(Looper.getMainLooper())
    private val found = linkedMapOf<String, BluetoothDevice>()
    private lateinit var adapter: ArrayAdapter<String>
    private lateinit var logView: TextView
    private var lastReport = ""
    private var inspector: GattInspector? = null

    private val bt by lazy { getSystemService(BluetoothManager::class.java).adapter }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        val scan = Button(this).apply { text = "Scan (Titan watches first)" }
        val share = Button(this).apply { text = "Share dump" }
        val addr = EditText(this).apply {
            setText(DEFAULT_WATCH_ADDR)
            hint = "AA:BB:CC:DD:EE:FF"
            textSize = 13f
            isSingleLine = true
        }
        val connectByAddr = Button(this).apply { text = "Connect by address (read-only, keeps retrying)" }
        val rescue = Button(this).apply { text = "Rescue scan + grab (read-only)" }
        val stop = Button(this).apply { text = "Stop" }
        val list = ListView(this)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        list.adapter = adapter
        logView = TextView(this).apply { setTextIsSelectable(true); textSize = 12f }
        root.addView(scan); root.addView(share)
        root.addView(addr); root.addView(connectByAddr); root.addView(rescue); root.addView(stop)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(ScrollView(this).apply { addView(logView) }, LinearLayout.LayoutParams(-1, 0, 1.4f))
        setContentView(root)

        scan.setOnClickListener { if (hasPerms()) startScan() else askPerms() }
        share.setOnClickListener {
            if (lastReport.isNotBlank()) startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, lastReport),
                "Share GATT dump"))
        }
        list.setOnItemClickListener { _, _, pos, _ ->
            stopScan()
            startInspect(found.values.elementAt(pos), autoConnect = false)
        }
        connectByAddr.setOnClickListener {
            if (!hasPerms()) { askPerms(); return@setOnClickListener }
            stopScan()
            val mac = addr.text.toString().trim().uppercase()
            if (!BluetoothAdapter.checkBluetoothAddress(mac)) {
                logView.text = "That doesn't look like a Bluetooth address (expected AA:BB:CC:DD:EE:FF).\n"
                return@setOnClickListener
            }
            logView.text = "Connecting by address $mac (read-only), retrying for 3 minutes.\n" +
                "Leave the watch on its charger next to the phone; each connect and drop is timed below.\n\n"
            startInspect(bt.getRemoteDevice(mac), autoConnect = true, retryForMs = 180_000)
        }
        rescue.setOnClickListener {
            if (!hasPerms()) { askPerms(); return@setOnClickListener }
            startRescue()
        }
        stop.setOnClickListener {
            rescueActive = false
            stopScan(); stopRescueScan()
            inspector?.close()
            logView.append("\nStopped.\n")
        }
    }

    // ---- Rescue: continuous low-latency scan, grab the watch the instant it advertises ----
    private var rescueActive = false
    private var rescueBudgetEnd = 0L
    private var rescueConnecting = false

    private fun startRescue() {
        rescueActive = true
        rescueConnecting = false
        rescueBudgetEnd = android.os.SystemClock.elapsedRealtime() + 240_000
        logView.text = "Rescue scan (read-only), up to 4 minutes.\n" +
            "Watching for the watch to advertise, then grabbing it instantly. Keep it on the charger by the phone.\n" +
            "Tip: hold the crown through the Titan logo while this runs, in case it drops into update mode.\n\n"
        startRescueScan()
    }

    private fun isWatchAdvert(result: ScanResult): Boolean {
        val d = result.device
        if (d.address.equals(DEFAULT_WATCH_ADDR, ignoreCase = true)) return true
        val name = result.scanRecord?.deviceName ?: ""
        if (name.contains("titan", true) || name.contains("90197", true)) return true
        val uuids = result.scanRecord?.serviceUuids ?: emptyList()
        return uuids.any {
            val s = it.uuid.toString().lowercase()
            s.startsWith("0000ffd0") || s.startsWith("000027f0") || s.startsWith("00002760")
        }
    }

    private val rescueScanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!rescueActive || rescueConnecting) return
            if (!isWatchAdvert(result)) return
            val name = result.scanRecord?.deviceName ?: result.device.name ?: "(no name)"
            val uuids = result.scanRecord?.serviceUuids?.joinToString { it.uuid.toString().substring(4, 8) } ?: ""
            logView.append("ADVERT ${result.device.address}  $name  ${result.rssi} dBm  [$uuids] — grabbing…\n")
            rescueConnecting = true
            stopRescueScan()
            startInspectRescue(result.device)
        }
    }

    private fun startRescueScan() {
        if (!rescueActive) return
        if (android.os.SystemClock.elapsedRealtime() > rescueBudgetEnd) {
            rescueActive = false
            logView.append("\nRescue window ended. The watch never advertised, so nothing on the phone can reach it.\n")
            return
        }
        bt.bluetoothLeScanner?.startScan(null,
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), rescueScanCb)
    }

    private fun stopRescueScan() { runCatching { bt.bluetoothLeScanner?.stopScan(rescueScanCb) } }

    private fun startInspectRescue(device: BluetoothDevice) {
        inspector?.close()
        inspector = GattInspector(this,
            log = { s -> main.post { logView.append(s + "\n") } },
            onDone = { r -> main.post {
                lastReport = r
                rescueConnecting = false
                if (rescueActive && !r.contains("Services discovered")) {
                    logView.append("Dropped before services — scanning again…\n")
                    main.postDelayed({ startRescueScan() }, 300)
                } else if (r.contains("Services discovered")) {
                    rescueActive = false   // got it
                }
            } }).also { it.inspect(device, autoConnect = false) }
    }

    private fun startInspect(device: BluetoothDevice, autoConnect: Boolean, retryForMs: Long = 0L) {
        inspector?.close()
        if (retryForMs == 0L) logView.text = ""
        inspector = GattInspector(this,
            log = { s -> main.post { logView.append(s + "\n") } },
            onDone = { r -> main.post { lastReport = r } }).also { it.inspect(device, autoConnect, retryForMs) }
    }

    private val perms: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasPerms() = perms.all {
        ActivityCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun askPerms() = ActivityCompat.requestPermissions(this, perms, 1)

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val d = result.device
            if (found.containsKey(d.address)) return
            found[d.address] = d
            val name = result.scanRecord?.deviceName ?: d.name ?: "(no name)"
            val tag = if (name.contains("titan", ignoreCase = true)) "★ " else ""
            val services = result.scanRecord?.serviceUuids?.joinToString { VendorFingerprint.name(it.uuid) } ?: ""
            adapter.add("$tag$name  ${d.address}  ${result.rssi} dBm\n$services")
        }
    }

    private fun startScan() {
        found.clear(); adapter.clear()
        logView.text = "Scanning for 15 s. Tap a device to inspect it (read-only).\n"
        bt.bluetoothLeScanner?.startScan(null,
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
        main.postDelayed({ stopScan() }, 15_000)
    }

    private fun stopScan() { bt.bluetoothLeScanner?.stopScan(scanCallback) }

    override fun onDestroy() { stopScan(); inspector?.close(); super.onDestroy() }

    companion object {
        /** The watch's known BLE address; prefilled so connect-by-address is one tap. */
        private const val DEFAULT_WATCH_ADDR = "50:C0:F0:19:2D:8F"
    }
}
