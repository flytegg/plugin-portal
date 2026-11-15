package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.InstalledPluginNotPortalSuggestionProvider
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.PluginModificationManager
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.util.async
import net.kyori.adventure.audience.Audience
import revxrsal.commands.annotation.*
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.plugin.network.ServerTargets
import gg.flyte.pluginportal.plugin.network.ServerTargetSuggestionProvider

@Command("pp", "pluginportal", "ppm")
class DeleteSubCommand {

    @EnabledCommand(Features.DELETE)
    @Subcommand("delete", "uninstall")
    @CommandPermission("pluginportal.manage.uninstall")
    fun deleteCommand(
        audience: Audience,
        actor: PortalCommandActor,
        @Named("name") @SuggestWith(InstalledPluginNotPortalSuggestionProvider::class) name: String,
        @Switch("byId") byId: Boolean = false,
        @Optional @Flag("server") @SuggestWith(ServerTargetSuggestionProvider::class) server: String? = null,
        @Optional @Flag(value = "servers", shorthand = 'S') @SuggestWith(ServerTargetSuggestionProvider::class) servers: String? = null,
    ) {
        if (ServerTargets.requested(actor, server, servers) { selection -> ServerTargets.change(actor, selection, "uninstall", name, byId) }) return

        LocalPluginCache.searchPluginsWithFeedback(
            audience,
            name,
            byId,
            ifSingle = { plugin: LocalPlugin ->
                val response = PluginModificationManager.uninstall(audience, plugin)
                if (response.success) {
                    audience.send(Status.SUCCESS, line(body("Uninstalled "), value(plugin.name), body(" ${plugin.version}.")), restartNote("unload it"))
                } else {
                    response.alertFailure(audience, "uninstall ${plugin.name}")
                }
            }.async(),
            ifMore = {
                sendLocalPluginListMessage(
                    audience,
                    "Choose a plugin to uninstall",
                    it,
                    "uninstall"
                )
            },
        )
    }
}