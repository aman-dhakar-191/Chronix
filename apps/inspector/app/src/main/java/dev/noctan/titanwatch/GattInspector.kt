package dev.noctan.titanwatch

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.ArrayDeque
import java.util.UUID

/**
 * Read-only GATT inspector.
 *
 * It connects, lists every service and characteristic, and reads only a short
 * allow-list of standard, harmless characteristics (battery level and device
 * information strings). It never writes a characteristic or descriptor, never
 * enables notifications and never bonds. Keep it that way: a check in the
 * README greps this file for write calls.
 */
@SuppressLint("MissingPermission")
class GattInspector(
    private val context: Context,
    private val log: (String) -> Unit,
    private val onDone: (String) -> Unit,
) {
    companion object {
        private fun std(hex: String): UUID = UUID.fromString("0000$hex-0000-1000-8000-00805f9b34fb")
        val BATTERY_LEVEL: UUID = std("2a19")
        /** The only characteristics this app will ever read. */
        val SAFE_READS: Set<UUID> = setOf(
            std("2a19"), // Battery Level
            std("2a29"), // Manufacturer Name
            std("2a24"), // Model Number
            std("2a26"), // Firmware Revision
            std("2a27"), // Hardware Revision
            std("2a28"), // Software Revision
            std("2a00"), // Device Name
        )
    }

    private var gatt: BluetoothGatt? = null
    private val report = StringBuilder()
    private val pendingReads = ArrayDeque<BluetoothGattCharacteristic>()

    private val handler = Handler(Looper.getMainLooper())
    private var target: BluetoothDevice? = null
    private var autoConn = false
    private var startMs = 0L
    private var retryUntilMs = 0L   // 0 = no retry
    private var attempts = 0
    private var discovered = false
    private var mtuAnswered = false
    private var discoveryStarted = false

    /** Seconds since this inspection started, for timing the connect window. */
    private fun stamp(): String = "[+%.1fs]".format((SystemClock.elapsedRealtime() - startMs) / 1000.0)

    /**
     * Connect and list services, read-only.
     *
     * autoConnect=false is for a device you can see in a scan (connect now).
     * autoConnect=true is for connecting by address to a device that is not in
     * the scan list: the system waits and latches on the next time the device
     * is connectable. Useful for a watch whose Bluetooth only comes up briefly.
     *
     * retryForMs>0 keeps re-connecting after each drop until that budget runs
     * out or services are discovered. Every connect and drop is timestamped so
     * we can measure how long the watch's radio window stays up. Still read-only.
     */
    fun inspect(device: BluetoothDevice, autoConnect: Boolean = false, retryForMs: Long = 0L) {
        report.clear()
        target = device
        autoConn = autoConnect
        startMs = SystemClock.elapsedRealtime()
        retryUntilMs = if (retryForMs > 0) startMs + retryForMs else 0L
        attempts = 0
        discovered = false
        line("Device: ${device.name ?: "(no name)"}  ${device.address}")
        if (retryForMs > 0) line("Retrying read-only for ${retryForMs / 1000}s, timing each connect/drop…")
        else if (autoConnect) line("Waiting to connect (will latch when the watch next appears)…")
        connectOnce()
    }

    private fun connectOnce() {
        val device = target ?: return
        attempts++
        line("${stamp()} connect attempt $attempts…")
        gatt = if (Build.VERSION.SDK_INT >= 23)
            device.connectGatt(context, autoConn, callback, BluetoothDevice.TRANSPORT_LE)
        else device.connectGatt(context, autoConn, callback)
    }

    fun close() {
        retryUntilMs = 0L
        handler.removeCallbacksAndMessages(null)
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }

    private fun line(s: String) { report.appendLine(s); log(s) }

    /** Clear Android's cached GATT database for this device (hidden refresh()). Read-only. */
    private fun refreshCache(g: BluetoothGatt): Boolean = try {
        (g.javaClass.getMethod("refresh").invoke(g) as? Boolean) ?: false
    } catch (e: Exception) { false }

    /** Kick service discovery now and re-issue it a few times inside the connection window. */
    private fun scheduleDiscovery(g: BluetoothGatt, attempt: Int) {
        if (discovered || gatt !== g) return
        line("${stamp()} discovery request ${attempt + 1}")
        val ok = g.discoverServices()
        if (!ok) line("${stamp()} discoverServices() returned false")
        if (attempt < 4) handler.postDelayed({ scheduleDiscovery(g, attempt + 1) }, 3000)
    }

    private fun beginDiscovery(g: BluetoothGatt) {
        if (discoveryStarted || discovered || gatt !== g) return
        discoveryStarted = true
        val refreshed = refreshCache(g)
        line("${stamp()} Cleared GATT cache: $refreshed. Discovering services…")
        scheduleDiscovery(g, 0)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            mtuAnswered = true
            line("${stamp()} MTU reply: $mtu (status $status) — the watch answered at the ATT level. Discovering…")
            beginDiscovery(g)
        }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                line("${stamp()} Connected (status $status).")
                runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                mtuAnswered = false
                discoveryStarted = false
                // First test whether the watch's host answers ANYTHING at the ATT level:
                // an MTU exchange. If it replies, the command processor is alive and we
                // discover. If it never replies, the host is hung (radio up, app frozen).
                line("${stamp()} Testing if the watch answers (MTU exchange)…")
                val asked = runCatching { g.requestMtu(247) }.getOrDefault(false)
                if (!asked) { line("${stamp()} requestMtu not accepted; going to discovery"); beginDiscovery(g) }
                else handler.postDelayed({
                    if (!mtuAnswered && gatt === g && !discovered) {
                        line("${stamp()} No MTU reply after 4s — the watch's command processor isn't answering. Trying discovery anyway…")
                        beginDiscovery(g)
                    }
                }, 4000)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                line("${stamp()} Disconnected (status $status)")
                g.close()
                if (gatt === g) gatt = null
                // Retry while there is budget left and we have not finished a scan.
                if (!discovered && retryUntilMs > 0 && SystemClock.elapsedRealtime() < retryUntilMs) {
                    handler.postDelayed({ connectOnce() }, 400)
                } else if (!discovered) {
                    if (retryUntilMs > 0)
                        line("${stamp()} Gave up after $attempts attempts. The watch never stayed up long enough to read its services.")
                    onDone(report.toString())
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            discovered = true   // got a usable window: stop retrying
            retryUntilMs = 0L
            line("${stamp()} Services discovered (status $status):")
            val allUuids = mutableListOf<UUID>()
            for (s in g.services) {
                allUuids += s.uuid
                line("Service ${VendorFingerprint.name(s.uuid)}")
                for (c in s.characteristics) {
                    allUuids += c.uuid
                    line("  Char ${VendorFingerprint.name(c.uuid)}  [${props(c.properties)}]")
                    if (c.uuid in SAFE_READS &&
                        c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
                        pendingReads += c
                    }
                }
            }
            line("")
            val matches = VendorFingerprint.match(allUuids)
            if (matches.isEmpty()) line("Vendor guess: no known SDK matched. Share this dump.")
            for (m in matches) {
                line("Vendor guess: ${m.label}")
                line("  why: ${m.evidence}")
                line("  seen: ${m.uuids.joinToString()}")
            }
            line("")
            readNext(g)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            // On Android 13+ the framework calls both callbacks; handle it once.
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION") handleRead(g, c, c.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int,
        ) = handleRead(g, c, value, status)
    }

    private fun handleRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
        val name = VendorFingerprint.name(c.uuid)
        if (status != BluetoothGatt.GATT_SUCCESS) {
            line("$name: read failed ($status)")
        } else if (c.uuid == BATTERY_LEVEL) {
            line("$name: ${value.firstOrNull()?.toInt()?.and(0xFF) ?: "?"}%")
        } else {
            line("$name: ${String(value, Charsets.UTF_8).trim()}  (${value.toHex()})")
        }
        readNext(g)
    }

    private fun readNext(g: BluetoothGatt) {
        val next = pendingReads.pollFirst()
        if (next == null) {
            line("Done. Nothing was written to the watch.")
            onDone(report.toString())
            return
        }
        // Defence in depth: refuse anything outside the allow-list.
        require(next.uuid in SAFE_READS)
        @Suppress("DEPRECATION") g.readCharacteristic(next)
    }

    private fun props(p: Int): String = buildList {
        if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("read")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("write")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("write-nr")
        if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("notify")
        if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("indicate")
    }.joinToString(",")

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
