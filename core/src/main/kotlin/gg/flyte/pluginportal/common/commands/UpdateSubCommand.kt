package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.InstalledPluginSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.ReleaseChannelSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.VersionSuggestionProvider
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.LocalPluginCache.installUpdate
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.ExactVersionSelection
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.Unavailable
import gg.flyte.pluginportal.common.types.describe
import gg.flyte.pluginportal.common.types.whyUnavailable
import gg.flyte.pluginportal.common.types.withOtherServerTypes
import gg.flyte.pluginportal.common.types.minecraftMismatchWarning
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.exactCompatibleVersionWithFallback
import gg.flyte.pluginportal.common.util.SharedComponents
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
        @Optional @Flag("version") @Named("version") @SuggestWith(VersionSuggestionProvider::class) versionNumber: String? = null,
        @Optional @Switch(value = "ignoreServerType", shorthand = 'T') ignoreServerType: Boolean = false,
        @Optional @Switch(value = "ignoreMinecraftVersion", shorthand = 'M') ignoreMinecraftVersion: Boolean = false,
        @Optional @Flag("server") @SuggestWith(ServerTargetSuggestionProvider::class) server: String? = null,
        @Optional @Flag(value = "servers", shorthand = 'S') @SuggestWith(ServerTargetSuggestionProvider::class) servers: String? = null,
    ) {
        if (ServerTargets.requested(actor, server, servers) { selection ->
            require(!ignoreOutdated && !refresh) { "Remote updates do not support --ignoreOutdated or --refresh." }
            require(!ignoreServerType) { "Remote updates do not support --ignoreServerType. Run the update in that server's console." }
            ServerTargets.change(actor, selection, "update", name, byId, versionNumber, channel, ignoreMinecraftVersion)
        }) return

        LocalPluginCache.searchPluginsWithFeedback(
            audience,
            name,
            byId,
            ifSingle = { plugin: LocalPlugin -> handleSinglePlugin(audience, plugin, ignoreOutdated, refresh, channel, versionNumber, ignoreServerType, ignoreMinecraftVersion) }.async(),
            ifMore = { plugins: List<LocalPlugin> ->
                sendLocalPluginListMessage(
                    audience,
                    "Multiple plugins found, click one to prompt update command",
                    plugins,
                    "update",
                    buildUpdateSuggestionSuffix(ignoreOutdated, refresh, channel, versionNumber, ignoreServerType, ignoreMinecraftVersion)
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
        ignoreServerType: Boolean,
        ignoreMinecraftVersion: Boolean,
    ) {
        val targetChannel = channel?.takeIf { it.isNotBlank() }
        val exactVersionNumber = versionNumber?.takeIf { it.isNotBlank() }
        val serverTypes = currentServerTypePreference().let { if (ignoreServerType) it.withOtherServerTypes() else it }
        val minecraftVersion = if (ignoreMinecraftVersion) null else currentMinecraftVersion()
        var marketplacePluginOverride: Plugin? = if (refresh) {
            MarketplacePluginCache.refreshPluginById(localPlugin.platform, localPlugin.platformId)
                ?: return audience.sendFailure("Could not refresh ${localPlugin.name} from the marketplace")
        } else null
        var targetVersionOverride: Version? = null

        if (exactVersionNumber != null || ignoreServerType || ignoreMinecraftVersion) {
            val marketplacePlugin = marketplacePluginOverride
                ?: MarketplacePluginCache.getCachedPluginById(localPlugin.platform, localPlugin.platformId)
                ?: runCatching { MarketplacePluginCache.getOrFetchPluginById(localPlugin.platform, localPlugin.platformId) }.getOrNull()
                ?: return audience.sendFailure("Could not find plugin in marketplace (${localPlugin.name} with ID ${localPlugin.platformId} on ${localPlugin.platform})")
            val platformPlugin = marketplacePlugin.platform(localPlugin.platform)
                ?: return audience.sendFailure("${localPlugin.name} is not available on ${localPlugin.platform}")

            if (exactVersionNumber == null) {
                // --ignoreServerType or --ignoreMinecraftVersion alone: same target rules as a normal update,
                // with the wider server types or no Minecraft version to match.
                if (targetChannel != null) { localPlugin.preferredChannel = targetChannel; LocalPluginCache.save() }
                val fetch = { API.getPluginVersions(platformPlugin.platformWithId)?.toList() }
                targetVersionOverride = localPlugin.targetUpdateVersion(platformPlugin, serverTypes, minecraftVersion, ignoreOutdated, fetch)
                    ?: if (localPlugin.targetUpdateVersion(platformPlugin, serverTypes, minecraftVersion, true, fetch) != null) {
                        return audience.sendInfo("${localPlugin.name} ${localPlugin.version} is already up to date.")
                    } else return sendNoCompatibleUpdate(audience, localPlugin, marketplacePlugin.name,
                        (fetch() ?: platformPlugin.versions).whyUnavailable(localPlugin.preferredChannel, serverTypes, minecraftVersion))
            }
            marketplacePluginOverride = marketplacePlugin
        }

        if (exactVersionNumber != null) {
            val marketplacePlugin = marketplacePluginOverride!!
            val platformPlugin = marketplacePlugin.platform(localPlugin.platform)!! // both checked above

            val selection = platformPlugin.exactCompatibleVersionWithFallback(exactVersionNumber, targetChannel, serverTypes, minecraftVersion) {
                API.getPluginVersions(platformPlugin.platformWithId)?.toList()
            }

            targetVersionOverride = when (selection) {
                is ExactVersionSelection.Found -> selection.version
                is ExactVersionSelection.Ambiguous -> {
                    audience.sendFailure("Multiple compatible versions named $exactVersionNumber exist: ${selection.channels.joinToString(", ")}. Rerun with /pp update \"${localPlugin.platformId}\" --byId --channel <name> --version \"$exactVersionNumber\".")
                    return
                }
                ExactVersionSelection.NotFound -> {
                    audience.sendFailure("No compatible version found for $exactVersionNumber${targetChannel?.let { " on channel $it" } ?: ""}")
                    return
                }
            }
            marketplacePluginOverride = marketplacePlugin

            val selectedVersion = targetVersionOverride ?: return audience.sendFailure("No compatible version found for $exactVersionNumber")
            val alreadyOnExactVersion = localPlugin.matchesVersion(selectedVersion)
            if (alreadyOnExactVersion && !ignoreOutdated) {
                localPlugin.preferredChannel = selectedVersion.releaseChannel
                localPlugin.excludedFromUpdates = true
                LocalPluginCache.save()
                audience.sendSuccess("${localPlugin.name} is already on $exactVersionNumber and is excluded from updateAll.")
                return
            }
        } else if (targetChannel != null) {
            localPlugin.preferredChannel = targetChannel
            LocalPluginCache.save()
        }

        val updateTarget = marketplacePluginOverride?.let { localPlugin.targetUpdateVersion(it) }
        val isUpToDate = marketplacePluginOverride?.let { updateTarget == null } ?: localPlugin.isUpToDate
        if (exactVersionNumber == null && targetVersionOverride == null && isUpToDate) {
            val plugin = marketplacePluginOverride ?: runCatching { localPlugin.marketplacePlugin }.getOrNull()
            val reason = plugin?.let { localPlugin.whyNoCompatibleUpdate(it) }
            if (reason != null) return sendNoCompatibleUpdate(audience, localPlugin, plugin.name, reason)
            if (!ignoreOutdated) return audience.sendSuccess("Plugin is already up to date")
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
            preferredChannelOverride = if (exactVersionNumber != null) targetVersionOverride?.releaseChannel else null,
            excludedFromUpdatesOverride = if (exactVersionNumber != null) true else localPlugin.excludedFromUpdates,
        )

        if (response.success) {
            val installedVersion = response.meta?.version ?: targetVersionOverride?.versionNumber ?: updateTarget?.versionNumber ?: "unknown"
            audience.sendMessage(
                SharedComponents.successfullyUpdatedPlugin(
                    localPlugin.name,
                    localPlugin.version,
                    installedVersion,
                    targetPlatform,
                )
            )
            if (ignoreMinecraftVersion) targetVersionOverride?.minecraftMismatchWarning(localPlugin.name, currentMinecraftVersion())?.let(audience::sendWarning)
            if (exactVersionNumber != null) audience.sendInfo("${localPlugin.name} is excluded from updateAll because you installed a specific version.")
        } else {
            response.alertFailure(audience)
        }
    }

    /** The installed build stays. Offers the prerelease channel, or skipping the Minecraft check, when either would fit. */
    private fun sendNoCompatibleUpdate(audience: Audience, localPlugin: LocalPlugin, pluginName: String, reason: Unavailable) {
        val message = reason.describe(pluginName, currentServerTypePreference(), currentMinecraftVersion()) + " The installed version stays."
        if (reason is Unavailable.OtherMinecraftVersions) return audience.sendFailure(message, "To update anyway, run: ",
            "/pp update ${localPlugin.platformId.quotedArgument()} --byId --ignoreMinecraftVersion")
        if (reason is Unavailable.OtherServerType) return audience.sendFailure(message, "To update anyway, run: ",
            "/pp update ${localPlugin.platformId.quotedArgument()} --byId --ignoreServerType")
        val channel = (reason as? Unavailable.Prerelease)?.version?.releaseChannel
            ?: return audience.sendFailure(message)
        audience.sendFailure(message, "To switch to that channel, run: ", "/pp update ${localPlugin.platformId.quotedArgument()} --byId --channel ${channel.quotedArgument()}")
    }

    private fun buildUpdateSuggestionSuffix(ignoreOutdated: Boolean, refresh: Boolean, channel: String?, versionNumber: String?, ignoreServerType: Boolean, ignoreMinecraftVersion: Boolean): String {
        val parts = mutableListOf<String>()
        if (ignoreOutdated) parts += "--ignoreOutdated"
        if (refresh) parts += "--refresh"
        channel?.takeIf { it.isNotBlank() }?.let { parts += "--channel \"$it\"" }
        versionNumber?.takeIf { it.isNotBlank() }?.let { parts += "--version \"$it\"" }
        if (ignoreServerType) parts += "--ignoreServerType"
        if (ignoreMinecraftVersion) parts += "--ignoreMinecraftVersion"
        return if (parts.isEmpty()) "" else " ${parts.joinToString(" ")}"
    }
}
