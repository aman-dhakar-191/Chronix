package dev.noctan.chronix

/**
 * Maps an Android app (by package name) to the watch's app-type byte, which
 * decides the icon the watch shows for a notification.
 *
 * The watch has a fixed, built-in set of icons — one per type byte. It is not a
 * custom icon per app: you pick the closest built-in type, and anything unmapped
 * falls back to "Other APP" (0xFF), exactly as the official Titan app does for an
 * app it doesn't recognise. So a notification from one of Aman's own apps
 * (Sonique, Lumora, …) shows the generic icon, with the app's name in the text so
 * it's still clear where it came from.
 *
 * Only one type is proven so far, read straight from a capture of the official app:
 *   0x08  SMS / Messages
 * The rest of the table lives inside the Titan app (com.titan.smartworld) and
 * isn't decoded yet. To add a real mapping: either pull that table from the APK,
 * or watch one notification from the app in a Bluetooth capture and read the type
 * byte at frame offset 17. Add verified entries below; never guess an id, because
 * a wrong id shows a misleading icon.
 */
object WatchAppTypes {

    // package name (lower-cased) → verified watch type byte
    private val map: Map<String, Int> = buildMap {
        // SMS / Messages — the common default-SMS packages across Android/HyperOS.
        for (p in listOf(
            "com.google.android.apps.messaging",   // Google Messages
            "com.android.mms",                     // AOSP / many OEMs
            "com.android.messaging",
            "com.samsung.android.messaging",
            "com.miui.smsextra",                   // MIUI / HyperOS SMS extras
        )) put(p, TitanCommands.TYPE_SMS)
    }

    /** The watch type byte for a package, or "Other APP" (0xFF) if it isn't mapped. */
    fun typeFor(pkg: String): Int = map[pkg.lowercase()] ?: TitanCommands.TYPE_OTHER
}
