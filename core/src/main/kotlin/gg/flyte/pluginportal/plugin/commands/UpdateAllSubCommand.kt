package gg.flyte.pluginportal.plugin.commands

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.util.isPluginPortal
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.logging.logText
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.v4.InstallOutcome
import gg.flyte.pluginportal.common.v4.PluginChanges
import gg.flyte.pluginportal.common.v4.ResolveQuery
import gg.flyte.pluginportal.common.v4.UpdateAllStep
import gg.flyte.pluginportal.common.v4.V4Api
import gg.flyte.pluginportal.common.v4.V4Pick
import gg.flyte.pluginportal.common.v4.V4ProjectRef
import gg.flyte.pluginportal.common.v4.updateAllStep
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.JoinConfiguration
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
                // Plugin Portal replaces itself only through /pp upgrade: it is not one of the plugins checked here.
                val tracked = LocalPluginCache.filterNot { it.isPluginPortal || it.manualUpdateUnresolved }
                val numLocalPlugins = tracked.size
                if (numLocalPlugins == 0) return@async audience.sendInfo("No plugins installed to update")

                audience.sendMessage(status(Status.INFO, "Checking $numLocalPlugins ${"plugin".plural(numLocalPlugins)} for updates..."))

                // One row per plugin, sent together in one box once every update has run.
                val rows = mutableListOf<Component>()
                fun skip(name: String, reason: String) {
                    rows += row(name).append(textDark(" skipped: $reason"))
                }

                val configured = Config.getUpdateAllExclusions()
                val (eligible, excluded) = tracked.partition { Config.updateAllExclusion(it, configured) == null }
                excluded.forEach { skip(it.name, Config.updateAllExclusion(it, configured) ?: "excluded") }

                // One POST /v4/updates for every eligible plugin; the API says which updates stay within a major version.
                val updates = linkedMapOf<LocalPlugin, Pair<V4ProjectRef, V4Pick>>()
                val reported = mutableListOf<Component>()
                if (PluginPortalBase.updateIsAvailable) {
                    reported += row("Plugin Portal").append(text(" ")).append(text(PluginPortalBase.plugin.description.version, NamedTextColor.RED))
                        .append(textDark(" → ")).append(text(PluginPortalBase.latestVersion ?: "a newer version", NamedTextColor.GREEN))
                        .append(textDark(" not installed. Run /${PluginPortalBase.plugin.commandName} upgrade"))
                }
                if (eligible.isNotEmpty()) {
                    val answers = MarketplacePluginCache.checkUpdates(eligible)
                        ?: return@async audience.sendFailure("Could not check for updates. See the console for the reason.")
                    for ((local, answer) in answers) {
                        when (val step = updateAllStep(answer)) {
                            is UpdateAllStep.Install -> updates[local] = answer.project!! to step.update
                            is UpdateAllStep.Report -> reported += row(local.name).append(text(" ")).append(text(local.version, NamedTextColor.RED))
                                .append(textDark(" → ")).append(text(step.update.version, NamedTextColor.GREEN))
                                .append(textDark(" not installed: ${step.why}. Run /pp update ${local.platformId.quotedArgument()} --byId"))
                            is UpdateAllStep.Skip -> skip(local.name, step.why)
                            UpdateAllStep.Current -> if (ignoreOutdated) {
                                val pick = V4Api.resolve(ResolveQuery(local.ref, channel = local.preferredChannel, prefer = local.platform)).orNull()?.pick
                                if (pick != null) updates[local] = answer.project!! to pick else skip(local.name, "no version fits this server")
                            }
                        }
                    }
                }
                val skipped = rows.size + reported.size

                var successCount = 0
                var failCount = 0
                val updatedRows = mutableListOf<Component>()
                for ((localPlugin, resolved) in updates) {
                    val (project, pick) = resolved
                    val oldVersion = localPlugin.version
                    try {
                        PortalLogger.log(audience, PortalLogger.Action.INITIATED_UPDATE,
                            "${localPlugin.name} from ${localPlugin.platform} with ID ${localPlugin.platformId}")
                        when (val outcome = PluginChanges.installOffered(localPlugin, project, pick)) {
                            is InstallOutcome.Installed -> {
                                successCount++
                                PortalLogger.log(audience, PortalLogger.Action.UPDATE, "${localPlugin.name} from ${localPlugin.platform} with ID ${localPlugin.platformId}")
                                updatedRows += row(localPlugin.name).append(text(" ")).append(text(oldVersion, NamedTextColor.RED))
                                    .append(textDark(" → ")).append(text(outcome.plugin.version, NamedTextColor.GREEN))
                                    .append(text(" updated", NamedTextColor.GREEN))
                            }
                            is InstallOutcome.Failed -> {
                                failCount++
                                PortalLogger.log(audience, PortalLogger.Action.FAILED_UPDATE, "${localPlugin.name} from ${localPlugin.platform}")
                                updatedRows += row(localPlugin.name).append(text(" failed: ", NamedTextColor.RED)).append(textSecondary(outcome.reason))
                            }
                        }
                        // TODO: Better delay system... Why we do this
                        Thread.sleep(250)
                    } catch (e: Exception) {
                        failCount++
                        updatedRows += row(localPlugin.name).append(text(" failed: ", NamedTextColor.RED)).append(textSecondary(e.message ?: "unknown error"))
                        PortalLogger.log(audience, PortalLogger.Action.FAILED_UPDATE, "${localPlugin.name} from ${localPlugin.platform}")
                        PortalLogger.warn("Update of ${localPlugin.name} ${pick.version} failed: ${e.logText()}")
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
                audience.sendMessage(Component.join(JoinConfiguration.newlines(), updatedRows + reported + rows + summary).boxed())

            } catch (e: Exception) {
                val reason = e.message ?: e::class.simpleName
                audience.sendFailure("Failed to process updates: $reason")
                PortalLogger.warn("updateAll stopped: ${e.logText()}")
            }
        }
    }

    private fun row(name: String): Component = Component.empty().append(textDark(" - ")).append(textPrimary(name))
}
