package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import gg.flyte.pluginportal.plugin.PortalApplication
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor.YELLOW
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Subcommand

@Command("pp", "pluginportal", "ppm")
@CommandPermission("pluginportal.view")
class VersionSubCommand {
    @Subcommand("info", "version")
    @CommandPermission("pluginportal.view")
    fun onCommand(audience: Audience) {
        val plugin = PluginPortalBase.plugin
        val version = plugin.description.version
        val result = mutableListOf<Component>(
            line(title("Plugin Portal"), body(" "), value(version)),
            line(body("Server "), value(plugin.server.name), body("  Plan "), value(PortalApplication.planLabel())),
            line(body("Network "), value(PortalApplication.network.status)),
        )
        val restartCount = plugin.inventory.snapshot().restartCount
        if (restartCount > 0) result += restartNote("apply $restartCount ${if (restartCount == 1) "change" else "changes"}")
        audience.sendMessage(lines(result))
        // Show local information immediately, even when the update API is unavailable.
        PortalApplication.runtime.executor.execute {
            val update = runCatching { API.checkForPPUpdate(version) }.getOrNull()
            if (update?.updateAvailable == true && update.latest != null) {
                val latest = update.latest
                audience.sendMessage(line(text("Update available: ${latest.version}", YELLOW), text("  "),
                    audience.action("Review", "See what's new in ${latest.version} before you upgrade.", "/pp upgrade")))
            }
        }
    }
}
