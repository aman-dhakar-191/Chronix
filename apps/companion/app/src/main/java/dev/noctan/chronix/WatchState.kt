package dev.noctan.chronix

/**
 * The latest known state of the watch, shared across the app (the home screen and
 * the Agent Bridge tools both read it). Updated by the connection service and by
 * the frame parser in [TitanGatt].
 */
object WatchState {
    @Volatile var connected: Boolean = false
    @Volatile var address: String? = null
    @Volatile var model: String? = null        // e.g. "lark" (Titan Crest board)
    @Volatile var firmware: String? = null      // e.g. "3.1.11"
    @Volatile var battery: Int? = null          // percent, best-effort

    private val observers = mutableListOf<() -> Unit>()

    @Synchronized fun observe(cb: () -> Unit) { observers += cb; cb() }
    @Synchronized fun unobserve(cb: () -> Unit) { observers -= cb }
    @Synchronized fun changed() { observers.toList().forEach { it() } }

    /**
     * Pull firmware and battery out of a watch status frame (notify 0x27F7).
     * Firmware arrives as `02 11 … <ascii>` and battery as a byte in the `02 01 …`
     * frame. Decoded from the official app's traffic; battery is best-effort.
     */
    fun onNotifyFrame(value: ByteArray) {
        if (value.size < 3) return
        if (value[0] == 0x02.toByte()) {
            when (value[1]) {
                0x11.toByte() -> asciiTail(value)?.let { if (it.matches(Regex("""[0-9.]{3,}"""))) { firmware = it; changed() } }
                0x01.toByte() -> if (value.size >= 8) { value[7].toInt().and(0xFF).let { if (it in 1..100) { battery = it; changed() } } }
            }
        }
    }

    private fun asciiTail(v: ByteArray): String? {
        val sb = StringBuilder()
        for (i in 2 until v.size) { val c = v[i].toInt() and 0xFF; if (c in 32..126) sb.append(c.toChar()) }
        return sb.toString().trim().ifEmpty { null }
    }
}
