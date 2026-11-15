package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.adapters.DownloadManager
import gg.flyte.pluginportal.common.adapters.DownloadRequest
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.MarketplaceArguments
import gg.flyte.pluginportal.common.commands.lamp.MarketplacePluginSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.MarketplaceSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.NoSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.channelArgument
import gg.flyte.pluginportal.common.commands.lamp.fromArgument
import gg.flyte.pluginportal.common.commands.lamp.ReleaseChannelSuggestionProvider
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.ExactVersionSelection
import gg.flyte.pluginportal.common.types.InstallChoice
import gg.flyte.pluginportal.common.types.Unavailable
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.VersionSelection
import gg.flyte.pluginportal.common.types.choice
import gg.flyte.pluginportal.common.types.describe
import gg.flyte.pluginportal.common.types.prereleaseNotice
import gg.flyte.pluginportal.common.types.choiceHover
import gg.flyte.pluginportal.common.types.minecraftMismatchWarning
import gg.flyte.pluginportal.common.types.exactCompatibleVersionWithFallback
import gg.flyte.pluginportal.common.types.selectNewestCompatibleVersion
import gg.flyte.pluginportal.common.types.whyUnavailable
import gg.flyte.pluginportal.common.types.withOtherServerTypes
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.SharedComponents.sendInstalled
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.util.currentMinecraftVersion
import gg.flyte.pluginportal.common.util.currentServerTypePreference
import gg.flyte.pluginportal.common.util.download
import gg.flyte.pluginportal.common.util.missingDependencies
import gg.flyte.pluginportal.common.util.sendMissingDependencies
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.managers.LocalPluginCache.findFile
import net.kyori.adventure.audience.Audience
import revxrsal.commands.annotation.*
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.plugin.network.ServerTargets
import gg.flyte.pluginportal.plugin.network.ServerTargetSuggestionProvider
import java.io.File

@Command("pp", "pluginportal", "ppm")
class InstallSubCommand {

