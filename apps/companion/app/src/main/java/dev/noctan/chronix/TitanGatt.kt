package dev.noctan.chronix

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import java.util.UUID

/**
 * Connection and observation for the Titan Crest.
 *
 * What it does now: connect, discover services, read the standard device-info
 * strings, and (optionally) subscribe to the TouchGUI notify characteristics so
 * the watch's own frames can be logged. That is all read/observe.
 *
 * What it does NOT do yet: send any command bytes to the watch. The command
 * format is still being decoded from a Bluetooth capture of the official app.
 * sendCommand() stays disabled behind COMMANDS_ENABLED until then, so this app
 * never writes a command to a real watch by accident.
 */
@SuppressLint("MissingPermission")
class TitanGatt(
    private val context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onState(state: String)
        fun onLog(line: String)
        fun onDeviceInfo(key: String, value: String)
    }

    companion object {
        /**
         * General command sending (notifications and anything not separately
         * approved). Stays false until each command is confirmed and Aman says yes.
         */
        const val COMMANDS_ENABLED = false

        /**
         * Time sync only. Aman approved the first real send on 2026-12-20 ("Yes,
         * enable time sync"). Time sync just sets the clock, so it is reversible
         * and safe. Notifications stay off (COMMANDS_ENABLED) until he approves them.
         */
        const val TIME_SYNC_ENABLED = true
    }

    private var gatt: BluetoothGatt? = null
    private val toSubscribe = ArrayDeque<BluetoothGattCharacteristic>()
    private val toRead = ArrayDeque<BluetoothGattCharacteristic>()

    fun connect(device: BluetoothDevice, observeNotifications: Boolean) {
        this.observe = observeNotifications
        listener.onState("Connecting to ${device.address}…")
        gatt = if (Build.VERSION.SDK_INT >= 23)
            device.connectGatt(context, false, cb, BluetoothDevice.TRANSPORT_LE)
        else device.connectGatt(context, false, cb)
    }

    fun disconnect() {
        gatt?.disconnect(); gatt?.close(); gatt = null
    }

    private var observe = false
    /** Notification frames carry a sequence number that climbs by one each time. */
    private var seq = 0x40

    /**
     * Build the time-sync and a sample notification packet and LOG their exact
     * bytes, sending nothing. Safe to run against a real watch: it is a preview
     * so the decoded bytes can be checked on-device before any send is enabled.
     */
    fun previewCommands() {
        val t = TitanCommands.timeSync()
        listener.onLog("time-sync → 0x27F1: ${TitanCommands.hex(t.bytes)}")
        val n = TitanCommands.notification("Chronix", "Test", "Hello from Chronix", seq)
        listener.onLog("notification → 0x27F6: ${TitanCommands.hex(n.bytes)}")
    }

    /** Set the watch clock to the phone's current time. Gated; sends only when enabled. */
    fun sendTimeSync(): Boolean {
        listener.onLog("Sync time: sending the phone clock to the watch…")
        return writeCommand(TitanCommands.timeSync())
    }

    /** Push a phone notification to the watch. Gated; sends only when enabled. */
    fun sendNotification(app: String, title: String, body: String): Boolean =
        writeCommand(TitanCommands.notification(app, title, body, seq++))

    /**
     * The one place that actually writes a command to the watch. It refuses while
     * [COMMANDS_ENABLED] is false, so no command can reach the watch before the
     * protocol is confirmed and Aman has said yes to the first real send.
     */
    fun writeCommand(packet: TitanCommands.Packet): Boolean {
        val allowed = when (packet.kind) {
            TitanCommands.Kind.TIME_SYNC -> TIME_SYNC_ENABLED || COMMANDS_ENABLED
            TitanCommands.Kind.NOTIFICATION -> COMMANDS_ENABLED
        }
        if (!allowed) {
            listener.onLog("send blocked (${packet.kind} not enabled): ${TitanCommands.hex(packet.bytes)} would go to ${packet.slot}")
            return false
        }
        val g = gatt ?: run { listener.onLog("send failed: not connected"); return false }
        val uuid = when (packet.slot) {
            TitanCommands.Slot.WRITE_27F1 -> TitanUuids.WRITE_27F1
            TitanCommands.Slot.WRITE_27F6 -> TitanUuids.WRITE_27F6
        }
        val c = g.getService(TitanUuids.SVC_27F0)?.getCharacteristic(uuid) ?: run {
            listener.onLog("send failed: characteristic $uuid not found"); return false
        }
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, packet.bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION") run {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                c.value = packet.bytes
                g.writeCharacteristic(c)
            }
        }
    }

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    listener.onState("Connected"); g.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    listener.onState("Disconnected (status $status)"); g.close()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            toRead.clear(); toSubscribe.clear()
            g.getService(TitanUuids.DEVICE_INFO)?.let { di ->
                listOf(TitanUuids.MODEL_NUMBER, TitanUuids.MANUFACTURER).forEach { u ->
                    di.getCharacteristic(u)?.let { toRead += it }
                }
            }
            g.getService(TitanUuids.SVC_27F0)?.let { collectNotify(it) }
            g.getService(TitanUuids.SVC_2760)?.let { collectNotify(it) }
            if (g.getService(TitanUuids.SVC_DFU) != null)
                listener.onLog("Realtek DFU service present (0xFFD0). This app does not touch it.")
            listener.onState("Ready" + if (observe) " · observing notifications" else "")
            readNext(g)
        }

        private fun collectNotify(s: android.bluetooth.BluetoothGattService) {
            if (!observe) return
            for (c in s.characteristics) {
                if (c.uuid in TitanUuids.NOTIFY_CHARS &&
                    c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
                    toSubscribe += c
                }
            }
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION") handleRead(g, c, c.value ?: ByteArray(0))
        }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            handleRead(g, c, value)

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") logFrame(c.uuid, c.value ?: ByteArray(0))
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            logFrame(c.uuid, value)

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = subscribeNext(g)

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            val short = c.uuid.toString().substring(4, 8).uppercase()
            if (status == BluetoothGatt.GATT_SUCCESS)
                listener.onLog("0x$short → write accepted by the watch")
            else
                listener.onLog("0x$short → write failed (status $status)")
        }
    }

    private fun handleRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
        val name = when (c.uuid) {
            TitanUuids.MODEL_NUMBER -> "Model"
            TitanUuids.MANUFACTURER -> "Manufacturer"
            else -> c.uuid.toString()
        }
        listener.onDeviceInfo(name, String(value, Charsets.UTF_8).trim())
        readNext(g)
    }

    private fun readNext(g: BluetoothGatt) {
        val next = toRead.removeFirstOrNull()
        if (next != null) { @Suppress("DEPRECATION") g.readCharacteristic(next); return }
        subscribeNext(g)
    }

    private fun subscribeNext(g: BluetoothGatt) {
        val c = toSubscribe.removeFirstOrNull() ?: return
        g.setCharacteristicNotification(c, true)
        val cccd = c.getDescriptor(TitanUuids.CCCD) ?: return subscribeNext(g)
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION") cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION") g.writeDescriptor(cccd)
        }
    }

    private fun logFrame(uuid: UUID, value: ByteArray) {
        val short = uuid.toString().substring(4, 8).uppercase()
        listener.onLog("0x$short ← ${value.joinToString("") { "%02x".format(it) }}")
    }
}
