package dev.noctan.chronix

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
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
        /** Flip to true only once the command protocol is confirmed from the snoop log. */
        const val COMMANDS_ENABLED = false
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

    /**
     * Placeholder for the future command path. It refuses until the protocol is
     * confirmed, so no command can reach the watch before it is understood.
     */
    fun sendCommand(payload: ByteArray): Boolean {
        if (!COMMANDS_ENABLED) {
            listener.onLog("sendCommand blocked: command protocol not confirmed yet (${payload.size} bytes withheld)")
            return false
        }
        return false // wired up once the protocol is decoded
    }

    private var observe = false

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
