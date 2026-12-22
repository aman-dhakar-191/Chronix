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
import android.os.Handler
import android.os.Looper
import java.util.UUID

/**
 * Connection and observation for the Titan Crest.
 *
 * What it does: connect, discover services, read the standard device-info
 * strings, subscribe to the TouchGUI notify characteristics to log the watch's
 * own frames, and send the commands Aman has approved — time sync and
 * notifications — through writeCommand(), which gates each kind of send.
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
        /** Face-upload progress, 0..100; done=true on finish (success or failure). */
        fun onFaceProgress(percent: Int, done: Boolean) {}
    }

    companion object {
        /**
         * Each kind of send is turned on only once its bytes are confirmed and Aman
         * has said yes to it. Time sync: approved 2026-12-20, verified on the watch.
         * Notifications: approved 2026-12-20. Even with sending on, a phone
         * notification only reaches the watch when the user switches forwarding on
         * and picks the apps (see NotificationSettingsActivity) — so nothing is
         * forwarded by default.
         */
        const val TIME_SYNC_ENABLED = true
        const val NOTIFICATIONS_ENABLED = true

        /**
         * Watch-face upload. Approved by Aman on 2026-12-20 ("Yes, switch it on").
         * Even on, it only runs when the user taps "Upload a face" and picks a .watch
         * file — nothing uploads automatically. A face is replaceable, so a bad one
         * can be undone by picking a preset again in the Titan app.
         */
        const val FACE_UPLOAD_ENABLED = true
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
    /** Negotiated ATT MTU; drives the face-upload block size. Starts at the BLE default. */
    private var mtu = 23
    private val faceQueue = ArrayDeque<TitanCommands.Packet>()
    private var uploading = false
    private var faceDataTotal = 0
    private var faceDataSent = 0
    private var lastFaceWrite: TitanCommands.Packet? = null
    private val main = Handler(Looper.getMainLooper())

    /**
     * Build the time-sync and a sample notification packet and LOG their exact
     * bytes, sending nothing. Safe to run against a real watch: it is a preview
     * so the decoded bytes can be checked on-device before any send is enabled.
     */
    fun previewCommands() {
        val t = TitanCommands.timeSync()
        listener.onLog("time-sync → 0x27F1: ${TitanCommands.hex(t.bytes)}")
        val n = TitanCommands.notification("Chronix test", "Hello from Chronix", seq)
        listener.onLog("notification → 0x27F6: ${TitanCommands.hex(n.bytes)}")
    }

    /** Set the watch clock to the phone's current time. Gated; sends only when enabled. */
    fun sendTimeSync(): Boolean {
        listener.onLog("Sync time: sending the phone clock to the watch…")
        return writeCommand(TitanCommands.timeSync())
    }

    /** Push a phone notification to the watch. Gated; sends only when enabled. */
    fun sendNotification(heading: String, body: String, type: Int = TitanCommands.TYPE_OTHER): Boolean =
        writeCommand(TitanCommands.notification(heading, body, seq++, type))

    /**
     * The one place that actually writes a command to the watch. It refuses any
     * kind of send that is not switched on (TIME_SYNC_ENABLED / NOTIFICATIONS_ENABLED),
     * so only the commands Aman has approved can reach the watch.
     */
    private fun allowed(kind: TitanCommands.Kind): Boolean = when (kind) {
        TitanCommands.Kind.TIME_SYNC -> TIME_SYNC_ENABLED
        TitanCommands.Kind.NOTIFICATION -> NOTIFICATIONS_ENABLED
        TitanCommands.Kind.FACE -> FACE_UPLOAD_ENABLED
    }

    fun writeCommand(packet: TitanCommands.Packet): Boolean {
        if (!allowed(packet.kind)) {
            listener.onLog("send blocked (${packet.kind} not enabled): ${TitanCommands.hex(packet.bytes)} would go to ${packet.slot}")
            return false
        }
        return rawWrite(packet)
    }

    /** The actual GATT write, no gate. Used by writeCommand and the face pump. */
    private fun rawWrite(packet: TitanCommands.Packet): Boolean {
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

    /**
     * Upload a watch-face file (a .watch package). Gated: refuses until
     * [FACE_UPLOAD_ENABLED] and Aman's yes. It splits the file into MTU-sized
     * blocks and sends start → begin → blocks → end, one write at a time (each
     * block waits for the watch's write confirmation, which paces the transfer).
     */
    /**
     * Upload a face. [preludes] are other face files sent (to the preset slot)
     * before the main one. The official Titan app, installing a photo face, first
     * re-sends the current preset three times and only then the photo; sending the
     * photo alone leaves it black on the watch, so a photo upload passes those
     * three preset transfers here to match the app exactly.
     */
    fun startFaceUpload(
        file: ByteArray,
        slot: Int = TitanCommands.SLOT_PRESET,
        preludes: List<ByteArray> = emptyList(),
    ): Boolean {
        if (!FACE_UPLOAD_ENABLED) {
            listener.onLog("face upload not enabled yet (${file.size} bytes withheld)"); return false
        }
        if (gatt == null) { listener.onLog("Connect to the watch first, then upload a face"); return false }
        if (uploading) { listener.onLog("A face upload is already running"); return false }
        faceQueue.clear()
        for (p in preludes) enqueueTransfer(p, TitanCommands.SLOT_PRESET)
        enqueueTransfer(file, slot)
        faceDataTotal = faceQueue.count { it.bytes.size >= 2 && it.bytes[0] == 0xD1.toByte() && it.bytes[1] == 0x02.toByte() }
        faceDataSent = 0
        uploading = true
        val extra = if (preludes.isEmpty()) "" else " (after ${preludes.size} base transfers)"
        listener.onLog("Face upload: ${file.size} bytes in $faceDataTotal blocks$extra…")
        listener.onFaceProgress(0, false)
        pumpFace()
        return true
    }

    /** Queue one full file transfer: install control, the file blocks, then apply. */
    private fun enqueueTransfer(file: ByteArray, slot: Int) {
        // A preset carries the file size in the control packets; a photo face
        // leaves it 0 there (the start packet has it), matching the official app.
        val ctlSize = if (slot == TitanCommands.SLOT_PHOTO) 0 else file.size
        val chunk = (mtu - 6).coerceIn(20, 241)     // 3 bytes ATT header + 3 bytes d1 header
        faceQueue += TitanCommands.faceInstallPrepare(slot)
        faceQueue += TitanCommands.faceInstallBegin(ctlSize, slot)
        faceQueue += TitanCommands.faceStart(file.size)
        faceQueue += TitanCommands.faceBegin()
        var off = 0
        while (off < file.size) {
            val end = minOf(off + chunk, file.size)
            faceQueue += TitanCommands.faceData(file.copyOfRange(off, end)); off = end
        }
        faceQueue += TitanCommands.faceEnd(file)
        faceQueue += TitanCommands.faceInstallApply(ctlSize, slot)
    }

    private fun pumpFace() {
        val next = faceQueue.removeFirstOrNull()
        if (next == null) {
            uploading = false
            listener.onFaceProgress(100, true)
            listener.onLog("Face upload: sent and applied")
            return
        }
        lastFaceWrite = next
        if (!rawWrite(next)) {
            uploading = false; faceQueue.clear()
            listener.onFaceProgress(faceProgressPercent(), true)
            listener.onLog("Face upload failed to write")
            return
        }
        if (next.bytes.size >= 2 && next.bytes[0] == 0xD1.toByte() && next.bytes[1] == 0x02.toByte()) {
            faceDataSent++
            listener.onFaceProgress(faceProgressPercent(), false)
        }
    }

    // Is a packet the end-of-file marker (d1 03), or the "apply" control (03 e4 03)?
    private fun isFaceEnd(p: TitanCommands.Packet?) =
        p != null && p.bytes.size >= 2 && p.bytes[0] == 0xD1.toByte() && p.bytes[1] == 0x03.toByte()
    private fun isFaceApply(p: TitanCommands.Packet?) =
        p != null && p.bytes.size >= 3 && p.bytes[0] == 0x03.toByte() && p.bytes[1] == 0xE4.toByte() && p.bytes[2] == 0x03.toByte()

    /**
     * How long to pause after a write before sending the next one. Within a file
     * the watch keeps up block-to-block, but after the end marker it verifies the
     * file, and after "apply" it installs the face — both take a moment. Sending a
     * photo was four installs back to back (preset ×3, then the photo) and they
     * trod on each other, leaving a garbled face. Pausing here lets each finish,
     * matching the gaps the official app leaves.
     */
    private fun pauseAfter(p: TitanCommands.Packet?): Long = when {
        isFaceApply(p) -> 1500L   // let the watch finish installing before the next transfer
        isFaceEnd(p) -> 700L      // let the watch verify the file before "apply"
        else -> 0L
    }

    private fun faceProgressPercent(): Int =
        if (faceDataTotal == 0) 0 else (faceDataSent * 100 / faceDataTotal).coerceIn(0, 100)

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    listener.onState("Connected")
                    g.requestMtu(247)   // bigger writes for face upload; discovery runs regardless
                    g.discoverServices()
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

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (uploading) {                       // face upload: pump the next block, or stop on error
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val pause = pauseAfter(lastFaceWrite)   // let the watch finish an install before the next
                    if (pause > 0) main.postDelayed({ pumpFace() }, pause) else pumpFace()
                } else { uploading = false; faceQueue.clear(); listener.onLog("Face upload stopped (write failed, status $status)") }
                return
            }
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
        val text = String(value, Charsets.UTF_8).trim()
        if (c.uuid == TitanUuids.MODEL_NUMBER) { WatchState.model = text; WatchState.changed() }
        listener.onDeviceInfo(name, text)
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
        if (uuid == TitanUuids.NOTIFY_27F7) WatchState.onNotifyFrame(value)   // pull battery/firmware
        val short = uuid.toString().substring(4, 8).uppercase()
        listener.onLog("0x$short ← ${value.joinToString("") { "%02x".format(it) }}")
    }
}
