package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.InstalledPluginSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.ReleaseChannelSuggestionProvider
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.LocalPluginCache.installUpdate
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.ExactVersionSelection
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.Unavailable
import gg.flyte.pluginportal.common.types.reason
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.exactCompatibleVersionWithFallback
import gg.flyte.pluginportal.common.util.SharedComponents.sendUpdated
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.util.currentMinecraftVersion
import gg.flyte.pluginportal.common.util.currentServerTypePreference
import net.kyori.adventure.audience.Audience
import revxrsal.commands.annotation.*
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.plugin.network.ServerTargets
import gg.flyte.pluginportal.plugin.network.ServerTargetSuggestionProvider

@Command("pp", "pluginportal", "ppm")
class UpdateSubCommand {

    @EnabledCommand(Features.UPDATE)
    @Subcommand("update")
    @CommandPermission("pluginportal.maintain.update")
    fun updateCommand(
        audience: Audience,
        actor: PortalCommandActor,
        @Named("name") @SuggestWith(InstalledPluginSuggestionProvider::class) name: String,
        @Switch("byId") byId: Boolean = false, // @Suggest("--byId", "--ignoreOutdated", "-b", "-i", "-bi")
        @Switch("ignoreOutdated") ignoreOutdated: Boolean = false,
        @Switch("refresh") refresh: Boolean = false,
        @Optional @Flag("channel") @SuggestWith(ReleaseChannelSuggestionProvider::class) channel: String? = null,
        @Optional @Flag("version") @Named("version") versionNumber: String? = null,
        @Optional @Flag("server") @SuggestWith(ServerTargetSuggestionProvider::class) server: String? = null,
        @Optional @Flag(value = "servers", shorthand = 'S') @SuggestWith(ServerTargetSuggestionProvider::class) servers: String? = null,
    ) {
        if (ServerTargets.requested(actor, server, servers) { selection ->
            require(!ignoreOutdated && !refresh) { "Remote updates do not support --ignoreOutdated or --refresh." }
            ServerTargets.change(actor, selection, "update", name, byId, versionNumber, channel)
        }) return

        LocalPluginCache.searchPluginsWithFeedback(
            audience,
            name,
            byId,
            ifSingle = { plugin: LocalPlugin -> handleSinglePlugin(audience, plugin, ignoreOutdated, refresh, channel, versionNumber) }.async(),
            ifMore = { plugins: List<LocalPlugin> ->
                sendLocalPluginListMessage(
                    audience,
                    "Choose a plugin to update",
                    plugins,
                    "update",
                    buildUpdateSuggestionSuffix(ignoreOutdated, refresh, channel, versionNumber)
                )
            },

        )
    }

