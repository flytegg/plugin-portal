package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.logging.Paste
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import gg.flyte.pluginportal.common.util.SharedComponents
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Subcommand
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class DumpSubCommand {

    @Subcommand("dump")
    @CommandPermission("pluginportal.dump")
    fun dumpCommand(audience: Audience) {
        Paste.dump().let { url ->
            audience.send(Status.SUCCESS, line(body("Uploaded the diagnostics to "), link(url, "Open the diagnostics in your browser.", url), body(".")),
                line(body("Share the link on "), SharedComponents.DISCORD_COMPONENT, body(" for support.")))
        }
    }

}