package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.InstalledPluginNotPortalSuggestionProvider
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.util.async
import net.kyori.adventure.audience.Audience
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Flag
import revxrsal.commands.annotation.Named
import revxrsal.commands.annotation.Optional
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.SuggestWith
import revxrsal.commands.annotation.Switch
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class BlacklistSubCommand {

    @EnabledCommand(Features.UPDATE)
    @Subcommand("blacklist")
    @CommandPermission("pluginportal.maintain.update")
    fun blacklistCommand(
        audience: Audience,
        @Optional @Named("name") @SuggestWith(InstalledPluginNotPortalSuggestionProvider::class) name: String? = null,
        @Switch("byId") byId: Boolean = false,
        @Optional @Flag("page") page: Int? = null,
        @Switch("full") full: Boolean = false,
    ) {
        if (name.isNullOrBlank()) {
            async {
                if (full && page != null) return@async audience.sendFailure("Use either --full or --page, not both")
                val configured = Config.getUpdateAllExclusions()
                val blacklisted = LocalPluginCache
                    .filter { Config.updateAllExclusion(it, configured) != null && it.name != PluginPortalBase.plugin.description.name }
                    .sortedBy { it.name }

                if (blacklisted.isEmpty()) return@async audience.sendInfo("No plugins are blacklisted from updateAll.")

                val rows = blacklisted.map { plugin ->
                    "Plugins blacklisted from updateAll" to {
                        textDark(" - ").appendPrimary(plugin.name)
                            .appendDark(" (${plugin.platform.displayName})" + if (plugin.excludedFromUpdates) "" else " config.yml")
                    }
                }
                sendPagedRows(audience, rows, page, full, "/pp blacklist")
            }
            return
        }

        LocalPluginCache.searchPluginsWithFeedback(
            audience,
            name,
            byId,
            ifSingle = { plugin: LocalPlugin ->
                plugin.excludedFromUpdates = !plugin.excludedFromUpdates
                LocalPluginCache.save()
                val state = if (plugin.excludedFromUpdates) "blacklisted from" else "removed from the blacklist for"
                audience.sendSuccess("${plugin.name} is now $state updateAll.")
                val configReason = Config.updateAllExclusion(plugin)
                if (!plugin.excludedFromUpdates && configReason != null) {
                    audience.sendInfo("${plugin.name} is still $configReason in config.yml, so updateAll skips it.")
                }
            }.async(),
            ifMore = { plugins: List<LocalPlugin> ->
                sendLocalPluginListMessage(
                    audience,
                    "Multiple plugins found, click one to toggle update blacklist",
                    plugins,
                    "blacklist"
                )
            },
        )
    }
}
