package dev.noctan.titanwatch

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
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

    /**
     * Connect and list services, read-only.
     *
     * autoConnect=false is for a device you can see in a scan (connect now).
     * autoConnect=true is for connecting by address to a device that is not in
     * the scan list: the system waits and latches on the next time the device
     * is connectable. Useful for a watch whose Bluetooth only comes up briefly.
     */
    fun inspect(device: BluetoothDevice, autoConnect: Boolean = false) {
        report.clear()
        line("Device: ${device.name ?: "(no name)"}  ${device.address}")
        if (autoConnect) line("Waiting to connect (will latch when the watch next appears)…")
        gatt = if (Build.VERSION.SDK_INT >= 23)
            device.connectGatt(context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
        else device.connectGatt(context, autoConnect, callback)
    }

    fun close() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }

    private fun line(s: String) { report.appendLine(s); log(s) }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                line("Connected, discovering services…")
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                line("Disconnected (status $status)")
                g.close()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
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
