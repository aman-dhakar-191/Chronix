package dev.noctan.chronix

import android.content.Context
import java.io.File

/**
 * Where built watch faces are kept on the phone, so "create" and "upload" are two
 * separate steps (like the official app): you build a face from a photo, look at
 * the preview, and upload it when you're ready. Saved faces live in the app's own
 * private storage, so the upload step can always read them back (no content-URI
 * permission to worry about).
 */
object FaceStore {

    private fun dir(ctx: Context): File = File(ctx.filesDir, "faces").apply { mkdirs() }

    /** Save a built face file and return it. Name is sanitised and gets a .watch suffix. */
    fun save(ctx: Context, name: String, bytes: ByteArray): File {
        val safe = name.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "face" }
        val f = File(dir(ctx), "$safe.watch")
        f.writeBytes(bytes)
        return f
    }

    /** All saved faces, newest first. */
    fun list(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".watch") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun byName(ctx: Context, name: String): File? {
        val base = name.removeSuffix(".watch")
        return list(ctx).firstOrNull { it.nameWithoutExtension == base }
    }

    /** A short display name for a saved face. */
    fun displayName(f: File): String = f.nameWithoutExtension
}
