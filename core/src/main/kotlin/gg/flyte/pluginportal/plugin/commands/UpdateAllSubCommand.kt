package gg.flyte.pluginportal.plugin.commands

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.LocalPluginCache.installUpdate
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.util.currentMinecraftVersion
import gg.flyte.pluginportal.common.util.ActionResponseString
import gg.flyte.pluginportal.common.util.async
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.JoinConfiguration
import gg.flyte.pluginportal.common.types.Unavailable
import net.kyori.adventure.text.format.NamedTextColor
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.Switch
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class UpdateAllSubCommand {


    private fun String.plural(num: Int, suffix: String = "s") = this + (if (num == 1) "" else suffix)
    private fun String.plural(list: Collection<*>, suffix: String = "s") = plural(list.size, suffix)

    @EnabledCommand(Features.UPDATE)
    @RequiresAuth
    @Subcommand("updateAll")
    @CommandPermission("pluginportal.maintain.update")
    fun updateAllCommand(
        audience: Audience,
        @Switch("ignoreOutdated") ignoreOutdated: Boolean = false,
    ) {
        async {
            try {
                val numLocalPlugins = LocalPluginCache.size
                if (numLocalPlugins == 0) return@async audience.sendInfo("No plugins installed to update")

                audience.sendMessage(status(Status.INFO, "Checking $numLocalPlugins ${"plugin".plural(numLocalPlugins)} for updates..."))

                // One row per plugin, sent together in one box once every update has run.
                val rows = mutableListOf<Component>()
                fun skip(name: String, reason: String) {
                    rows += row(name).append(textDark(" skipped: $reason"))
                }

                val configured = Config.getUpdateAllExclusions()
                val (eligible, excluded) = LocalPluginCache.partition { Config.updateAllExclusion(it, configured) == null }
                excluded.forEach { skip(it.name, Config.updateAllExclusion(it, configured) ?: "excluded") }

                val updates = linkedMapOf<LocalPlugin, Pair<Plugin, gg.flyte.pluginportal.common.types.Version>>()
                if (eligible.isNotEmpty()) {
                    val marketplacePlugins = API.getAllPluginsByPlatformIds(eligible.map { it.platformWithId })
                        ?: return@async audience.sendFailure("Failed to fetch plugin details from marketplace")
                    for (local in eligible) {
                        try {
                            val remote = marketplacePlugins[local.platform]?.get(local.platformId)
                            if (remote == null) {
                                skip(local.name, "marketplace data is unavailable")
                                continue
                            }
                            val target = local.targetUpdateVersion(remote, includeCurrent = true)
                            if (target == null) {
                                skip(local.name, local.whyNoCompatibleUpdate(remote)?.shortReason() ?: "no compatible version")
                            } else if (ignoreOutdated || local.targetUpdateVersion(remote) != null) {
                                updates[local] = remote to target
                            }
                        } catch (e: Exception) {
                            skip(local.name, "could not check for updates")
                        }
                    }
                }
                val skipped = rows.size

                var successCount = 0
                var failCount = 0
                val updatedRows = mutableListOf<Component>()
                for ((localPlugin, resolved) in updates) {
                    val (marketplacePlugin, targetVersion) = resolved
                    val oldVersion = localPlugin.version
                    try {
                        PortalLogger.log(audience, PortalLogger.Action.INITIATED_UPDATE,
                            "${localPlugin.name} from ${localPlugin.platform} with ID ${localPlugin.platformId}")
                        val response = localPlugin.installUpdate(audience, true, marketplacePlugin, targetVersionOverride = targetVersion)
                        if (response.success) {
                            successCount++
                            updatedRows += row(localPlugin.name).append(text(" ")).append(text(oldVersion, NamedTextColor.RED))
                                .append(textDark(" → ")).append(text(response.meta?.version ?: targetVersion.versionNumber, NamedTextColor.GREEN))
                                .append(text(" updated", NamedTextColor.GREEN))
                        } else {
                            failCount++
                            val reason = (response as? ActionResponseString)?.error ?: "see the console"
                            updatedRows += row(localPlugin.name).append(text(" failed: ", NamedTextColor.RED)).append(textSecondary(reason))
                        }
                        // TODO: Better delay system... Why we do this
                        Thread.sleep(250)
                    } catch (e: Exception) {
                        failCount++
                        updatedRows += row(localPlugin.name).append(text(" failed: ", NamedTextColor.RED)).append(textSecondary(e.message ?: "unknown error"))
                        PortalLogger.log(audience, PortalLogger.Action.FAILED_UPDATE, "${localPlugin.name} from ${localPlugin.platform}")
                    }
                }
                if (successCount > 0) LocalPluginCache.save()

                val summary = when {
                    updates.isEmpty() && skipped == 0 -> status(Status.SUCCESS, "All plugins are up to date!")
                    updates.isEmpty() -> status(Status.INFO, "No updates to install. $skipped ${"plugin".plural(skipped)} skipped.")
                    else -> status(if (failCount == 0) Status.SUCCESS else Status.WARNING,
                        "$successCount updated, $failCount failed, $skipped skipped")
                        .let { if (successCount > 0) it.append(text(" (restart to apply)", NamedTextColor.YELLOW)) else it }
                }
                audience.sendMessage(Component.join(JoinConfiguration.newlines(), updatedRows + rows + summary).boxed())

            } catch (e: Exception) {
                val reason = e.message ?: e::class.simpleName
                audience.sendFailure("Failed to process updates: $reason")
                PortalLogger.warn("Failed to process bulk update: $reason")
            }
        }
    }

    private fun row(name: String): Component = Component.empty().append(textDark(" - ")).append(textPrimary(name))

    /** A few words for an updateAll row; the full explanation is on /pp update <plugin>. */
    private fun Unavailable.shortReason(): String = when (this) {
        is Unavailable.OtherMinecraftVersions -> "no build for Minecraft ${currentMinecraftVersion() ?: "this version"}"
        is Unavailable.OtherServerType, is Unavailable.NoServerBuild -> "no build for this server type"
        is Unavailable.Prerelease -> "only a ${version.releaseChannel ?: "prerelease"} build fits"
        is Unavailable.EmptyChannel -> "no $channel builds"
        is Unavailable.VersionNotFound -> "version $versionNumber not found"
    }
}
