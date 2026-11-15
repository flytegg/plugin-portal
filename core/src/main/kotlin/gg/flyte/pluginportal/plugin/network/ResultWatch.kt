package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.plugin.PortalApplication
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import java.util.concurrent.TimeUnit

/**
 * Sends the sender one operation's per-server results once every target has answered. It reads the same
 * network state as `history`, backing off, on worker threads. After about a minute it says once that it
 * is still waiting and stops.
 */
class ResultWatch internal constructor(private val actor: PortalCommandActor, private val id: String, private val source: TargetSource) {
    fun start() = schedule(0)

    private fun schedule(attempt: Int) {
        PortalApplication.runtime.executor.schedule({ poll(attempt) }, delaysMillis[attempt], TimeUnit.MILLISECONDS)
    }

    private fun poll(attempt: Int) {
        val state = try { source.state() } catch (_: Exception) { null }
        val operation = state?.getAsJsonArray("operations")?.map { it.asJsonObject }?.find { it.get("id")?.asString == id }
        val waiting = operation?.let(::waiting)
        if (state != null && operation != null && waiting!!.isEmpty()) {
            return NetworkMessages().sendOperation(actor, state, operation, null, false, "/pp history $id")
        }
        if (attempt + 1 < delaysMillis.size) return schedule(attempt + 1)
        val names = state?.getAsJsonArray("nodes")?.associate { it.asJsonObject.let { node -> node.get("id").asString to node.get("name").asString } }.orEmpty()
        val who = waiting?.joinToString(", ") { names[it] ?: it.take(8) } ?: "the servers"
        val command = "/pp history $id"
        // A full ID wraps in chat, so players get a button; the console gets the command to type.
        actor.audience.sendMessage(status(Status.INFO, "Still waiting for $who. ")
            .append(if (actor.isConsole) textSecondary("Results: $command")
                else textPrimary("[Results]").clickEvent(ClickEvent.runCommand(command))
                    .hoverEvent(HoverEvent.showText(textSecondary("Show the results so far"))))
            .boxed())
    }

    /** Target IDs without a final result. */
    private fun waiting(operation: JsonObject): List<String> = operation.getAsJsonObject("results")?.entrySet()
        ?.filter { (_, result) -> result.asJsonObject.get("status")?.asString in unfinished }?.map { it.key }.orEmpty()

    companion object {
        private val unfinished = setOf("pending", "executing")

        /** Waits between reads: about a minute in all. Tests shorten it. */
        @Volatile var delaysMillis = listOf(2_000L, 3_000L, 5_000L, 10_000L, 15_000L, 25_000L)
    }
}
