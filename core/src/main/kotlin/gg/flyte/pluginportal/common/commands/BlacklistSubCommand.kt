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
                if (full && page != null) return@async audience.sendFailure("Use --full or --page, not both.")
                val configured = Config.getUpdateAllExclusions()
                val blacklisted = LocalPluginCache
                    .filter { Config.updateAllExclusion(it, configured) != null && it.name != PluginPortalBase.plugin.description.name }
                    .sortedBy { it.name }

                if (blacklisted.isEmpty()) return@async audience.sendInfo("No plugins are blacklisted from updateAll.")

                val rows = blacklisted.map { plugin ->
                    "Skipped by updateAll" to {
                        line(value(plugin.name), meta("  ${plugin.platform.displayName}" + if (plugin.excludedFromUpdates) "" else "  in config.yml"))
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
                audience.sendSuccess(if (plugin.excludedFromUpdates) "updateAll now skips ${plugin.name}." else "updateAll now includes ${plugin.name}.")
                val configReason = Config.updateAllExclusion(plugin)
                if (!plugin.excludedFromUpdates && configReason != null) {
                    audience.sendInfo("updateAll still skips ${plugin.name}: it is $configReason.")
                }
            }.async(),
            ifMore = { plugins: List<LocalPlugin> ->
                sendLocalPluginListMessage(
                    audience,
                    "Choose a plugin to blacklist",
                    plugins,
                    "blacklist"
                )
            },
        )
    }
}