    @EnabledCommand(Features.INSTALL)
    @Subcommand("install")
    @CommandPermission("pluginportal.manage.install")
    fun installCommand(
        audience: Audience,
        actor: PortalCommandActor,
        @Named("name") @SuggestWith(MarketplacePluginSuggestionProvider::class) name: String,
        @Optional @Named("platform") @SuggestWith(NoSuggestionProvider::class) positionalPlatform: MarketplacePlatform? = null,
        @Optional @Named("channel") @SuggestWith(NoSuggestionProvider::class) positionalChannel: String? = null,
        @Optional @Flag("from") @Named("from") @SuggestWith(MarketplaceSuggestionProvider::class) from: MarketplacePlatform? = null,
        @Optional @Flag("channel") @Named("channelFlag") @SuggestWith(ReleaseChannelSuggestionProvider::class) channelFlag: String? = null,
        @Optional @Switch("byId") byId: Boolean = false,
        @Optional @Switch(value="exact", shorthand='e') exact: Boolean = false,
        @Optional @Flag("version") @Named("version") versionNumber: String? = null,
        @Optional @Flag("page") page: Int? = null,
        @Optional @Switch(value = "ignoreServerType", shorthand = 'T') ignoreServerType: Boolean = false,
        @Optional @Switch(value = "ignoreMinecraftVersion", shorthand = 'M') ignoreMinecraftVersion: Boolean = false,
        @Optional @Flag("server") @SuggestWith(ServerTargetSuggestionProvider::class) server: String? = null,
        @Optional @Flag(value = "servers", shorthand = 'S') @SuggestWith(ServerTargetSuggestionProvider::class) servers: String? = null,
    ) {
        val platform = MarketplaceArguments.marketplace(positionalPlatform, from)
        val channel = MarketplaceArguments.channel(positionalChannel, channelFlag)
        if (ServerTargets.requested(actor, server, servers) { selection ->
            require(!ignoreServerType) { "Remote installs do not support --ignoreServerType. Run the install in that server's console." }
            ServerTargets.install(actor, selection, name, platform, byId, exact, versionNumber, channel, ignoreMinecraftVersion)
        }) return

        
        // Handle marketplace plugin installation
        MarketplacePluginCache.handlePluginSearchFeedback(
            audience,
            name,
            platform,
            byId,
            exact = exact,
            ifSingle = { plugin ->
                async {
                    if (LocalPluginCache.hasPlugin(plugin)) {
                        audience.sendInfo("${plugin.name} is already installed.")
                        return@async
                    }

//                    val request = DownloadRequest(
//                        plugin = plugin,
//                        targetDirectory = File("plugins"),
//                        versionFilter = channel,
//                        audience = audience
//                    )

                    if (platform != null && !Config.isDownloadPlatformEnabled(platform)) {
                        audience.sendFailure("Can't install ${plugin.name}: downloads from ${platform.displayName} are off in config.yml.")
                        return@async
                    }

                    val targetChannel = channel?.takeIf { it.isNotBlank() }
                    val targetPlatform = platform?.let { plugin.platform(it) } ?: plugin.platforms.bestDownloadable
                    if (targetPlatform == null) {
                        audience.sendFailure("Can't install ${plugin.name}: no enabled marketplace offers it. Check DownloadPlatforms.Disabled in config.yml.")
                        return@async
                    }

                    val runtimeTypes = currentServerTypePreference()
                    val serverTypes = if (ignoreServerType) runtimeTypes.withOtherServerTypes() else runtimeTypes
                    val minecraftVersion = if (ignoreMinecraftVersion) null else currentMinecraftVersion()
                    val exactVersionNumber = versionNumber?.takeIf { it.isNotBlank() }
                    val requested = InstallChoice(targetChannel, exactVersionNumber, ignoreServerType, ignoreMinecraftVersion)
                    var fetched: List<Version>? = null
                    val fetchVersions = { API.getPluginVersions(targetPlatform.platformWithId)?.toList().also { fetched = it } }
                    val refuse = { reason: Unavailable ->
                        val message = reason.describe(plugin.name, runtimeTypes, minecraftVersion)
                        val offer = reason.choice
                        if (offer == null) audience.sendFailure(message)
                        else audience.sendFailure(message, audience.nextStep(offer.lead, offer.label, reason.choiceHover(minecraftVersion) ?: offer.does,
                            (requested + offer).installCommand(targetPlatform.platformId, targetPlatform.platform)))
                    }
                    val targetVersion = if (exactVersionNumber != null) {
                        val selection = targetPlatform.exactCompatibleVersionWithFallback(exactVersionNumber, targetChannel, serverTypes, minecraftVersion, fetchVersions)

                        when (selection) {
                            is ExactVersionSelection.Found -> selection.version
                            is ExactVersionSelection.Ambiguous -> {
                                audience.sendFailure("Can't install ${plugin.name} $exactVersionNumber: builds with that name exist in ${selection.channels.joinToString(", ")}.",
                                    audience.nextStep("Choose one with:", "Choose a channel", "Fill in the command, then add the channel.",
                                        "/pp install ${name.quotedArgument()}${targetPlatform.platform.fromArgument()} --channel <channel> --exact --version ${exactVersionNumber.quotedArgument()}"))
                                return@async
                            }
                            ExactVersionSelection.NotFound -> {
                                refuse((fetched ?: targetPlatform.versions).whyUnavailable(targetChannel, serverTypes, minecraftVersion, exactVersionNumber))
                                return@async
                            }
                        }
                    } else {
                        when (val selection = targetPlatform.selectNewestCompatibleVersion(targetChannel, serverTypes, minecraftVersion, fetchVersions)) {
                            is VersionSelection.Found -> selection.version
                            is VersionSelection.Refused -> {
                                refuse(selection.reason)
                                return@async
                            }
                        }
                    }

                    audience.sendMessage(progress("Installing", plugin.name))

                    val newPlugin = plugin.download(
                        update = false,
                        marketplacePlatform = targetPlatform.platform,
                        audience = audience,
                        version = targetVersion,
                        preferredChannel = if (exactVersionNumber != null) targetVersion.releaseChannel else targetChannel,
                        excludedFromUpdates = exactVersionNumber != null,
                    )

//                    val result = DownloadManager.download(request)
                    
                    if (newPlugin != null) {
                        audience.sendInstalled(plugin.name, newPlugin.version, newPlugin.platform)
                        if (ignoreMinecraftVersion) targetVersion.minecraftMismatchWarning(plugin.name, currentMinecraftVersion())?.let { audience.sendWarning(it) }
                        if (targetChannel == null && exactVersionNumber == null) targetVersion.prereleaseNotice(plugin.name)?.let(audience::sendInfo)
                        newPlugin.findFile()?.let(PluginPortalBase.plugin::missingDependencies)
                            ?.let { audience.sendMissingDependencies(plugin.name, it, PluginPortalBase.plugin.commandName, targetVersion.dependencies.orEmpty(), targetPlatform.platform) }
                        if (exactVersionNumber != null) audience.sendInfo("updateAll skips ${plugin.name} because you chose a specific version.")
                    }
                }
            },
            ifMore = {
                val suffix = buildInstallSuggestionSuffix(platform, channel, exact, versionNumber, ignoreServerType, ignoreMinecraftVersion)
                sendPluginListMessage(
                    audience,
                    "Choose a plugin to install",
                    it,
                    "install",
                    suffix,
                    page = page,
                    pageCommand = "/pp install ${name.quotedArgument()}${platform.fromArgument()}$suffix",
                )
            }
        )
    }

    private fun buildInstallSuggestionSuffix(
        platform: MarketplacePlatform?,
        channel: String?,
        exact: Boolean,
        versionNumber: String?,
        ignoreServerType: Boolean,
        ignoreMinecraftVersion: Boolean,
    ): String {
        val parts = mutableListOf<String>()
        if (!channel.isNullOrBlank()) parts += channel.channelArgument().trim()
        if (exact) parts += "--exact"
        versionNumber?.takeIf { it.isNotBlank() }?.let { parts += "--version \"$it\"" }
        if (ignoreServerType) parts += "--ignoreServerType"
        if (ignoreMinecraftVersion) parts += "--ignoreMinecraftVersion"
        return if (parts.isEmpty()) "" else " ${parts.joinToString(" ")}"
    }
}
