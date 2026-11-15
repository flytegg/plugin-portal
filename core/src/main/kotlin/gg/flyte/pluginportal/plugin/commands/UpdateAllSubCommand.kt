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
import gg.flyte.pluginportal.common.types.reason
import gg.flyte.pluginportal.common.util.currentMinecraftVersion
import gg.flyte.pluginportal.common.util.currentServerTypePreference
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.ActionResponseString
import gg.flyte.pluginportal.common.util.SharedComponents.sendUpdated
import gg.flyte.pluginportal.common.util.async
import net.kyori.adventure.audience.Audience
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
                if (numLocalPlugins == 0) return@async audience.sendInfo("No tracked plugins to update.")

                audience.sendMessage(title("Checking $numLocalPlugins ${"plugin".plural(numLocalPlugins)} for updates"))
                fun skip(name: String, reason: String) = audience.sendMessage(body("Skipped $name: $reason"))

                val configured = Config.getUpdateAllExclusions()
                val (eligible, excluded) = LocalPluginCache.partition { Config.updateAllExclusion(it, configured) == null }
                excluded.forEach { skip(it.name, "${Config.updateAllExclusion(it, configured)}.") }
                if (eligible.isEmpty()) return@async audience.sendInfo("No plugins can update: updateAll skips them all.")

                val marketplacePlugins = API.getAllPluginsByPlatformIds(eligible.map { it.platformWithId })
                    ?: return@async audience.sendFailure("Can't check for updates: the marketplace did not answer.")
                val updates = linkedMapOf<LocalPlugin, Pair<Plugin, gg.flyte.pluginportal.common.types.Version>>()
                var skipped = excluded.size
                for (local in eligible) {
                    try {
                        val remote = marketplacePlugins[local.platform]?.get(local.platformId)
                        if (remote == null) {
                            skipped++
                            skip(local.name, "the marketplace has no data for it.")
                            continue
                        }
                        val target = local.targetUpdateVersion(remote, includeCurrent = true)
                        if (target == null) {
                            skipped++
                            val reason = local.whyNoCompatibleUpdate(remote)?.reason(currentServerTypePreference(), currentMinecraftVersion())
                            skip(local.name, "${reason ?: "no compatible version"}.")
                        } else if (ignoreOutdated || local.targetUpdateVersion(remote) != null) {
                            updates[local] = remote to target
                        }
                    } catch (e: Exception) {
                        skipped++
                        skip(local.name, "the update check failed.")
                    }
                }
                if (updates.isEmpty()) {
                    return@async audience.sendSuccess(
                        if (skipped == 0) "All plugins are up to date."
                        else "No updates to install. Skipped $skipped."
                    )
                }

                var successCount = 0
                var failCount = 0

                for ((localPlugin, resolved) in updates) {
                    val (marketplacePlugin, targetVersion) = resolved
                    try {
                        val platform = localPlugin.platform
                        val targetMessage = "${localPlugin.name} from $platform with ID ${localPlugin.platformId}"
                        PortalLogger.log(audience, PortalLogger.Action.INITIATED_UPDATE, targetMessage)

                        val response = localPlugin.installUpdate(audience, true, marketplacePlugin, targetVersionOverride = targetVersion)

                        if (response.success) {
                            successCount++
                            audience.sendUpdated(localPlugin.name, localPlugin.version,
                                response.meta?.version ?: targetVersion.versionNumber, platform, restart = false)
                        } else {
                            failCount++
                            val error = (response as? ActionResponseString)?.error ?: "unknown error"
                            audience.sendFailure("Can't update ${localPlugin.name}: ${error.trimEnd('.')}.")
                        }

                        // TODO: Better delay system... Why we do this
                        Thread.sleep(250)

                    } catch (e: Exception) {
                        failCount++
                        audience.sendFailure("Can't update ${localPlugin.name}: ${e.message ?: e::class.simpleName}.")
                        PortalLogger.log(
                            audience,
                            PortalLogger.Action.FAILED_UPDATE,
                            "${localPlugin.name} from ${localPlugin.platform}"
                        )
                    }
                }

                LocalPluginCache.save()

                // Final summary
                val summary = listOfNotNull(
                    "Updated $successCount",
                    "failed $failCount".takeIf { failCount > 0 },
                    "skipped $skipped".takeIf { skipped > 0 },
                ).joinToString(", ") + "."
                audience.send(if (failCount == 0) Status.SUCCESS else Status.WARNING, body(summary),
                    *listOfNotNull(restartNote("apply the updates").takeIf { successCount > 0 }).toTypedArray())

            } catch (e: Exception) {
                val reason = e.message ?: e::class.simpleName
                audience.sendFailure("Can't finish updateAll: $reason.")
                PortalLogger.warn("Failed to process bulk update: $reason")
            }
        }
    }
}
