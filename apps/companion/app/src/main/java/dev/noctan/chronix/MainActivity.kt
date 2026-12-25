package dev.noctan.chronix

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import io.github.amandhakar.agenttools.AgentTools

/**
 * Chronix home screen.
 *
 * One screen: a status card for the watch (connection, model, firmware, battery)
 * and the three things it does — sync the time, send a face, forward notifications.
 * The technical log, the raw scan list and the byte preview live on the Advanced
 * screen, out of the way. Styled Material 3 dark to match the AMOLED watch.
 */
@SuppressLint("MissingPermission")
class MainActivity : AppCompatActivity() {

    private val main = Handler(Looper.getMainLooper())
    private val bt by lazy { getSystemService(BluetoothManager::class.java).adapter }
    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    // Status card views, refreshed from WatchState.
    private lateinit var dot: TextView
    private lateinit var statusLine: TextView
    private lateinit var detailLine: TextView
    private lateinit var connectBtn: MaterialButton
    private lateinit var faceProgress: TextView

    private val onState: () -> Unit = { main.post { refreshStatus() } }
    private val onFace: (Int) -> Unit = { pct -> main.post { refreshFace(pct) } }

    private val pickFace = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Log.ring("Face file picked — sending to the watch")
            ConnectionService.uploadFace(this, uri)
        }
    }

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) buildFaceFromPhoto(uri)
    }

    // One-time: the watch's preset file (cfg_res.watch), kept privately, used as the
    // base a photo face needs. Never bundled or sent to the repo.
    private val pickPreset = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        when {
            bytes == null -> toast("Couldn't read that file")
            !PresetStore.looksLikePreset(bytes) -> toast("That isn't the preset file (pick cfg_res.watch)")
            else -> { PresetStore.save(this, bytes); toast("Preset file saved") }
        }
    }

    /**
     * Build a face from the picked photo here in the activity, where the one-time
     * read permission for the image is valid, then save it and open the preview.
     * Decoding and building run off the UI thread (the file is ~450 KB).
     */
    private fun buildFaceFromPhoto(uri: android.net.Uri) {
        toast("Building your face…")
        Thread {
            val bmp = runCatching {
                contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
            }.getOrNull()
            if (bmp == null) { main.post { toast("Couldn't read that image") }; return@Thread }
            val square = centerSquare(bmp)
            val face = PhotoFace.build(this, square)
            if (face == null) { main.post { toast("Couldn't build the face") }; return@Thread }
            Log.ring("Built a photo face (${face.size} bytes)")
            val name = "photo-" + java.text.SimpleDateFormat("MMdd-HHmm", java.util.Locale.getDefault()).format(java.util.Date())
            val f = FaceStore.save(this, name, face)
            main.post {
                startActivity(Intent(this, FacePreviewActivity::class.java)
                    .putExtra(FacePreviewActivity.EXTRA_PATH, f.absolutePath))
            }
        }.start()
    }

    /** Crop a bitmap to a centered square (the largest that fits). */
    private fun centerSquare(b: android.graphics.Bitmap): android.graphics.Bitmap {
        val s = minOf(b.width, b.height)
        if (s == b.width && s == b.height) return b
        return android.graphics.Bitmap.createBitmap(b, (b.width - s) / 2, (b.height - s) / 2, s, s)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(20)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(28), pad, pad)
        }

        // --- Title ---
        col.addView(TextView(this).apply {
            text = "Chronix"
            textSize = 30f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.chronix_text))
        })
        col.addView(TextView(this).apply {
            text = "Titan Crest companion"
            textSize = 14f
            setTextColor(color(R.color.chronix_muted))
            setPadding(0, dp(2), 0, dp(20))
        })

        // --- Status card ---
        col.addView(statusCard())

        // --- Actions ---
        col.addView(sectionLabel("On the watch"))
        col.addView(action("Sync time", "Set the watch clock from your phone", primary = true) {
            Log.ring("Sync time tapped")
            ConnectionService.syncTime(this)
            toast("Syncing the time…")
        })
        col.addView(action("Watch faces", "Make one from a photo, preview it, then upload") {
            AlertDialog.Builder(this)
                .setTitle("Watch faces")
                .setItems(arrayOf("Create from a photo", "My faces", "Upload a .watch file", "Set preset file")) { _, which ->
                    when (which) {
                        0 -> runCatching { pickPhoto.launch("image/*") }.onFailure { toast("No photo picker available") }
                        1 -> showMyFaces()
                        2 -> runCatching { pickFace.launch(arrayOf("*/*")) }.onFailure { toast("No file picker available") }
                        else -> runCatching { pickPreset.launch(arrayOf("*/*")) }.onFailure { toast("No file picker available") }
                    }
                }
                .show()
        })
        col.addView(action("Notifications", "Choose which apps forward to the watch") {
            startActivity(Intent(this, NotificationSettingsActivity::class.java))
        })

        // --- Agents card ---
        col.addView(sectionLabel("Agents"))
        col.addView(agentCard())

        // --- Advanced ---
        val advanced = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Advanced"
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) }
            setOnClickListener { startActivity(Intent(this@MainActivity, AdvancedActivity::class.java)) }
        }
        col.addView(advanced)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(color(R.color.chronix_bg))
            addView(col)
        })

        WatchState.observe(onState)
        FaceProgress.observe(onFace)
        if (hasPerms()) {
            addKnownDevices()
            autoConnect()
        } else {
            ActivityCompat.requestPermissions(this, perms, 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(requestCode, p, r)
        if (hasPerms()) { addKnownDevices(); autoConnect() }
    }

    // ---------------------------------------------------------------- status card

    private fun statusCard(): View {
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dot = TextView(this).apply { text = "●"; textSize = 14f; setPadding(0, 0, dp(10), 0) }
        statusLine = TextView(this).apply {
            textSize = 18f; setTypeface(typeface, Typeface.BOLD); setTextColor(color(R.color.chronix_text))
        }
        row.addView(dot); row.addView(statusLine)
        inner.addView(row)

        detailLine = TextView(this).apply {
            textSize = 14f; setTextColor(color(R.color.chronix_muted)); setPadding(0, dp(6), 0, 0)
        }
        inner.addView(detailLine)

        faceProgress = TextView(this).apply {
            textSize = 14f; setTextColor(color(R.color.chronix_accent)); setPadding(0, dp(6), 0, 0)
            visibility = View.GONE
        }
        inner.addView(faceProgress)

        connectBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Connect"
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) }
            setOnClickListener { showConnectDialog() }
        }
        inner.addView(connectBtn)

        refreshStatus()
        return card(inner)
    }

    private fun refreshStatus() {
        val connected = WatchState.connected
        dot.setTextColor(color(if (connected) R.color.chronix_positive else R.color.chronix_muted))
        statusLine.text = if (connected) "Connected" else "Not connected"
        detailLine.text = when {
            connected -> buildList {
                WatchState.model?.let { add("Titan Crest ($it)") } ?: add("Titan Crest")
                WatchState.firmware?.let { add("firmware $it") }
                WatchState.battery?.let { add("$it% battery") }
            }.joinToString(" · ").ifEmpty { "Reading watch info…" }
            WatchState.address != null -> "Last watch saved — tap Connect to reconnect"
            else -> "No watch yet — tap Connect to find it"
        }
        connectBtn.text = if (connected) "Reconnect" else "Connect"
    }

    private fun refreshFace(pct: Int) {
        if (pct < 0 || pct >= 100) { faceProgress.visibility = View.GONE }
        else { faceProgress.visibility = View.VISIBLE; faceProgress.text = "Sending face… $pct%" }
    }

    /** List saved faces; tapping one opens its preview (where it can be uploaded). */
    private fun showMyFaces() {
        val faces = FaceStore.list(this)
        if (faces.isEmpty()) { toast("No saved faces yet — create one from a photo"); return }
        val names = faces.map { FaceStore.displayName(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("My faces")
            .setItems(names) { _, i ->
                startActivity(Intent(this, FacePreviewActivity::class.java)
                    .putExtra(FacePreviewActivity.EXTRA_PATH, faces[i].absolutePath))
            }
            .show()
    }

    // ---------------------------------------------------------------- agents card

    private fun agentCard(): View {
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val label = TextView(this).apply {
            text = "Let AI agents use the watch"
            textSize = 16f; setTextColor(color(R.color.chronix_text))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val sw = MaterialSwitch(this).apply {
            isChecked = AgentPrefs.isEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, on -> AgentPrefs.setEnabled(this@MainActivity, on) }
        }
        row.addView(label); row.addView(sw)
        inner.addView(row)
        inner.addView(TextView(this).apply {
            text = "Agents can check the watch, sync its time, and send it a notification. They can't do anything else."
            textSize = 13f; setTextColor(color(R.color.chronix_muted)); setPadding(0, dp(6), 0, 0)
        })
        // Opens the SDK's shared screen: which agent apps may use Chronix, and what they did.
        inner.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Agent apps"
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
            setOnClickListener { AgentTools.openAccessSettings(this@MainActivity) }
        })
        return card(inner)
    }

    // ---------------------------------------------------------------- connect dialog

    private val dialogDevices = linkedMapOf<String, BluetoothDevice>()
    private var dialogAdapter: ArrayAdapter<String>? = null

    @SuppressLint("MissingPermission")
    private fun showConnectDialog() {
        if (!hasPerms()) { ActivityCompat.requestPermissions(this, perms, 1); return }
        dialogDevices.clear()
        dialogAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        addKnownDevicesToDialog()
        startScan()
        AlertDialog.Builder(this)
            .setTitle("Connect to your watch")
            .setAdapter(dialogAdapter) { _, pos ->
                stopScan()
                val d = dialogDevices.values.elementAt(pos)
                Log.ring("Connecting to ${d.address} in the background service")
                ConnectionService.start(this, d.address)
                toast("Connecting…")
            }
            .setNeutralButton("Rescan") { _, _ -> startScan() }
            .setNegativeButton("Close") { _, _ -> stopScan() }
            .setOnDismissListener { stopScan() }
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun addDialogDevice(d: BluetoothDevice, tag: String, extra: String = "") {
        if (dialogDevices.put(d.address, d) == null)
            dialogAdapter?.add("$tag  ${d.name ?: "(no name)"}  ${d.address}$extra")
    }

    @SuppressLint("MissingPermission")
    private fun addKnownDevicesToDialog() {
        val mgr = getSystemService(BluetoothManager::class.java)
        runCatching { mgr.getConnectedDevices(BluetoothProfile.GATT) }.getOrNull()
            ?.forEach { addDialogDevice(it, "● connected") }
        runCatching { bt.bondedDevices }.getOrNull()
            ?.filter { (it.name ?: "").contains("titan", true) }
            ?.forEach { addDialogDevice(it, "paired") }
        getSharedPreferences("chronix", MODE_PRIVATE).getString("address", null)?.let { addr ->
            if (!dialogDevices.containsKey(addr))
                runCatching { bt.getRemoteDevice(addr) }.getOrNull()?.let { addDialogDevice(it, "last used") }
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val d = result.device
            val name = result.scanRecord?.deviceName ?: d.name ?: "(no name)"
            val tag = if (name.contains("titan", true)) "★" else " "
            addDialogDevice(d, tag, "  ${result.rssi} dBm")
        }
    }

    private fun startScan() {
        Log.ring("Scanning 15s for the watch")
        runCatching {
            bt.bluetoothLeScanner?.startScan(null,
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
        }
        main.postDelayed({ stopScan() }, 15_000)
    }

    private fun stopScan() { runCatching { bt.bluetoothLeScanner?.stopScan(scanCallback) } }

    // ---------------------------------------------------------------- connect helpers

    /** Reconnect to the last-used watch in the background, so the home screen shows it live. */
    @SuppressLint("MissingPermission")
    private fun autoConnect() {
        if (WatchState.connected) return
        getSharedPreferences("chronix", MODE_PRIVATE).getString("address", null)?.let { addr ->
            Log.ring("Reconnecting to $addr")
            ConnectionService.start(this, addr)
        }
    }

    @SuppressLint("MissingPermission")
    private fun addKnownDevices() {
        // Kept so the saved address is known to WatchState for the status line.
        getSharedPreferences("chronix", MODE_PRIVATE).getString("address", null)?.let {
            if (WatchState.address == null) WatchState.address = it
        }
    }

    // ---------------------------------------------------------------- small helpers

    private fun card(content: View): MaterialCardView = MaterialCardView(this).apply {
        radius = dp(18).toFloat()
        setCardBackgroundColor(color(R.color.chronix_surface))
        cardElevation = 0f
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
        addView(content)
    }

    private fun sectionLabel(text: String) = TextView(this).apply {
        this.text = text.uppercase()
        textSize = 12f
        setTextColor(color(R.color.chronix_muted))
        letterSpacing = 0.08f
        setPadding(dp(4), dp(6), 0, dp(10))
    }

    private fun action(title: String, subtitle: String, primary: Boolean = false, onClick: () -> Unit): View {
        val style = if (primary) com.google.android.material.R.attr.materialButtonStyle
        else com.google.android.material.R.attr.materialButtonOutlinedStyle
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        inner.addView(TextView(this).apply {
            this.text = title; textSize = 17f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.chronix_text))
        })
        inner.addView(TextView(this).apply {
            this.text = subtitle; textSize = 13f; setTextColor(color(R.color.chronix_muted)); setPadding(0, dp(2), 0, 0)
        })
        val c = MaterialCardView(this).apply {
            radius = dp(16).toFloat()
            setCardBackgroundColor(color(if (primary) R.color.chronix_surface else R.color.chronix_surface))
            cardElevation = 0f
            isClickable = true; isFocusable = true
            if (primary) {
                strokeColor = color(R.color.chronix_accent); strokeWidth = dp(2)
            } else {
                strokeColor = color(R.color.chronix_muted); strokeWidth = dp(1)
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
            addView(inner)
            setOnClickListener { onClick() }
        }
        return c
    }

    private fun color(id: Int) = ContextCompat.getColor(this, id)
    private fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show()

    private val perms: Array<String>
        get() = buildList {
            if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT) }
            else add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()

    private fun hasPerms() = perms.all { ActivityCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    override fun onDestroy() {
        stopScan(); WatchState.unobserve(onState); FaceProgress.unobserve(onFace); super.onDestroy()
    }
}
