package dev.noctan.chronix

import java.util.Calendar

/**
 * Builds the exact command bytes the Titan Crest understands.
 *
 * Every layout here was read straight out of a Bluetooth HCI capture of the
 * official Titan app doing the real thing (syncing the time, pushing a phone
 * notification). Nothing in this file talks to the watch — these functions only
 * assemble byte arrays. [TitanGatt] decides whether to send them, and only for
 * the kinds of send Aman has switched on (time sync, notifications).
 *
 * ── Learning notes (read alongside the project doc) ──────────────────────────
 * The watch speaks two shapes of packet, on two different write slots:
 *
 *   1. Time set  → written plain to characteristic 0x27F1. A short packet with
 *      no checksum: an opcode, the date, the time of day, and a fixed tail.
 *
 *   2. Notification → written to characteristic 0x27F6, wrapped in a little
 *      "frame" that starts with the marker bytes DA AD DA AD, carries a length
 *      and a sequence number, and ends in a 2-byte checksum. The same frame
 *      carries other structured records (profile, quick replies); we only build
 *      notifications from it for v1.
 *
 * Confidence: the time packet and the DA-AD frame + checksum are [Certain] (the
 * builder reproduces captured packets byte-for-byte, and the checksum round-trips
 * against every captured frame). The precise trailing fields of a *call*-type
 * notification are still being confirmed, which is one more reason the first real
 * send waits for Aman's explicit go-ahead.
 */
object TitanCommands {

