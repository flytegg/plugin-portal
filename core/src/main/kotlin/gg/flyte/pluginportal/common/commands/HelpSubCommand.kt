package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.*
import net.kyori.adventure.text.Component
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.CommandPlaceholder
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.Named
import revxrsal.commands.annotation.Optional
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import revxrsal.commands.node.ExecutionContext

@Command("pp", "pluginportal", "ppm")
@CommandPermission("pluginportal.view")
class HelpSubCommand {

    @CommandPlaceholder
    @CommandPermission("pluginportal.view")
    fun rootCommand(actor: PortalCommandActor, context: ExecutionContext<PortalCommandActor>) {
        val path = context.input().source().substringAfter(' ', "").trim()
        val topic = path.substringBefore(' ')
        if (topic.isEmpty()) return helpCommand(actor)
        val commands = context.lamp().registry().commands().filter { it.path().split(' ').getOrNull(1).equals(topic, ignoreCase = true) }
        // A failed @RequiresAuth condition falls through to this placeholder; say why.
        if (!gg.flyte.pluginportal.plugin.PortalApplication.isAuthed() && commands.any {
                it.annotations().contains(gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth::class.java)
            }) return actor.audience.sendFailure(gg.flyte.pluginportal.plugin.PortalApplication.lockedPremiumMessage())
        val help = helpTopic(topic)
        if (commands.isEmpty() || help == null) return actor.audience.sendFailure("Unknown command. Use /pp help for available commands.")
        if (commands.none { it.isVisibleTo(actor) } || !actor.hasPermission(help.permission)) {
            return actor.audience.sendFailure("You do not have permission to use this command.")
        }
        // Lamp falls back here when a known command's arguments are missing or do not parse.
        actor.audience.sendMessage(status(Status.FAILURE, "Missing or invalid arguments.")
            .append(Component.newline()).append(Component.newline())
            .append(HelpRenderer.usage(help)).boxed())
    }

    @Subcommand("help")
    @CommandPermission("pluginportal.view")
    fun helpCommand(
        actor: PortalCommandActor,
        @Optional @Named("topic") topic: String = "1"
    ) {
        val audience = actor.audience
        val pageNumber = topic.toIntOrNull()
        if (pageNumber == null) {
            if (!showCommandHelp(actor, topic)) audience.sendFailure("Unknown topic. Use /pp help or /pp help <command>.")
            return
        }
        if (pageNumber !in 1..helpPages.size) {
            return audience.sendFailure("Choose help page 1 to ${helpPages.size}, or a command such as /pp help install.")
        }
        val topics = helpPages[pageNumber - 1].second.mapNotNull(::helpTopic).filter { actor.hasPermission(it.permission) }
        audience.sendMessage(HelpRenderer.overview(pageNumber, topics, actor.isConsole).boxed())
    }

    fun showCommandHelp(actor: PortalCommandActor, topic: String): Boolean {
        val help = helpTopic(topic) ?: return false
        if (!actor.hasPermission(help.permission)) {
            actor.audience.sendFailure("You do not have permission to use this command.")
            return true
        }
        actor.audience.sendMessage(HelpRenderer.command(help, actor.isConsole).boxed())
        return true
    }
}
