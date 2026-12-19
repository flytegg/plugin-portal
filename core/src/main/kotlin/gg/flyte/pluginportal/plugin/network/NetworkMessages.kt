package gg.flyte.pluginportal.plugin.network

import gg.flyte.pluginportal.common.logging.logText
import com.google.gson.JsonObject
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.common.util.currentServerNoun
import gg.flyte.pluginportal.plugin.PortalApplication
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor.*

/** Shared presentation for the short server commands; this class registers no command paths. */
internal class NetworkMessages {
    private val client get() = PortalApplication.network

    private val command get() = PortalApplication.runtime.commandName
    private val self get() = currentServerNoun()

    /** `link` starts a request, reprints the waiting one, or shows status once this server is linked. */
    fun link(actor: PortalCommandActor, action: String?, name: String?) {
        when {
            action != null && !action.equals("cancel", true) ->
                return actor.audience.sendFailure("Use /$command link, /$command link --name <name>, or /$command link cancel.")
            action == null && client.nodeId != null -> return showLinkStatus(actor)
            !actor.isConsole -> return actor.audience.sendFailure("Run /$command link in the $self console.")
            action != null -> return actor.audience.sendInfo(if (client.cancelLink()) "Link request cancelled." else "No link request is waiting.")
        }
        val audience = actor.audience
        work(actor) {
            val waiting = client.pendingLink != null
            val pending = client.startLink(name) { outcome -> audience.sendLinkOutcome(outcome) }
            val minutes = maxOf(1, (pending.expiresAt - System.currentTimeMillis() + 30_000) / 60_000)
            var message: Component = status(Status.INFO, "Open ")
                .append(textPrimary(pending.verificationUrl).hyperlink().clickEvent(ClickEvent.openUrl(pending.verificationUrl)))
                .append(textSecondary(" and approve this $self. Code: "))
                .append(textPrimary(pending.userCode))
                .append(textSecondary(". Expires in $minutes ${if (minutes == 1L) "minute" else "minutes"}."))
            if (waiting && name != null) message = message.append(Component.newline())
                .append(textDark("This request was already waiting; change the name on the website."))
            audience.sendMessage(message.boxed())
        }
    }

    private fun net.kyori.adventure.audience.Audience.sendLinkOutcome(outcome: NetworkLink.Outcome) = when (outcome) {
        is NetworkLink.Outcome.Approved -> sendSuccess("Linked to ${client.networkName ?: "your network"} as ${client.identityName ?: "this $self"}. " +
            "Remote plugin changes are off; run $command control enable to allow them.")
        NetworkLink.Outcome.Denied -> sendFailure("Link request denied on the website. Run $command link to try again.")
        NetworkLink.Outcome.Expired -> sendFailure("Link code expired. Run $command link for a new code.")
        is NetworkLink.Outcome.Failed -> sendFailure("${outcome.message}. Run $command link to try again.")
    }

    fun unlink(actor: PortalCommandActor) {
        if (!actor.isConsole) return actor.audience.sendFailure("Run /pp unlink in the console.")
        work(actor) {
            when (client.leave()) {
                NetworkClient.Unlink.NOT_LINKED -> actor.audience.sendInfo("This $self is not linked.")
                NetworkClient.Unlink.DISCONNECTED -> actor.audience.sendSuccess("Unlinked. The dashboard shows this $self as disconnected.")
                NetworkClient.Unlink.LOCAL_ONLY -> actor.audience.sendWarning("Unlinked here, but the dashboard could not be reached. Disconnect this $self in the dashboard.")
            }
        }
    }