    // ── Checksum ─────────────────────────────────────────────────────────────
    /**
     * CRC-16/CCITT-FALSE: polynomial 0x1021, starting value 0xFFFF, no bit
     * reflection, no final XOR. This is the exact variant the watch uses; it was
     * found by trying the common CRC-16 variants against captured frames until
     * one matched them all.
     */
    fun crc16Ccitt(data: ByteArray, from: Int = 0, to: Int = data.size): Int {
        var crc = 0xFFFF
        for (i in from until to) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF
                      else (crc shl 1) and 0xFFFF
            }
        }
        return crc and 0xFFFF
    }

    private fun u16le(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
    private fun u32le(v: Int) = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    /** Which characteristic a built packet must be written to. */
    enum class Slot { WRITE_27F1, WRITE_27F6 }

    /** What a packet is for, so each kind can be gated separately. */
    enum class Kind { TIME_SYNC, NOTIFICATION, FACE }

    /** A packet ready to send: what it is, the bytes, and the slot they belong on. */
    data class Packet(val kind: Kind, val slot: Slot, val bytes: ByteArray)

    // ── 1. Time set (0x27F1) ──────────────────────────────────────────────────
    /**
     * Captured example (20 Dec 2026, 00:26:48):
     *   03 01 | EA 07 | 0C | 15 | 00 1A 30 | 00 00 00 00 00 | 4A 01
     *   opcode  year    mon  day   h  m  s     (five zero bytes)  tail
     *
     * The year is little-endian (0x07EA = 2026). Month and day are single bytes.
     * Then hour, minute, second. The five zero bytes were always zero in the
     * capture (likely weekday / timezone the app left at 0); we send them as 0 so
     * the packet matches the app. The 4A 01 tail was identical in every capture.
     * There is no checksum on this slot.
     */
    fun timeSync(cal: Calendar = Calendar.getInstance()): Packet {
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1          // Calendar months are 0-based
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val second = cal.get(Calendar.SECOND)
        val bytes = byteArrayOf(0x03, 0x01) +
            u16le(year) +
            byteArrayOf(month.toByte(), day.toByte(), hour.toByte(), minute.toByte(), second.toByte()) +
            byteArrayOf(0, 0, 0, 0, 0) +
            byteArrayOf(0x4A, 0x01)
        return Packet(Kind.TIME_SYNC, Slot.WRITE_27F1, bytes)
    }

    // ── 2. Notification (0x27F6, DA-AD frame) ──────────────────────────────────
    /**
     * App-type byte (frame offset 17). The watch shows a built-in icon per type.
     * The official app sends a different value per source app; the full list lives
     * in the Titan app and isn't decoded yet. What the captures proved:
     *   0x08  SMS / Messages  (captured: an SMS "Aman dhaker / Hi")
     *   0xFF  Other APP       (captured: an app the Titan app didn't recognise)
     * Unknown apps fall back to 0xFF, exactly as the official app does. See
     * [WatchAppTypes] for the package→type lookup.
     */
    const val TYPE_OTHER = 0xFF
    const val TYPE_SMS = 0x08

    /**
     * Wrap a body in the watch's DA-AD frame.
     *
     *   33 | DA AD DA AD 01 | LEN | CHAN | SEQ | body | CRC
     *
     * LEN is a little-endian length of everything from DA AD DA AD up to (not
     * including) the checksum — i.e. the whole frame minus the leading 33 and the
     * 2 checksum bytes. The checksum (crc16Ccitt) is taken over that same span
     * and appended little-endian. SEQ climbs by one per frame the app sends.
     */
    private fun frame(channel: Int, seq: Int, body: ByteArray): ByteArray {
        // inner = DA AD DA AD | 01 | LEN(placeholder) | CHAN | SEQ | body
        val head = byteArrayOf(0xDA.toByte(), 0xAD.toByte(), 0xDA.toByte(), 0xAD.toByte(), 0x01)
        val inner = head + u16le(0) + u16le(channel) + u16le(seq) + body
        val len = inner.size                              // LEN counts the whole inner span
        // write the real LEN into the two bytes right after the 0x01
        inner[5] = (len and 0xFF).toByte()
        inner[6] = ((len shr 8) and 0xFF).toByte()
        val crc = crc16Ccitt(inner)
        return byteArrayOf(0x33) + inner + u16le(crc)
    }

    /**
     * A phone notification pushed to the watch.
     *
     * Channel 0x0B carries app records. The body is:
     *   00 00 | 01 01 01 | TYPE | 00 00 | <field> 00 <field> 00 <field>
     * where each field is a little-endian 4-byte length then its UTF-8 bytes, and
     * a single 0x00 separates one field from the next (there is NO 0x00 after the
     * last field). The three fields are [heading, heading, body] — the official
     * app sends the heading twice, then the body. Getting the separators wrong is
     * what made an earlier build show only the first word.
     *
     * `type` is the app-type byte (see [TYPE_OTHER]/[TYPE_SMS]); it picks the icon
     * the watch shows. It defaults to "Other APP" so an unmapped app still gets
     * through, which is how the official app behaves for apps it doesn't know.
     *
     * Verified: this builder reproduces captured notification frames byte-for-byte.
     */
    fun notification(heading: String, body: String, seq: Int, type: Int = TYPE_OTHER): Packet {
        fun field(s: String): ByteArray {
            val b = s.toByteArray(Charsets.UTF_8)
            return u32le(b.size) + b
        }
        val sep = byteArrayOf(0x00)
        val fields = field(heading) + sep + field(heading) + sep + field(body)
        val payload = byteArrayOf(0x00, 0x00, 0x01, 0x01, 0x01, type.toByte(), 0x00, 0x00) + fields
        return Packet(Kind.NOTIFICATION, Slot.WRITE_27F6, frame(channel = 0x0B, seq = seq, body = payload))
    }

    // ── 3. Watch-face upload (0x27F6, "d1" sequence) ───────────────────────────
    // A face is one file sent as: start (name + size), begin, many data blocks,
    // then end (a byte-sum and the MD5). Decoded from a capture of the official
    // app installing a face; the end packet's two checks were verified against the
    // captured file. The target name is always "cfg_res.watch" (the custom-face
    // slot). The 0x13 after d1 01 and the 0x0a after d1 05 were constant in the
    // capture, so they are sent verbatim.
    private const val FACE_SLOT_NAME = "cfg_res.watch"

    /** First packet: names the file and its total size. */
    fun faceStart(fileSize: Int): Packet {
        val bytes = byteArrayOf(0xD1.toByte(), 0x01, 0x13) + u32le(fileSize) + byteArrayOf(0x00) +
            FACE_SLOT_NAME.toByteArray(Charsets.US_ASCII)
        return Packet(Kind.FACE, Slot.WRITE_27F6, bytes)
    }

    /** Second packet: begin the data stream. */
    fun faceBegin(): Packet = Packet(Kind.FACE, Slot.WRITE_27F6, byteArrayOf(0xD1.toByte(), 0x05, 0x0A))

    /** A block of file bytes (chunk sized to the connection's MTU by the caller). */
    fun faceData(chunk: ByteArray): Packet =
        Packet(Kind.FACE, Slot.WRITE_27F6, byteArrayOf(0xD1.toByte(), 0x02, 0x00) + chunk)

    // The install is bracketed by control packets on the small slot (0x27F1):
    //   03 e4 02 ...            prepare
    //   03 e4 01 ... + size     begin  (puts the watch in install mode / shows its screen)
    //   <d1 file transfer>
    //   03 e4 03 ... + size     apply  (switches the watch to the new face)
    // Decoded from the official app's capture; without the apply the file lands
    // but the watch keeps the old face.
    //
    // The 4th byte is the face slot/kind. A preset (.watch file) uses 0x01 and
    // carries the file size in the begin/apply tail. A photo face uses 0x03 and
    // leaves the size 0 there (the start packet carries the real size). Both were
    // read from captures of the official app.
    const val SLOT_PRESET = 0x01
    const val SLOT_PHOTO = 0x03
    private fun installCtl(phase: Int, slot: Int, size: Int?): Packet {
        val head = byteArrayOf(0x03, 0xE4.toByte(), phase.toByte(), slot.toByte(), 0x00, 0x00, 0x00)
        val tail = if (size == null) ByteArray(0)
                   else byteArrayOf(slot.toByte()) + u32le(size) + byteArrayOf(0, 0, 0, 0, 0, 0)
        return Packet(Kind.FACE, Slot.WRITE_27F1, head + tail)
    }
    fun faceInstallPrepare(slot: Int = SLOT_PRESET): Packet = installCtl(0x02, slot, null)
    fun faceInstallBegin(size: Int, slot: Int = SLOT_PRESET): Packet = installCtl(0x01, slot, size)
    fun faceInstallApply(size: Int, slot: Int = SLOT_PRESET): Packet = installCtl(0x03, slot, size)

    /** Last packet: a little-endian sum of every file byte, then the MD5 as text. */
    fun faceEnd(file: ByteArray): Packet {
        var sum = 0
        for (b in file) sum += (b.toInt() and 0xFF)
        val md5 = java.security.MessageDigest.getInstance("MD5").digest(file)
            .joinToString("") { "%02x".format(it) }
        val bytes = byteArrayOf(0xD1.toByte(), 0x03) + u32le(sum) + md5.toByteArray(Charsets.US_ASCII)
        return Packet(Kind.FACE, Slot.WRITE_27F6, bytes)
    }

    /** Hex string for a packet, so the UI can show the exact bytes without sending them. */
    fun hex(bytes: ByteArray): String = bytes.joinToString(" ") { "%02X".format(it) }
}
