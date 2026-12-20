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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, buildNotification("Starting…"))
        if (intent?.action == ACTION_SYNC_TIME) {
            val g = gatt
            if (g == null) Log.ring("Connect to the watch first, then tap Sync time")
            else g.sendTimeSync()
            return START_STICKY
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
        if (state.startsWith("Disconnected")) scheduleReconnect()
        else if (state.startsWith("Ready")) retries = 0
    }

    override fun onLog(line: String) { Log.ring(line) }
    override fun onDeviceInfo(key: String, value: String) { Log.ring("$key: $value") }

    private fun scheduleReconnect() {
        val addr = address ?: return
        val delay = minOf(30_000L, 2_000L * (1 shl minOf(retries, 4)))
        retries++
        update("Reconnecting in ${delay / 1000}s…")
        main.postDelayed({ connect(addr) }, delay)
    }

    private fun update(text: String) {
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

    override fun onDestroy() { gatt?.disconnect(); super.onDestroy() }

    companion object {
        const val EXTRA_ADDRESS = "address"
        const val ACTION_SYNC_TIME = "dev.noctan.chronix.SYNC_TIME"
        private const val CHANNEL = "watch"
        private const val PREFS = "chronix"
        private const val KEY_ADDRESS = "address"
        fun start(ctx: Context, address: String) {
            val i = Intent(ctx, ConnectionService::class.java).putExtra(EXTRA_ADDRESS, address)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
        /** Ask the running connection to sync the time. Tapped by the user, never automatic. */
        fun syncTime(ctx: Context) {
            val i = Intent(ctx, ConnectionService::class.java).setAction(ACTION_SYNC_TIME)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}
