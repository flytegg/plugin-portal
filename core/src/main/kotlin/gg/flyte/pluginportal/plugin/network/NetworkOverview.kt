package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor.*

/**
 * One row per plugin across several servers, read from the inventories the nodes already report:
 * each server's version, the newer marketplace version a node found, and whether a restart is pending.
 */
class NetworkOverview(nodes: List<JsonObject>, untracked: Boolean = false) {
    /**
     * One server's copy of a plugin. [latest] is set only when that server knows a newer version;
     * [writable] is whether that server's console allowed plugin changes.
     */
    class Copy(val server: String, val platform: String, val version: String, val latest: String?, val restart: Boolean, val writable: Boolean = true)

    class Row(val name: String, val copies: List<Copy>) {
        val versions = copies.map { it.version }.distinct()
        /** Versions differ between servers of one platform; a proxy build is not compared with a server build. */
        val outOfSync get() = copies.groupBy { it.platform }.values.any { group -> group.map { it.version }.distinct().size > 1 }
        val outdated = copies.filter { it.latest != null }
        /** The version most outdated servers would update to. */
        val latest = outdated.groupingBy { it.latest!! }.eachCount().maxByOrNull { it.value }?.key
        val restart get() = copies.any { it.restart }
        /** An update, versions that differ, or a pending restart. Being on only some servers is normal and does not count. */
        val needsAttention get() = latest != null || outOfSync || restart
    }

    /** Server names as commands take them; a name two servers share falls back to the UUID. */
    val servers: List<String>
    val rows: List<Row>

    init {
        val shared = nodes.groupingBy { it.get("name").asString.lowercase() }.eachCount()
        fun label(node: JsonObject) = node.get("name").asString.takeIf { shared[it.lowercase()] == 1 } ?: node.get("id").asString
        servers = nodes.map(::label)
        rows = nodes.flatMap { node ->
            node.getAsJsonObject("inventory")?.getAsJsonArray("plugins").orEmpty().map { it.asJsonObject }
                .filter { !untracked || it.get("id") == null }
                .map { node to it }
        }.groupBy { (_, plugin) -> plugin.get("name").asString.lowercase() }.values.map { copies ->
            Row(copies.first().second.get("name").asString, copies.map { (node, plugin) ->
                Copy(label(node), node.get("platform")?.asString.orEmpty(), plugin.get("version").asString, plugin.get("latestVersion")?.asString,
                    plugin.get("state")?.asString.let { it != null && it != "running" },
                    node.getAsJsonObject("inventory").get("remoteControl")?.asBoolean == true)
            })
        }.sortedBy { it.name.lowercase() }
    }

    val title get() = "Plugins on " + (servers.singleOrNull() ?: "${servers.size} servers")

    /**
     * Console: the table. One server: its full list. Several servers: only the plugins that need attention,
     * unless a page or --full asks for every plugin.
     */
    fun send(actor: PortalCommandActor, page: Int?, full: Boolean, command: String) = when {
        rows.isEmpty() -> actor.audience.sendInfo("No matching plugins on the selected servers.")
        actor.isConsole -> actor.audience.sendMessage(table())
        servers.size > 1 && page == null && !full -> actor.audience.sendMessage(attention("$command --page 1"))
        else -> sendPagedRows(actor.audience, rows.map { row -> title to { chatRow(row) } }, page, full, command)
    }

    /** Plugins that need attention, at most a page of them, then a count of the rest and [Show all]. */
    fun attention(showAll: String): Component {
        val needed = rows.filter { it.needsAttention }
        val shown = needed.take(8)
        val fine = rows.size - needed.size
        val button = textPrimary("[Show all]").clickEvent(ClickEvent.runCommand(showAll))
            .hoverEvent(HoverEvent.showText(textSecondary("List every plugin on every server")))
        if (needed.isEmpty()) return Component.empty()
            .append(status(Status.SUCCESS, "All ${plugins(rows.size)} are up to date on ${servers.size} servers. "))
            .append(button).boxed()
        val more = needed.size - shown.size
        val footer = when {
            more > 0 -> "$more more need attention, $fine up to date. "
            fine > 0 -> "${if (fine == 1) "1 other plugin is" else "$fine other plugins are"} up to date. "
            else -> null
        }
        val lines = listOf<Component>(textPrimary(title).bold()) + shown.map(::chatRow) +
            listOfNotNull(footer?.let { Component.empty().append(Component.newline()).append(textSecondary(it)).append(button) })
        return Component.join(JoinConfiguration.newlines(), lines).boxed()
    }