    fun showLinkStatus(actor: PortalCommandActor) {
        val id = client.nodeId ?: return actor.audience.sendInfo("Not linked. Run /$command link in this console.")
        work(actor) {
            var message: Component = Component.empty().append(textPrimary("${self.replaceFirstChar(Char::uppercaseChar)} link").bold())
            client.ownerName?.let { message = message.append(Component.newline()).append(textSecondary("Account  ")).append(textPrimary(it)) }
            message = message.append(Component.newline()).append(textSecondary("Network  ")).append(textPrimary(client.networkName ?: client.networkId ?: "Unknown"))
                .append(Component.newline()).append(textSecondary("Node  ")).append(textPrimary(id.take(8))).append(textSecondary("  ")).append(identifier(id, actor))
                .append(Component.newline()).append(textSecondary("Role  ")).append(textPrimary(when (client.role) {
                    "controller" -> "Proxy · can send changes to servers that allow them"
                    "node" -> "Server"
                    else -> "Unknown"
                }))
                .append(Component.newline()).append(textSecondary("Connection  ")).append(textPrimary(client.connectionState))
            client.lastError?.let { message = message.append(Component.newline()).append(textSecondary("Last error  ")).append(textPrimary(it)) }
            val count = PortalApplication.runtime.inventory.snapshot().restartCount
            val allowed = Config.allowsRemoteWrites()
            message = message.append(Component.newline()).append(textSecondary("Plugin changes  "))
                .append(textPrimary(if (allowed) "Allowed" else "Off"))
            if (!allowed) message = message.append(Component.newline()).append(textDark("Allow dashboard and proxy changes: /pp control enable"))
            if (count > 0) message = message.append(Component.newline()).append(textSecondary("Restart  "))
                .append(textPrimary("$count ${if (count == 1) "change applies" else "changes apply"} after restart"))
            actor.audience.sendMessage(message.boxed())
        }
    }

    fun showServers(actor: PortalCommandActor, page: Int?, full: Boolean, commandPath: String) = work(actor) {
        if (!validPage(actor, page, full)) return@work
        // Disconnected servers stay on the dashboard; here they are noise.
        val nodes = ServerTargets.targets.state().getAsJsonArray("nodes").map { it.asJsonObject }
            .filter { it.get("revoked")?.asBoolean != true }
        if (nodes.isEmpty()) return@work actor.audience.sendInfo("No linked servers.")
        val rows = nodes.map { node -> "Network nodes" to {
            val id = node.get("id").asString
            val online = node.get("online").asBoolean
            val state = if (online) "Online" else "Offline"
            val color = if (online) GREEN else GRAY
            var row: Component = textPrimary(node.get("name").asString.take(28))
                .append(textDark("  ${node.get("platform").asString}"))
                .append(Component.text("  $state", color))
            val restart = restartPending(node)
            if (restart != null) row = row.append(Component.text("  Restart needed", YELLOW)
                .hoverEvent(HoverEvent.showText(textSecondary((listOf("Restart to apply:") + restart.take(8).map { it.take(40) }).joinToString("\n")))))
            row = row.append(textSecondary("  ")).append(identifier(id, actor))
            if (actor.isConsole) row = row.append(Component.newline()).append(textDark("  Role: ${node.get("role").asString}"))
                .append(restart?.let { textDark("; restart to apply: ${it.joinToString(", ")}") } ?: Component.empty())
            row
        } }
        sendPagedRows(actor.audience, rows, page, full, commandPath)
    }

    fun showOperations(actor: PortalCommandActor, page: Int?, full: Boolean, commandPath: String) = work(actor) {
        if (!validPage(actor, page, full)) return@work
        val operations = ServerTargets.targets.state().getAsJsonArray("operations").map { it.asJsonObject }
        if (operations.isEmpty()) return@work actor.audience.sendInfo("No recent operations.")
        val rows = operations.map { operation -> "Recent operations" to {
            val id = operation.get("id").asString
            operationSummary(operation)
                .append(textSecondary("  ")).append(identifier(id, actor))
                .append(textPrimary("  [Results]")
                    .clickEvent(ClickEvent.runCommand("/pp history $id"))
                    .hoverEvent(HoverEvent.showText(textSecondary("Show outcomes for each target"))))
        } }
        sendPagedRows(actor.audience, rows, page, full, commandPath)
    }

