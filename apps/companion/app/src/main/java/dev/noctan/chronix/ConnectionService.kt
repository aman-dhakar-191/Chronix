package dev.noctan.chronix

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Foreground service that keeps the watch connection alive and reconnects when
 * it drops. It only connects and observes; it sends no command to the watch.
 * The last watch address is remembered so it can reconnect after a restart.
 */
@SuppressLint("MissingPermission")
class ConnectionService : Service(), TitanGatt.Listener {

    private val main = Handler(Looper.getMainLooper())
    private var gatt: TitanGatt? = null
    private var address: String? = null
    private var retries = 0
    private var lastText = "Chronix"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Keep the foreground notification on the current status, not "Starting…",
        // so an action intent (e.g. forwarding) doesn't reset the visible text.
        startForeground(1, buildNotification(if (intent?.action != null) lastText else "Starting…"))
        intent?.action?.let { action ->
            // Action intents act on the live connection. If there is none (this was
            // started fresh just for the action), stop so we don't leave a foreground
            // service with nothing connected.
            val g = gatt
            when (action) {
                ACTION_SYNC_TIME ->
                    if (g != null) g.sendTimeSync() else Log.ring("Connect to the watch first, then tap Sync time")
                ACTION_SEND_TEST_NOTIFICATION ->
                    if (g != null) g.sendNotification("Chronix test", "Hello from Chronix")
                    else Log.ring("Connect to the watch first, then send a test notification")
                ACTION_FORWARD_NOTIFICATION ->
                    g?.sendNotification(
                        intent.getStringExtra(EXTRA_HEADING) ?: "",
                        intent.getStringExtra(EXTRA_BODY) ?: "",
                        intent.getIntExtra(EXTRA_TYPE, TitanCommands.TYPE_OTHER),
                    )   // dropped silently if not connected
                ACTION_UPLOAD_FACE -> {
                    if (g == null) Log.ring("Connect to the watch first, then upload a face")
                    else {
                        val uri = intent.getStringExtra(EXTRA_URI)?.let { android.net.Uri.parse(it) }
                        val bytes = uri?.let {
                            runCatching { contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }.getOrNull()
                        }
                        if (bytes == null) Log.ring("Face upload: couldn't read the file")
                        else g.startFaceUpload(bytes, slotFor(bytes), photoPreludes(slotFor(bytes)))
                    }
                }
                ACTION_UPLOAD_SAVED -> {
                    if (g == null) Log.ring("Connect to the watch first, then upload the face")
                    else {
                        val bytes = intent.getStringExtra(EXTRA_PATH)?.let {
                            runCatching { java.io.File(it).readBytes() }.getOrNull()
                        }
                        if (bytes == null) Log.ring("Face upload: couldn't read the saved face")
                        else {
                            val slot = slotFor(bytes)
                            Log.ring("Uploading saved face (${bytes.size} bytes)…")
                            g.startFaceUpload(bytes, slot, photoPreludes(slot))
                        }
                    }
                }
                else -> return@let
            }
            if (g == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            return START_NOT_STICKY
        }
        address = intent?.getStringExtra(EXTRA_ADDRESS)
            ?: getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ADDRESS, null)
        address?.let {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ADDRESS, it).apply()
            connect(it)
        } ?: stopSelf()
        return START_STICKY
    }

    private fun connect(addr: String) {
        val adapter = getSystemService(BluetoothManager::class.java).adapter ?: return
        val device = adapter.getRemoteDevice(addr)
        gatt?.disconnect()
        gatt = TitanGatt(this, this).also { it.connect(device, observeNotifications = true) }
    }

    override fun onState(state: String) {
        update(state)
        WatchState.address = address
        WatchState.connected = state.startsWith("Ready")
        if (!WatchState.connected) { WatchState.battery = null }
        WatchState.changed()
        if (state.startsWith("Disconnected")) scheduleReconnect()
        else if (state.startsWith("Ready")) retries = 0
    }

    override fun onLog(line: String) { Log.ring(line) }
    override fun onDeviceInfo(key: String, value: String) { Log.ring("$key: $value") }

    override fun onFaceProgress(percent: Int, done: Boolean) {
        FaceProgress.set(if (done) -1 else percent)
        val nm = getSystemService(NotificationManager::class.java)
        if (done) { nm.cancel(2); return }
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Watch connection", NotificationManager.IMPORTANCE_LOW))
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else
            @Suppress("DEPRECATION") Notification.Builder(this)
        nm.notify(2, b.setContentTitle("Uploading watch face")
            .setContentText("$percent%")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setProgress(100, percent, false).setOngoing(true).build())
    }

    private fun scheduleReconnect() {
        val addr = address ?: return
        val delay = minOf(30_000L, 2_000L * (1 shl minOf(retries, 4)))
        retries++
        update("Reconnecting in ${delay / 1000}s…")
        main.postDelayed({ connect(addr) }, delay)
    }

    private fun update(text: String) {
        lastText = text
        getSystemService(NotificationManager::class.java)
            .notify(1, buildNotification(text))
        Log.ring("· $text")
    }

    private fun buildNotification(text: String): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL, "Watch connection", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else
            @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setContentTitle("Chronix").setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).setOngoing(true).build()
    }

    /**
     * A photo face needs the preset sent three times before it (the official app
     * does this; the photo alone lands black on the watch). The preset comes from
     * the user's own phone (PresetStore), never bundled. Preset uploads need none.
     */
    private fun photoPreludes(slot: Int): List<ByteArray> {
        if (slot != TitanCommands.SLOT_PHOTO) return emptyList()
        val base = PresetStore.read(this)
            ?: run { Log.ring("No preset file set — pick cfg_res.watch in Chronix, or the photo may stay black"); return emptyList() }
        return listOf(base, base, base)
    }

    override fun onDestroy() { gatt?.disconnect(); super.onDestroy() }

    companion object {
        const val EXTRA_ADDRESS = "address"
        const val ACTION_SYNC_TIME = "dev.noctan.chronix.SYNC_TIME"
        const val ACTION_SEND_TEST_NOTIFICATION = "dev.noctan.chronix.TEST_NOTIFICATION"
        const val ACTION_FORWARD_NOTIFICATION = "dev.noctan.chronix.FORWARD_NOTIFICATION"
        const val ACTION_UPLOAD_FACE = "dev.noctan.chronix.UPLOAD_FACE"
        const val ACTION_UPLOAD_SAVED = "dev.noctan.chronix.UPLOAD_SAVED"
        const val EXTRA_PATH = "path"

        /** Pick the watch face slot from the file's magic: "720" = photo, else preset. */
        private fun slotFor(bytes: ByteArray): Int =
            if (bytes.size >= 3 && bytes[0] == '7'.code.toByte() && bytes[1] == '2'.code.toByte() && bytes[2] == '0'.code.toByte())
                TitanCommands.SLOT_PHOTO else TitanCommands.SLOT_PRESET
        const val EXTRA_HEADING = "heading"
        const val EXTRA_BODY = "body"
        const val EXTRA_TYPE = "type"
        const val EXTRA_URI = "uri"
        private const val CHANNEL = "watch"
        private const val PREFS = "chronix"
        private const val KEY_ADDRESS = "address"

        private fun send(ctx: Context, i: Intent) {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
        fun start(ctx: Context, address: String) =
            send(ctx, Intent(ctx, ConnectionService::class.java).putExtra(EXTRA_ADDRESS, address))
        /** Sync the time. Tapped by the user, never automatic. */
        fun syncTime(ctx: Context) =
            send(ctx, Intent(ctx, ConnectionService::class.java).setAction(ACTION_SYNC_TIME))
        /** Send the decoded test notification. Tapped by the user. */
        fun sendTestNotification(ctx: Context) =
            send(ctx, Intent(ctx, ConnectionService::class.java).setAction(ACTION_SEND_TEST_NOTIFICATION))
        /** Forward a phone notification the user chose to mirror to the watch. */
        fun forwardNotification(ctx: Context, heading: String, body: String, type: Int = TitanCommands.TYPE_OTHER) =
            send(ctx, Intent(ctx, ConnectionService::class.java).setAction(ACTION_FORWARD_NOTIFICATION)
                .putExtra(EXTRA_HEADING, heading).putExtra(EXTRA_BODY, body).putExtra(EXTRA_TYPE, type))
        /** Upload a watch-face file the user picked. Gated; does nothing until enabled. */
        fun uploadFace(ctx: Context, uri: android.net.Uri) =
            send(ctx, Intent(ctx, ConnectionService::class.java).setAction(ACTION_UPLOAD_FACE)
                .putExtra(EXTRA_URI, uri.toString()))
        /** Upload a face already saved on the phone (built earlier). Reads a private file. */
        fun uploadSavedFace(ctx: Context, path: String) =
            send(ctx, Intent(ctx, ConnectionService::class.java).setAction(ACTION_UPLOAD_SAVED)
                .putExtra(EXTRA_PATH, path))
    }
}