    private fun plugins(count: Int) = if (count == 1) "1 plugin" else "$count plugins"

    /**
     * `/pp update` for the servers that have an update and allow plugin changes, or null. The API refuses
     * an operation with any target that has not allowed changes; with none allowed, all are named so the
     * refusal says what to enable.
     */
    fun updateCommand(row: Row): String? {
        if (row.latest == null) return null
        return "/pp update ${row.name.argument()} --servers ${updateTargets(row).joinToString(",").argument()}"
    }

    private fun updateTargets(row: Row) = row.outdated.filter { it.writable }.ifEmpty { row.outdated }.map { it.server }.distinct()

    /** Name, version (old → new [Update] when a server has an update), then out of sync, where, and restart. */
    fun chatRow(row: Row): Component {
        val update = updateCommand(row)
        var line: Component = textDark(" - ")
            .append(textPrimary(row.name).hoverEvent(HoverEvent.showText(breakdown(row))))
            .append(Component.text(" " + summary(if (update != null) row.outdated.map { it.version }.distinct() else row.versions),
                if (update != null) RED else GRAY))
        if (update != null) {
            val targets = updateTargets(row)
            val off = row.outdated.map { it.server }.distinct() - targets.toSet()
            val where = if (targets.size == 1) targets.single() else "${targets.size} servers"
            val hover = HoverEvent.showText(textSecondary("Update ${row.name} on $where to ${row.latest}" +
                if (off.isEmpty()) "" else "\nPlugin changes are off on ${off.joinToString(", ")}".take(49)))
            line = line.append(textDark(" → ")).append(Component.text(row.latest!!, GREEN).suggestCommand(update).hoverEvent(hover))
                .append(Component.text(" ")).append(textPrimary("[Update]").suggestCommand(update).hoverEvent(hover))
        }
        line = when {
            row.outOfSync -> line.append(Component.text(" out of sync", YELLOW))
            row.copies.size < servers.size -> line.append(textSecondary(" on " +
                if (row.copies.size == 1) row.copies.single().server else "${row.copies.size} of ${servers.size}"))
            else -> line
        }
        return if (row.restart) line.append(Component.text(" (restart)", YELLOW)) else line
    }

    /** Hover: one line per server, then the servers without it. */
    private fun breakdown(row: Row): Component {
        val lines = row.copies.map { copy ->
            copy.server + "  " + copy.version + (copy.latest?.let { " → $it" } ?: "") + if (copy.restart) " (restart)" else ""
        }
        val missing = servers.filter { server -> row.copies.none { it.server == server } }
        return textSecondary((lines + listOfNotNull(missing.takeIf { it.isNotEmpty() }?.let { "Not on ${it.joinToString(", ")}" }))
            .joinToString("\n") { it.take(48) })
    }

    /** Console: a plain table with one column per server, then the update commands. */
    fun table(): Component {
        val header = listOf("Plugin") + servers
        val cells = rows.map { row ->
            listOf(row.name) + servers.map { server ->
                row.copies.firstOrNull { it.server == server }?.let { copy ->
                    copy.version + (copy.latest?.let { " -> $it" } ?: "") + if (copy.restart) " (restart)" else ""
                } ?: "-"
            }
        }
        val widths = header.indices.map { column -> (cells + listOf(header)).maxOf { it[column].length } }
        fun line(values: List<String>) = values.mapIndexed { column, value -> value.padEnd(widths[column]) }.joinToString("  ").trimEnd()
        var message: Component = Component.empty().append(textPrimary(title).bold())
            .append(Component.newline()).append(textSecondary(line(header)))
        cells.forEach { message = message.append(Component.newline()).append(textPrimary(line(it))) }
        val notes = rows.mapNotNull { row ->
            listOfNotNull(if (row.outOfSync) "out of sync" else null, updateCommand(row)?.let { "update with $it" })
                .takeIf { it.isNotEmpty() }?.let { "${row.name}: ${it.joinToString("; ")}" }
        }
        if (notes.isNotEmpty()) message = message.append(Component.newline())
        notes.forEach { message = message.append(Component.newline()).append(textSecondary(it)) }
        return message.boxed()
    }

    private fun summary(versions: List<String>) = when (versions.size) {
        1 -> versions.single()
        2 -> versions.joinToString(" / ")
        else -> "${versions.size} versions"
    }

    private fun String.argument() = if (any(Char::isWhitespace)) quotedArgument() else this
}

private fun com.google.gson.JsonArray?.orEmpty(): List<com.google.gson.JsonElement> = this?.toList() ?: emptyList()
