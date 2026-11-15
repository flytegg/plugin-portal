package gg.flyte.pluginportal.plugin.commands

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.logging.Paste
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.util.GSON
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.event.ClickEvent
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Subcommand
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class ExportSubCommand {

    @EnabledCommand(Features.EXPORT)
    @RequiresAuth
    @Subcommand("export")
    @CommandPermission("pluginportal.manage.export")
    fun exportCommand(audience: Audience) {
        val platformIds = LocalPluginCache.map { plugin ->
            PlatformId(plugin.platformId, plugin.platform)
        }

        val exportJson = GSON.toJson(platformIds)

        // Upload to MCLogs
        Paste.upload(exportJson).let { url ->
            audience.send(Status.SUCCESS, line(body("Exported ${platformIds.size} ${if (platformIds.size == 1) "plugin" else "plugins"} to "),
                link(url, "Open the export in your browser.", url), body(".")),
                body("Import it on another server with /pp import $url"))
        }
    }
}