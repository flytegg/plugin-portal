package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.plugin.PortalApplication
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor.AQUA

/** Shared presentation for the short server commands; this class registers no command paths. */
internal class NetworkMessages {
    private val client get() = PortalApplication.network

    private val command get() = PortalApplication.runtime.commandName

    /** `link` starts a request, reprints the waiting one, or shows status once this server is linked. */
    fun link(actor: PortalCommandActor, action: String?, name: String?) {
        when {
            action != null && !action.equals("cancel", true) ->
                return actor.audience.sendFailure("Unknown link action. Use /$command link, /$command link --name <name> or /$command link cancel.")
            action == null && client.nodeId != null -> return showLinkStatus(actor)
            !actor.isConsole -> return actor.audience.sendFailure("Can't link from chat. Run /$command link in the server console.")
            action != null -> return actor.audience.sendInfo(if (client.cancelLink()) "Link request cancelled." else "No link request is waiting.")
        }
        val audience = actor.audience
        work(actor) {
            val waiting = client.pendingLink != null
            val pending = client.startLink(name) { outcome -> audience.sendLinkOutcome(outcome) }
            val minutes = maxOf(1, (pending.expiresAt - System.currentTimeMillis() + 30_000) / 60_000)
            val result = mutableListOf(
                line(body("Open "), link(pending.verificationUrl, "Open the approval page in your browser.", pending.verificationUrl), body(" and approve this server.")),
                line(body("Code "), value(pending.userCode), body(". It expires in $minutes ${if (minutes == 1L) "minute" else "minutes"}.")),
            )
            if (waiting && name != null) result += meta("This request was already waiting. Change the name on the website.")
            audience.sendMessage(lines(result))
        }
    }

    private fun net.kyori.adventure.audience.Audience.sendLinkOutcome(outcome: NetworkLink.Outcome) = when (outcome) {
        is NetworkLink.Outcome.Approved -> sendSuccess("Linked to ${client.networkName ?: "your network"} as ${client.identityName ?: "this server"}.",
            body("Remote plugin changes are off. Run $command control enable to allow them."))
        NetworkLink.Outcome.Denied -> sendFailure("Can't link: the request was denied on the website. Run $command link to try again.")
        NetworkLink.Outcome.Expired -> sendFailure("Can't link: the code expired. Run $command link for a new code.")
        is NetworkLink.Outcome.Failed -> sendFailure("Can't link: ${outcome.message.trimEnd('.')}. Run $command link to try again.")
    }

    fun unlink(actor: PortalCommandActor) {
        if (!actor.isConsole) return actor.audience.sendFailure("Can't unlink from chat. Run /pp unlink in the server console.")
        work(actor) { client.leave(); actor.audience.sendSuccess(client.status) }
    }

    fun showLinkStatus(actor: PortalCommandActor) {
        val id = client.nodeId ?: return actor.audience.sendInfo("This server is not linked. Run /$command link in the server console.")
        work(actor) {
            fun fact(label: String, text: String, vararg extra: Component) = line(body("$label  "), value(text), *extra)
            val result = mutableListOf<Component>(title("Server link"))
            client.ownerName?.let { result += fact("Account", it) }
            result += fact("Network", client.networkName ?: client.networkId ?: "Unknown")
            result += fact("Node", id.take(8), *if (actor.isConsole) arrayOf(meta("  $id")) else arrayOf(Component.text("  "), identifier(id, actor)))
            result += fact("Role", when (client.role) {
                "controller" -> "Proxy, sends changes to servers that allow them"
                "node" -> "Server"
                else -> "Unknown"
            })
            result += fact("Connection", client.connectionState)
            client.lastError?.let { result += fact("Last error", it) }
            val count = PortalApplication.runtime.inventory.snapshot().restartCount
            val allowed = Config.allowsRemoteWrites()
            result += fact("Plugin changes", if (allowed) "Allowed" else "Off")
            if (!allowed) result += meta("Allow them with /pp control enable in the console.")
            if (count > 0) result += restartNote("apply $count ${if (count == 1) "change" else "changes"}")
            actor.audience.sendMessage(lines(result))
        }
    }

