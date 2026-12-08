package gg.flyte.pluginportal.plugin.commands

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.v4.ChangeOptions
import gg.flyte.pluginportal.common.v4.ChangeResult
import gg.flyte.pluginportal.common.v4.PluginChanges
import gg.flyte.pluginportal.common.v4.V4Target
import gg.flyte.pluginportal.common.v4.refusal
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.logging.Paste
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.logging.logText
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.GSON
import gg.flyte.pluginportal.common.util.SharedComponents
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
                    return@async audience.sendFailure("Invalid URL. Please provide a valid MCLogs URL")
                }

                // Initial message
                audience.sendInfo("Fetching plugin list from MCLogs...")

                // Get raw content from MCLogs
                val id = url.substringAfterLast("/")
                val content = Paste.getRawContent(id)
                val entries = GSON.fromJson(content, Array<ExportEntry>::class.java)
                val platformIds = entries.map { it.platformWithId }

                if (platformIds.isEmpty()) {
                    return@async audience.sendFailure("No plugins found in the import file")
                }

                // Get plugin details from API
                val pluginMap: Map<MarketplacePlatform, Map<String, Plugin?>> = API.getAllPluginsByPlatformIds(platformIds.toList()) ?: return@async audience.sendFailure("Failed to fetch plugin details")
                val plugins = entries.map { entry ->
                    entry to pluginMap[entry.platform]?.get(entry.platformId)
                }

                // Build initial message
                var messageComponent: TextComponent = text("")
                    .append(status(Status.INFO, "Found ${plugins.size} plugins to import:"))
                    .append(newline())
                    .append(newline())

                // List all plugins to be installed
                plugins.forEach { (entry, plugin) ->
                    val platform = plugin?.platform(entry.platform)?.platform
                    messageComponent = messageComponent
                        .append(textSecondary(" • "))
                        .append(textPrimary(plugin?.name ?: entry.platformId))
                        .append(text(" from ", NamedTextColor.DARK_GRAY))
                        .append(text(platform?.name ?: "NOT FOUND", NamedTextColor.AQUA))
                        .append(newline())
                }

                audience.sendMessage(messageComponent.boxed())

                // Install each plugin
                audience.sendInfo("Starting installation of ${plugins.size} plugins...")

                var successCount = 0
                var skipCount = 0
                var failCount = 0

                for ((entry, plugin) in plugins.mapNotNull { (entry, plugin) -> plugin?.let { entry to it } }) {
                    if (LocalPluginCache.hasPlugin(plugin)) {
                        skipCount++
                        audience.sendMessage(status(Status.WARNING, "Skipping ${plugin.name} (already installed)").append(newline()))
                        continue
                    }

                    try {
                        val platform = plugin.platform(entry.platform)?.platform

                        audience.sendMessage(
                            startLine()
                                .appendSecondary("Installing ")
                                .appendPrimary(plugin.name)
                                .append(text(" from ", NamedTextColor.DARK_GRAY))
                                .append(text(platform?.name ?: "NOT FOUND", NamedTextColor.AQUA))
                                .appendSecondary("...")
                                .append(endLine())
                        )

                        if (platform == null) {
                            audience.sendFailure("Could not find ${entry.platform.displayName} data for ${plugin.name}")
                            failCount++
                            continue
                        }

                        when (val result = PluginChanges.install(V4Target.of(plugin), platform, ChangeOptions(
                            channel = entry.channel,
                            // A held plugin comes back at the version it was held at; the rest get the newest.
                            version = entry.version.takeIf { entry.excluded == true },
                        ))) {
                            is ChangeResult.Done -> {
                                audience.sendMessage(SharedComponents.successfullyInstalledPlugin(plugin.name, result.plugin.version, platform, restart = false))
                                successCount++
                            }
                            is ChangeResult.Refused -> { audience.sendFailure(result.answer.refusal()); failCount++ }
                            is ChangeResult.Failed -> { audience.sendFailure(result.reason); failCount++ }
                            is ChangeResult.UpToDate, is ChangeResult.AlreadyOn -> skipCount++
                        }

                        // Add delay between installations
                        Thread.sleep(250)
                    } catch (e: Exception) {
                        failCount++
                        PortalLogger.warn("Import of ${plugin.name} failed: ${e.logText()}")
                        audience.sendMessage(
                            status(Status.FAILURE, "Failed to install ${plugin.name}: ${e.message}").boxed()
                        )
                    }
                }

                // Final summary
                audience.sendMessage(
                    status(
                        if (failCount == 0) Status.SUCCESS else Status.WARNING,
                        "Import complete: $successCount installed, $skipCount skipped, $failCount failed"
                    ).boxed()
                )

            } catch (e: Exception) {
                val reason = e.message ?: e::class.simpleName
                PortalLogger.warn("Import stopped: ${e.logText()}")
                audience.sendMessage(
                    status(Status.FAILURE, "Failed to import plugins: $reason").boxed()
                )
                PortalLogger.warn("Failed to import plugins: $reason")
            }
        }
    }
}
