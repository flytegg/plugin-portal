package gg.flyte.pluginportal.plugin.commands

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.logging.Paste
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.GSON
import gg.flyte.pluginportal.common.util.SharedComponents.sendInstalled
import gg.flyte.pluginportal.common.util.ActionResponseString
import gg.flyte.pluginportal.common.util.async
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component.newline
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.NamedTextColor
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Named
import revxrsal.commands.annotation.Subcommand
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission


@Command("pp", "pluginportal", "ppm")
class ImportSubCommand {

    @EnabledCommand(Features.IMPORT)
    @RequiresAuth
    @Subcommand("import")
    @CommandPermission("pluginportal.manage.import")
    fun importCommand(
        audience: Audience,
        @Named("url") url: String
    ) {
        async {
            try {
                if (!url.contains("mclo.gs")) {
                    return@async audience.sendFailure("Can't import $url: use an mclo.gs link from /pp export.")
                }

                // Initial message
                audience.sendInfo("Reading the plugin list from mclo.gs…")

                // Get raw content from MCLogs
                val id = url.substringAfterLast("/")
                val content = Paste.getRawContent(id)
                val platformIds = GSON.fromJson<Array<PlatformId>>(content, Array<PlatformId>::class.java)

                if (platformIds.isEmpty()) {
                    return@async audience.sendFailure("Can't import: the list has no plugins.")
                }

                // Get plugin details from API
                val pluginMap: Map<MarketplacePlatform, Map<String, Plugin?>> = API.getAllPluginsByPlatformIds(platformIds.toList()) ?: return@async audience.sendFailure("Can't import: the marketplace did not answer.")
                val plugins = platformIds.map { platformId ->
                    platformId to pluginMap[platformId.platform]?.get(platformId.platformId)
                }

                audience.sendMessage(title("Importing ${plugins.size} ${if (plugins.size == 1) "plugin" else "plugins"}"))
                plugins.filter { it.second == null }.forEach { (platformId, _) ->
                    audience.sendFailure("Can't import ${platformId.platformId}: ${platformId.platform.displayName} has no project with that ID.")
                }

                var successCount = 0
                var skipCount = 0
                var failCount = 0

                for ((platformId, plugin) in plugins.mapNotNull { (platformId, plugin) -> plugin?.let { platformId to it } }) {
                    if (LocalPluginCache.hasPlugin(plugin)) {
                        skipCount++
                        audience.sendMessage(body("Skipped ${plugin.name}: it is already installed."))
                        continue
                    }

                    try {
                        val platform = plugin.platform(platformId.platform)?.platform

                        if (platform == null) {
                            audience.sendFailure("Can't import ${plugin.name}: it is not on ${platformId.platform.displayName}.")
                            failCount++
                            continue
                        }

                        val response = MarketplacePluginCache.installPlugin(
                            audience,
                            plugin,
                            platform,
                            Constants.INSTALL_DIRECTORY
                        )

                        if (response.success) {
                            audience.sendInstalled(plugin.name, response.meta?.version ?: "", platform, restart = false)
                            successCount++
                        } else {
                            audience.sendFailure("Can't import ${plugin.name}: ${(response as? ActionResponseString<*>)?.error?.trimEnd('.') ?: "the install failed"}.")
                            failCount++
                        }

                        // Add delay between installations
                        Thread.sleep(250)
                    } catch (e: Exception) {
                        failCount++
                        audience.sendFailure("Can't import ${plugin.name}: ${e.message}.")
                    }
                }

                // Final summary
                audience.send(if (failCount == 0) Status.SUCCESS else Status.WARNING,
                    body(listOfNotNull("Imported $successCount", "skipped $skipCount".takeIf { skipCount > 0 },
                        "failed $failCount".takeIf { failCount > 0 }).joinToString(", ") + "."),
                    *listOfNotNull(restartNote("load them").takeIf { successCount > 0 }).toTypedArray())

            } catch (e: Exception) {
                val reason = e.message ?: e::class.simpleName
                audience.sendFailure("Can't import plugins: $reason.")
                PortalLogger.warn("Failed to import plugins: $reason")
            }
        }
    }
}
