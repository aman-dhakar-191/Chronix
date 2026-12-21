package dev.noctan.chronix

import android.content.Context
import android.graphics.Bitmap

/**
 * Builds a watch-face file from one of the user's own photos.
 *
 * A photo face is a small package (magic "720", photo:1) that holds the picture
 * as a plain 466×466 RGB565 image, plus a thumbnail, a style file and a config
 * that tell the watch where to draw the clock. We don't rebuild all of that from
 * scratch: the watch is fussy about those side files, so we ship one real photo
 * face captured from the official app as a template (its picture blanked) and
 * swap in the user's photo. Everything the watch checks — the layout, the style,
 * the clock position — stays exactly as the official app made it.
 *
 * What we learned from the capture, and why this is safe:
 *   - The main picture is raw RGB565 (two bytes per pixel, little-endian), laid
 *     out row by row from the top, 466 wide by 466 tall. No compression — so we
 *     just convert the photo pixel by pixel. [Certain, verified against a known
 *     test image sent through the official app]
 *   - The official app crops the photo to a circle, so we do the same: pixels
 *     outside the circle are set to black, which the AMOLED shows as "off".
 *
 * The thumbnail in the template still shows the captured test pattern, so the
 * watch's face list may preview that until the thumbnail format is worked out;
 * the face itself shows the user's photo. The upload still only happens when the
 * user taps and picks an image.
 */
object PhotoFace {

    private const val SIZE = 466
    // The 8-byte marker that starts the main picture inside the package:
    // width 466, height 466, then the format word (0x001f, 0x0001). The pixels
    // follow it. We find this rather than hard-coding an offset, so the builder
    // still works if the template is ever re-captured.
    private val PIC1_HEADER = byteArrayOf(
        0xD2.toByte(), 0x01, 0xD2.toByte(), 0x01, 0x1F, 0x00, 0x01, 0x00,
    )

    /**
     * Turn a bitmap into a ready-to-upload photo-face file. The bitmap should be
     * square; it is scaled to 466×466 and circle-cropped. Returns null if the
     * template can't be read (which shouldn't happen — it's bundled in the app).
     */
    fun build(context: Context, src: Bitmap): ByteArray? {
        val template = runCatching {
            context.assets.open("photo_template.watch").use { it.readBytes() }
        }.getOrNull() ?: return null

        val pixelsAt = indexOf(template, PIC1_HEADER)
        if (pixelsAt < 0) return null
        val start = pixelsAt + PIC1_HEADER.size
        if (start + SIZE * SIZE * 2 > template.size) return null

        val scaled = Bitmap.createScaledBitmap(src, SIZE, SIZE, true)
        val row = IntArray(SIZE)
        val r = SIZE / 2f
        val cx = r; val cy = r
        var o = start
        for (y in 0 until SIZE) {
            scaled.getPixels(row, 0, SIZE, 0, y, SIZE, 1)
            for (x in 0 until SIZE) {
                val inside = (x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r
                val v = if (inside) rgb565(row[x]) else 0x0000
                template[o] = (v and 0xFF).toByte()
                template[o + 1] = ((v shr 8) and 0xFF).toByte()
                o += 2
            }
        }
        if (scaled !== src) scaled.recycle()
        return template
    }

    /**
     * Decode the main picture back out of a built face file, as a Bitmap. This is
     * exactly what the watch will show, read from the very bytes that get uploaded,
     * so the preview can't drift from what's sent. Returns null if the file has no
     * recognisable picture.
     */
    fun decodePreview(face: ByteArray): Bitmap? {
        val at = indexOf(face, PIC1_HEADER)
        if (at < 0) return null
        val start = at + PIC1_HEADER.size
        if (start + SIZE * SIZE * 2 > face.size) return null
        val out = IntArray(SIZE * SIZE)
        var o = start
        for (i in 0 until SIZE * SIZE) {
            val lo = face[o].toInt() and 0xFF
            val hi = face[o + 1].toInt() and 0xFF
            out[i] = argb(lo or (hi shl 8)); o += 2
        }
        return Bitmap.createBitmap(out, SIZE, SIZE, Bitmap.Config.ARGB_8888)
    }

    /** Unpack a 16-bit 565 value into an opaque ARGB int (for the preview). */
    private fun argb(v: Int): Int {
        var r = (v ushr 11) and 0x1F; var g = (v ushr 5) and 0x3F; var b = v and 0x1F
        r = (r shl 3) or (r ushr 2); g = (g shl 2) or (g ushr 4); b = (b shl 3) or (b ushr 2)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Pack an ARGB pixel into 16-bit 565. */
    private fun rgb565(argb: Int): Int {
        val rr = (argb ushr 16) and 0xFF
        val gg = (argb ushr 8) and 0xFF
        val bb = argb and 0xFF
        return ((rr shr 3) shl 11) or ((gg shr 2) shl 5) or (bb shr 3)
    }

    /** First index of [needle] in [hay], or -1. */
    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
