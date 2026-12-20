package dev.noctan.chronix

import android.content.Context

/**
 * Remembers whether phone-notification forwarding is on, and which apps forward.
 * Both default to off / empty, so the app forwards nothing until the user turns
 * it on and picks apps in [NotificationSettingsActivity].
 */
object NotificationPrefs {
    private const val PREFS = "chronix"
    private const val KEY_ENABLED = "notif_forward_enabled"
    private const val KEY_APPS = "notif_forward_apps"

    fun isEnabled(ctx: Context): Boolean = ctx.prefs().getBoolean(KEY_ENABLED, false)
    fun setEnabled(ctx: Context, on: Boolean) = ctx.prefs().edit().putBoolean(KEY_ENABLED, on).apply()

    fun apps(ctx: Context): Set<String> = ctx.prefs().getStringSet(KEY_APPS, emptySet())!!.toSet()
    fun setApps(ctx: Context, pkgs: Set<String>) = ctx.prefs().edit().putStringSet(KEY_APPS, pkgs).apply()

    /** True only when forwarding is on and this app was chosen. */
    fun shouldForward(ctx: Context, pkg: String): Boolean = isEnabled(ctx) && pkg in apps(ctx)

    private fun Context.prefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
