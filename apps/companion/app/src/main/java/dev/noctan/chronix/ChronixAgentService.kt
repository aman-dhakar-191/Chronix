package dev.noctan.chronix

import io.github.amandhakar.agenttools.AgentTool
import io.github.amandhakar.agenttools.AgentToolService
import io.github.amandhakar.agenttools.ToolResult
import io.github.amandhakar.agenttools.schema
import org.json.JSONObject

/**
 * Exposes Chronix's watch to AI agents through Aman's Agent Bridge SDK. An agent
 * can read the watch's status and, if the user allows it, send a notification to
 * the watch or sync its time.
 *
 * Off until the user turns on agent access in Chronix, and each calling agent is
 * allowed once by the user (both handled by the SDK). Sends only reach the user's
 * own watch, so there's no per-call confirmation; the user can add one per app in
 * Agent Bridge if they want.
 */
class ChronixAgentService : AgentToolService() {

    override fun isEnabled(): Boolean = AgentPrefs.isEnabled(this)
    override fun serverName(): String = "Chronix watch"
    override fun instructions(): String =
        "See and reach the Titan smartwatch Chronix is connected to. Sends only go to the user's own watch."

    override fun tools(): List<AgentTool> = listOf(
        AgentTool(
            name = "watch_status",
            description = "The watch's current state: whether it's connected, its model, firmware and battery level.",
            readOnly = true,
        ) { _ ->
            ToolResult.json(JSONObject().apply {
                put("connected", WatchState.connected)
                put("model", WatchState.model ?: JSONObject.NULL)
                put("firmware", WatchState.firmware ?: JSONObject.NULL)
                put("batteryPercent", WatchState.battery ?: JSONObject.NULL)
            })
        },
        AgentTool(
            name = "send_to_watch",
            description = "Show a notification on the watch, with a short title and an optional body.",
            inputSchema = schema {
                string("title", "Short heading shown on the watch", required = true)
                string("body", "The message text")
            },
            readOnly = false,
        ) { args ->
            if (!WatchState.connected) return@AgentTool ToolResult.error("The watch isn't connected right now.")
            if (!rateOk()) return@AgentTool ToolResult.error("Too many messages just now — try again in a minute.")
            val title = args.optString("title").trim()
            val body = args.optString("body").trim()
            if (title.isEmpty() && body.isEmpty()) return@AgentTool ToolResult.error("Give a title or a body.")
            Log.ring("Agent → watch notification: ${title.take(40)}")
            ConnectionService.forwardNotification(this, title, body)
            ToolResult.text("Sent to the watch.")
        },
        AgentTool(
            name = "sync_time",
            description = "Set the watch's clock to the phone's current time.",
            readOnly = false,
        ) { _ ->
            if (!WatchState.connected) return@AgentTool ToolResult.error("The watch isn't connected right now.")
            Log.ring("Agent → watch time sync")
            ConnectionService.syncTime(this)
            ToolResult.text("Syncing the watch's time now.")
        },
    )

    companion object {
        // Keep an agent from spamming the watch: at most 5 sends a minute.
        private val sends = ArrayDeque<Long>()
        @Synchronized private fun rateOk(): Boolean {
            val now = System.currentTimeMillis()
            while (sends.isNotEmpty() && now - sends.first() > 60_000) sends.removeFirst()
            if (sends.size >= 5) return false
            sends.addLast(now); return true
        }
    }
}