    fun showServers(actor: PortalCommandActor, page: Int?, full: Boolean, commandPath: String) = work(actor) {
        if (!validPage(actor, page, full)) return@work
        val nodes = client.state().getAsJsonArray("nodes").map { it.asJsonObject }
        if (nodes.isEmpty()) return@work actor.audience.sendInfo("No servers are linked.")
        val rows = nodes.map { node -> "Linked servers" to {
            val id = node.get("id").asString
            val revoked = node.get("revoked").asBoolean
            val online = node.get("online").asBoolean
            val state = if (revoked) meta("  revoked") else if (online) body("  online") else meta("  offline")
            val row = line(value(node.get("name").asString.take(28)), meta("  ${node.get("platform").asString}"), state,
                Component.text("  "), identifier(id, actor))
            if (actor.isConsole) lines(row, meta("  role ${node.get("role").asString}")) else row
        } }
        sendPagedRows(actor.audience, rows, page, full, commandPath)
    }

    fun showOperations(actor: PortalCommandActor, page: Int?, full: Boolean, commandPath: String) = work(actor) {
        if (!validPage(actor, page, full)) return@work
        val operations = client.state().getAsJsonArray("operations").map { it.asJsonObject }
        if (operations.isEmpty()) return@work actor.audience.sendInfo("No recent network changes.")
        val rows = operations.map { operation -> "Recent operations" to {
            val id = operation.get("id").asString
            line(operationSummary(operation), Component.text("  "),
                actor.audience.action("Results", "Show the result on each server.", "/pp history $id", run = true))
        } }
        sendPagedRows(actor.audience, rows, page, full, commandPath)
    }

    fun showOperation(actor: PortalCommandActor, operationId: String, page: Int?, full: Boolean, commandPath: String) = work(actor) {
        if (!validPage(actor, page, full)) return@work
        val state = client.state()
        val operation = state.getAsJsonArray("operations").map { it.asJsonObject }
            .find { it.get("id").asString == operationId }
            ?: return@work actor.audience.sendFailure("No recent change has ID $operationId.")
        val names = state.getAsJsonArray("nodes").associate { it.asJsonObject.let { node -> node.get("id").asString to node.get("name").asString } }
        val rows = operation.getAsJsonObject("results").entrySet().map { (id, value) ->
            "Change ${operationId.take(8)}" to {
                val result = value.asJsonObject
                val status = result.get("status").asString
                val row = line(value((names[id] ?: id.take(8)).take(28)), outcome("  $status", status), Component.text("  "), identifier(id, actor))
                val details = result.get("message")?.asString
                if (details == null) row else if (actor.isConsole) lines(row, body("  $details"))
                    else row.hoverEvent(HoverEvent.showText(hoverText(details)))
            }
        }
        sendPagedRows(actor.audience, rows, page, full, commandPath)
    }

    private fun operationSummary(operation: JsonObject): Component {
        val action = operation.getAsJsonObject("action")
        val parts = mutableListOf<Component>(value(action.get("kind").asString))
        action.get("id")?.asString?.let { parts += body(" ${it.take(24)}") }
        val counts = operation.getAsJsonObject("results").entrySet().groupingBy { it.value.asJsonObject.get("status").asString }.eachCount()
        counts.forEach { (status, count) -> parts += outcome("  $count $status", status) }
        return line(*parts.toTypedArray())
    }

    /** Failures stand out in white; the rest stay quiet. */
    private fun outcome(text: String, status: String): Component = when (status) {
        "failed", "unknown" -> value(text)
        "succeeded" -> body(text)
        else -> meta(text)
    }

    private fun identifier(id: String, actor: PortalCommandActor): Component =
        if (actor.isConsole) meta(id)
        else Component.text("Copy ID", AQUA)
            .clickEvent(ClickEvent.copyToClipboard(id))
            .hoverEvent(HoverEvent.showText(lines(body("Copy the full ID to your clipboard."), meta(id))))

    private fun validPage(actor: PortalCommandActor, page: Int?, full: Boolean): Boolean {
        if (page != null && page < 1) { actor.audience.sendFailure("There is no page $page. Pages start at 1."); return false }
        if (full && page != null) { actor.audience.sendFailure("Use --full or --page, not both."); return false }
        return true
    }

    private fun work(actor: PortalCommandActor, task: () -> Unit) {
        PortalApplication.runtime.executor.execute {
            try { task() } catch (failure: Exception) { actor.audience.sendFailure(failure.message ?: "The network request failed.") }
        }
    }
}
