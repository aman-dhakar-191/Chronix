package dev.noctan.chronix

import java.util.UUID

/**
 * Bluetooth UUIDs for the Titan Crest (TouchGUI platform, Realtek-based chip),
 * taken from the watch's own service dump (model Titan_90197, "lark").
 *
 * The command channel is 0x27F0 / 0x2760. Firmware updates use a separate
 * Realtek DFU service (0xFFD0) that this app never touches.
 */
object TitanUuids {
    private fun u(hex: String) = UUID.fromString("0000$hex-0000-1000-8000-00805f9b34fb")
    val CCCD: UUID = u("2902")

    // Standard, read-only
    val DEVICE_INFO: UUID = u("180a")
    val MODEL_NUMBER: UUID = u("2a24")
    val MANUFACTURER: UUID = u("2a29")
    val DEVICE_NAME: UUID = u("2a00")

    // TouchGUI command/data channel (confirmed from the watch)
    val SVC_27F0: UUID = u("27f0")
    val WRITE_27F6: UUID = u("27f6")   // command write
    val NOTIFY_27F7: UUID = u("27f7")  // command notify
    val WRITE_27F1: UUID = u("27f1")
    val NOTIFY_27F2: UUID = u("27f2")

    val SVC_2760: UUID = u("2760")
    val WRITE_2761: UUID = u("2761")
    val NOTIFY_2762: UUID = u("2762")

    // Realtek DFU — firmware update. Off-limits for this app.
    val SVC_DFU: UUID = u("ffd0")

    /** Notify characteristics we observe (read-only). */
    val NOTIFY_CHARS: Set<UUID> = setOf(NOTIFY_27F7, NOTIFY_27F2, NOTIFY_2762, u("2763"), u("2764"))
    /** Command-write characteristics. Writing here waits for the decoded protocol. */
    val WRITE_CHARS: Set<UUID> = setOf(WRITE_27F6, WRITE_27F1, WRITE_2761, u("2763"))
}
