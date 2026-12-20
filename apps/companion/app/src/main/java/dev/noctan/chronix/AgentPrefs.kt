package dev.noctan.chronix

import android.content.Context

/** Whether AI agents (through Agent Bridge) may use Chronix's tools. Off by default. */
object AgentPrefs {
    private const val PREFS = "chronix"
    private const val KEY = "agent_access_enabled"
    fun isEnabled(ctx: Context): Boolean = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    fun setEnabled(ctx: Context, on: Boolean) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
}
