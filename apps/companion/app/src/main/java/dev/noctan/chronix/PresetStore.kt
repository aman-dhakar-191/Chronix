package dev.noctan.chronix

import android.content.Context
import java.io.File

/**
 * Holds the watch's own preset face file (cfg_res.watch), which the user picks
 * once from their phone. A photo face needs this sent to the watch three times
 * before the photo (that's what the official app does; without it the photo lands
 * black). It is the watch maker's file, so it is never bundled in the app or put
 * in the repo — it only ever lives here, in the app's private storage, after the
 * user chooses it.
 */
object PresetStore {

    private fun file(ctx: Context): File = File(ctx.filesDir, "preset_base.watch")

    fun has(ctx: Context): Boolean = file(ctx).let { it.isFile && it.length() > 0 }

    fun read(ctx: Context): ByteArray? = file(ctx).takeIf { it.isFile }?.readBytes()

    fun save(ctx: Context, bytes: ByteArray) = file(ctx).writeBytes(bytes)

    /**
     * A sanity check that the picked file is a preset watch face, not a photo or
     * something unrelated: preset packages start with the ASCII marker "552".
     * (A photo face starts with "720".) Size is checked loosely.
     */
    fun looksLikePreset(bytes: ByteArray): Boolean =
        bytes.size in 1_000..2_000_000 &&
            bytes.size >= 4 &&
            bytes[0] == '5'.code.toByte() && bytes[1] == '5'.code.toByte() &&
            bytes[2] == '2'.code.toByte() && bytes[3] == 0.toByte()
}
