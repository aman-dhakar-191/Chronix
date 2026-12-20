package dev.noctan.chronix

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat

/**
 * Chronix companion, v1 skeleton. Scan, pick the watch, and keep a background
 * connection that reads device info and logs the watch's own notifications.
 *
 * v1 goal (time sync, phone notifications, custom faces) is built on top of this
 * once the command bytes are decoded from the official app's Bluetooth log.
 * This skeleton sends nothing to the watch.
 */
@SuppressLint("MissingPermission")
class MainActivity : AppCompatActivity() {

    private val main = Handler(Looper.getMainLooper())
    private val found = linkedMapOf<String, android.bluetooth.BluetoothDevice>()
    private lateinit var adapter: ArrayAdapter<String>
    private lateinit var logView: TextView
    private val onLog: (String) -> Unit = { line -> main.post { logView.append("\n$line") } }

    private val bt by lazy { getSystemService(BluetoothManager::class.java).adapter }

    private val pickFace = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Log.ring("Face file picked — sending to the watch")
            ConnectionService.uploadFace(this, uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        val scan = Button(this).apply { text = "Scan for watch" }
        val preview = Button(this).apply { text = "Preview command bytes" }
        val syncTime = Button(this).apply { text = "Sync time to watch" }
        val testNotif = Button(this).apply { text = "Send test notification" }
        val notifSettings = Button(this).apply { text = "Notification forwarding…" }
        val uploadFace = Button(this).apply { text = "Upload a face…" }
        val copy = Button(this).apply { text = "Copy log" }
        val list = ListView(this)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        list.adapter = adapter
        logView = TextView(this).apply { setTextIsSelectable(true); textSize = 12f; text = Log.snapshot() }
        root.addView(scan); root.addView(preview); root.addView(syncTime)
        root.addView(testNotif); root.addView(notifSettings); root.addView(uploadFace)
        val agentSwitch = Switch(this).apply {
            text = "Let AI agents use the watch (Agent Bridge)"
            isChecked = AgentPrefs.isEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, on -> AgentPrefs.setEnabled(this@MainActivity, on) }
        }
        root.addView(agentSwitch); root.addView(copy)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(ScrollView(this).apply { addView(logView) }, LinearLayout.LayoutParams(-1, 0, 1.6f))
        setContentView(root)

        scan.setOnClickListener { if (hasPerms()) startScan() else ActivityCompat.requestPermissions(this, perms, 1) }
        preview.setOnClickListener {
            // Builds the decoded packets and shows their exact bytes. Sends nothing.
            val t = TitanCommands.timeSync()
            Log.ring("time-sync → 0x27F1: ${TitanCommands.hex(t.bytes)}")
            val n = TitanCommands.notification("Chronix test", "Hello from Chronix", 0x40)
            Log.ring("notification → 0x27F6: ${TitanCommands.hex(n.bytes)}")
        }
        syncTime.setOnClickListener {
            // Real send, approved for time sync only. Connect to the watch first.
            Log.ring("Sync time tapped")
            ConnectionService.syncTime(this)
        }
        testNotif.setOnClickListener {
            Log.ring("Test notification tapped")
            ConnectionService.sendTestNotification(this)
        }
        notifSettings.setOnClickListener {
            startActivity(android.content.Intent(this, NotificationSettingsActivity::class.java))
        }
        uploadFace.setOnClickListener {
            // Pick a .watch face file; upload itself is gated off until enabled.
            runCatching { pickFace.launch(arrayOf("*/*")) }
                .onFailure { Log.ring("No file picker available") }
        }
        copy.setOnClickListener {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("chronix log", Log.snapshot()))
        }
        list.setOnItemClickListener { _, _, pos, _ ->
            stopScan()
            val device = found.values.elementAt(pos)
            Log.ring("Connecting to ${device.address} in the background service")
            ConnectionService.start(this, device.address)
        }
        Log.observe(onLog)
        if (hasPerms()) addKnownDevices()
    }

    /**
     * Add the watch even when it is already connected to the phone.
     *
     * A watch that is connected (to the official app, or for calls) stops sending
     * out Bluetooth advertisements, so a scan never sees it — which is why the
     * list looked empty. So we also list: devices already connected over GATT,
     * paired "Titan" devices, and the last watch we used. These go in first, so
     * they sit at the top, above anything a later scan finds.
     */
    @SuppressLint("MissingPermission")
    private fun addKnownDevices() {
        val mgr = getSystemService(BluetoothManager::class.java)
        runCatching { mgr.getConnectedDevices(BluetoothProfile.GATT) }.getOrNull()
            ?.forEach { addDevice(it, "● connected") }
        runCatching { bt.bondedDevices }.getOrNull()
            ?.filter { (it.name ?: "").contains("titan", true) }
            ?.forEach { addDevice(it, "paired") }
        getSharedPreferences("chronix", MODE_PRIVATE).getString("address", null)?.let { addr ->
            if (!found.containsKey(addr))
                runCatching { bt.getRemoteDevice(addr) }.getOrNull()?.let { addDevice(it, "last used") }
        }
    }

    /** Add one device to the list, de-duplicated by address (adapter and map stay in step). */
    @SuppressLint("MissingPermission")
    private fun addDevice(d: BluetoothDevice, tag: String) {
        if (found.put(d.address, d) == null)
            adapter.add("$tag  ${d.name ?: "(no name)"}  ${d.address}")
    }

    private val perms: Array<String>
        get() = buildList {
            if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT) }
            else add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()

    private fun hasPerms() = perms.all { ActivityCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val d = result.device
            if (found.put(d.address, d) == null) {
                val name = result.scanRecord?.deviceName ?: d.name ?: "(no name)"
                val tag = if (name.contains("titan", true)) "★ " else ""
                adapter.add("$tag$name  ${d.address}  ${result.rssi} dBm")
            }
        }
    }

    private fun startScan() {
        found.clear(); adapter.clear()
        addKnownDevices()   // connected/paired watch first — it won't show in the scan
        Log.ring("Scanning 15s — tap your watch (or the connected one above)")
        bt.bluetoothLeScanner?.startScan(null,
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
        main.postDelayed({ stopScan() }, 15_000)
    }

    private fun stopScan() { runCatching { bt.bluetoothLeScanner?.stopScan(scanCallback) } }

    override fun onDestroy() { stopScan(); Log.unobserve(onLog); super.onDestroy() }
}