    private fun handleSinglePlugin(
        audience: Audience,
        localPlugin: LocalPlugin,
        ignoreOutdated: Boolean,
        refresh: Boolean,
        channel: String?,
        versionNumber: String?,
    ) {
        val targetChannel = channel?.takeIf { it.isNotBlank() }
        val exactVersionNumber = versionNumber?.takeIf { it.isNotBlank() }
        var marketplacePluginOverride: Plugin? = if (refresh) {
            MarketplacePluginCache.refreshPluginById(localPlugin.platform, localPlugin.platformId)
                ?: return audience.sendFailure("Can't refresh ${localPlugin.name}: the marketplace did not answer.")
        } else null
        var targetVersionOverride: Version? = null

        if (exactVersionNumber != null) {
            val marketplacePlugin = marketplacePluginOverride
                ?: MarketplacePluginCache.getCachedPluginById(localPlugin.platform, localPlugin.platformId)
                ?: runCatching { MarketplacePluginCache.getOrFetchPluginById(localPlugin.platform, localPlugin.platformId) }.getOrNull()
                ?: return audience.sendFailure("Can't update ${localPlugin.name}: ${localPlugin.platform.displayName} has no project with ID ${localPlugin.platformId}.")
            val platformPlugin = marketplacePlugin.platform(localPlugin.platform)
                ?: return audience.sendFailure("Can't update ${localPlugin.name}: it is no longer on ${localPlugin.platform.displayName}.")
            val serverTypes = currentServerTypePreference()
            val minecraftVersion = currentMinecraftVersion()

            val selection = platformPlugin.exactCompatibleVersionWithFallback(exactVersionNumber, targetChannel, serverTypes, minecraftVersion) {
                API.getPluginVersions(platformPlugin.platformWithId)?.toList()
            }

            targetVersionOverride = when (selection) {
                is ExactVersionSelection.Found -> selection.version
                is ExactVersionSelection.Ambiguous -> {
                    audience.sendFailure("Can't update ${localPlugin.name} to $exactVersionNumber: builds with that name exist in ${selection.channels.joinToString(", ")}.",
                        audience.nextStep("Choose one with:", "Choose a channel", "Fill in the command, then add the channel.",
                            "/pp update \"${localPlugin.platformId}\" --byId --channel <name> --version \"$exactVersionNumber\""))
                    return
                }
                ExactVersionSelection.NotFound -> {
                    audience.sendFailure("Can't update ${localPlugin.name}: no compatible version $exactVersionNumber${targetChannel?.let { " in the $it channel" } ?: ""}.")
                    return
                }
            }
            marketplacePluginOverride = marketplacePlugin

            val selectedVersion = targetVersionOverride ?: return audience.sendFailure("Can't update ${localPlugin.name}: no compatible version $exactVersionNumber.")
            val alreadyOnExactVersion = localPlugin.matchesVersion(selectedVersion)
            if (alreadyOnExactVersion && !ignoreOutdated) {
                localPlugin.preferredChannel = selectedVersion.releaseChannel
                localPlugin.excludedFromUpdates = true
                LocalPluginCache.save()
                audience.sendSuccess("${localPlugin.name} is already on $exactVersionNumber. updateAll now skips it.")
                return
            }
        } else if (targetChannel != null) {
            localPlugin.preferredChannel = targetChannel
            LocalPluginCache.save()
        }

        val updateTarget = marketplacePluginOverride?.let { localPlugin.targetUpdateVersion(it) }
        val isUpToDate = marketplacePluginOverride?.let { updateTarget == null } ?: localPlugin.isUpToDate
        if (exactVersionNumber == null && isUpToDate) {
            val plugin = marketplacePluginOverride ?: runCatching { localPlugin.marketplacePlugin }.getOrNull()
            val reason = plugin?.let { localPlugin.whyNoCompatibleUpdate(it) }
            if (reason != null) return sendNoCompatibleUpdate(audience, localPlugin, plugin.name, reason)
            if (!ignoreOutdated) return audience.sendInfo("${localPlugin.name} ${localPlugin.version} is already up to date.")
        }

        audience.sendMessage(progress("Updating", localPlugin.name))

        val targetPlatform = localPlugin.platform
        val targetMessage = "${localPlugin.name} from $targetPlatform with ID ${localPlugin.platformId}"

        PortalLogger.log(audience, PortalLogger.Action.INITIATED_UPDATE, targetMessage)

        val response = localPlugin.installUpdate(
            audience,
            ignoreOutdated,
            marketplacePluginOverride,
            targetVersionOverride,
            preferredChannelOverride = targetVersionOverride?.releaseChannel,
            excludedFromUpdatesOverride = if (exactVersionNumber != null) true else localPlugin.excludedFromUpdates,
        )

        if (response.success) {
            val installedVersion = response.meta?.version ?: targetVersionOverride?.versionNumber ?: updateTarget?.versionNumber ?: "unknown"
            audience.sendUpdated(localPlugin.name, localPlugin.version, installedVersion, targetPlatform)
            if (exactVersionNumber != null) audience.sendInfo("updateAll skips ${localPlugin.name} because you chose a specific version.")
        } else {
            response.alertFailure(audience, "update ${localPlugin.name}")
        }
    }

    /** The installed build stays; only a channel switch is offered, since update has no compatibility overrides. */
    private fun sendNoCompatibleUpdate(audience: Audience, localPlugin: LocalPlugin, pluginName: String, reason: Unavailable) {
        val message = "Can't update $pluginName: ${reason.reason(currentServerTypePreference(), currentMinecraftVersion())}. ${localPlugin.version} stays installed."
        val channel = (reason as? Unavailable.Prerelease)?.version?.releaseChannel
            ?: return audience.sendFailure(message)
        audience.sendFailure(message, audience.nextStep("To switch to that channel, run:", "Switch to $channel",
            "Follow the $channel channel and update ${localPlugin.name} to its newest build.",
            "/pp update ${localPlugin.platformId.quotedArgument()} --byId --channel ${channel.quotedArgument()}"))
    }

    private fun buildUpdateSuggestionSuffix(ignoreOutdated: Boolean, refresh: Boolean, channel: String?, versionNumber: String?): String {
        val parts = mutableListOf<String>()
        if (ignoreOutdated) parts += "--ignoreOutdated"
        if (refresh) parts += "--refresh"
        channel?.takeIf { it.isNotBlank() }?.let { parts += "--channel \"$it\"" }
        versionNumber?.takeIf { it.isNotBlank() }?.let { parts += "--version \"$it\"" }
        return if (parts.isEmpty()) "" else " ${parts.joinToString(" ")}"
    }
}