    fun showOperation(actor: PortalCommandActor, operationId: String, page: Int?, full: Boolean, commandPath: String) = work(actor) {
        if (!validPage(actor, page, full)) return@work
        val state = ServerTargets.targets.state()
        val operation = state.getAsJsonArray("operations").map { it.asJsonObject }
            .find { it.get("id").asString == operationId }
            ?: return@work actor.audience.sendFailure("Operation not found in recent history.")
        sendOperation(actor, state, operation, page, full, commandPath)
    }

    /** Each target's outcome; [state] supplies the server names. */
    fun sendOperation(actor: PortalCommandActor, state: JsonObject, operation: JsonObject, page: Int?, full: Boolean, commandPath: String) {
        val operationId = operation.get("id").asString
        val names = state.getAsJsonArray("nodes").associate { it.asJsonObject.let { node -> node.get("id").asString to node.get("name").asString } }
        val rows = operation.getAsJsonObject("results").entrySet().map { (id, value) ->
            "Operation ${operationId.take(8)}" to {
                val result = value.asJsonObject
                val status = result.get("status").asString
                var row: Component = textPrimary((names[id] ?: id.take(8)).take(28))
                    .append(Component.text("  $status", outcomeColor(status)))
                    .append(textSecondary("  ")).append(identifier(id, actor))
                val details = result.get("message")?.asString
                if (details != null) row = if (actor.isConsole) row.append(Component.newline()).append(textSecondary("  $details"))
                    else row.hoverEvent(HoverEvent.showText(textSecondary(details)))
                row
            }
        }
        sendPagedRows(actor.audience, rows, page, full, commandPath)
    }

    /** Plugins waiting for a restart on [node], from its last inventory; null when none is pending. */
    private fun restartPending(node: JsonObject): List<String>? {
        if (node.get("revoked")?.asBoolean == true) return null
        val inventory = node.getAsJsonObject("inventory")?.takeIf { it.get("restartRequired")?.asBoolean == true } ?: return null
        val names = inventory.getAsJsonArray("plugins")?.map { it.asJsonObject }
            ?.filter { it.get("state")?.asString.let { state -> state != null && state != "running" } }
            ?.map { it.get("name").asString }.orEmpty()
        // A pending file that matches no plugin still needs a restart.
        return names.ifEmpty { listOf("pending files") }
    }

    private fun operationSummary(operation: JsonObject): Component {
        val action = operation.getAsJsonObject("action")
        var row: Component = textPrimary(action.get("kind").asString)
        action.get("id")?.asString?.let { row = row.append(textSecondary(" ${it.take(24)}")) }
        val counts = operation.getAsJsonObject("results").entrySet().groupingBy { it.value.asJsonObject.get("status").asString }.eachCount()
        counts.forEach { (status, count) -> row = row.append(Component.text("  $count $status", outcomeColor(status))) }
        return row
    }

    private fun outcomeColor(status: String) = when (status) {
        "succeeded" -> GREEN
        "failed", "unknown" -> RED
        "staged", "executing", "pending" -> YELLOW
        else -> GRAY
    }

    private fun identifier(id: String, actor: PortalCommandActor): Component =
        textDark(if (actor.isConsole) id else "[Copy ID]")
            .clickEvent(ClickEvent.copyToClipboard(id))
            .hoverEvent(HoverEvent.showText(textSecondary("$id\nClick to copy the full ID")))

    private fun validPage(actor: PortalCommandActor, page: Int?, full: Boolean): Boolean {
        if (page != null && page < 1) { actor.audience.sendFailure("Page must be at least 1."); return false }
        if (full && page != null) { actor.audience.sendFailure("Use --full or --page, not both."); return false }
        return true
    }

    private fun work(actor: PortalCommandActor, task: () -> Unit) {
        PortalApplication.runtime.executor.execute {
            try { task() } catch (failure: Exception) {
                // check/require failures and refused requests are the user's answer; anything else is a fault worth a log line.
                if (failure !is IllegalStateException && failure !is IllegalArgumentException) PortalApplication.runtime.logger.log(java.util.logging.Level.WARNING, "Network command failed: ${failure.logText()}", failure)
                actor.audience.sendFailure(failure.message ?: "Network request failed")
            }
        }
    }
}
