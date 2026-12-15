package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.Constants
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
import gg.flyte.pluginportal.common.commands.lamp.VersionSuggestionProvider
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.InstallChoice
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.SharedComponents
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.util.missingDependencies
import gg.flyte.pluginportal.common.v4.ChangeOptions
import gg.flyte.pluginportal.common.v4.ChangeResult
import gg.flyte.pluginportal.common.v4.PluginChanges
import gg.flyte.pluginportal.common.v4.V4Server
import gg.flyte.pluginportal.common.v4.V4Target
import gg.flyte.pluginportal.common.v4.blocksInstall
import gg.flyte.pluginportal.common.v4.changeNotes
import gg.flyte.pluginportal.common.v4.offeredChoice
import gg.flyte.pluginportal.common.v4.refusalParts
import gg.flyte.pluginportal.common.v4.marketplaceOf
import gg.flyte.pluginportal.common.v4.knownDependencies
import gg.flyte.pluginportal.common.util.sendMissingDependencies
import gg.flyte.pluginportal.common.PluginPortalBase
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import revxrsal.commands.annotation.*
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.plugin.network.ServerTargets
import gg.flyte.pluginportal.plugin.network.ServerTargetSuggestionProvider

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
        @Optional @Flag(value = "from", shorthand = 'F') @Named("from") @SuggestWith(MarketplaceSuggestionProvider::class) from: MarketplacePlatform? = null,
        @Optional @Flag("channel") @Named("channelFlag") @SuggestWith(ReleaseChannelSuggestionProvider::class) channelFlag: String? = null,
        @Optional @Switch("byId") byId: Boolean = false,
        @Optional @Switch(value="exact", shorthand='e') exact: Boolean = false,
        @Optional @Flag("version") @Named("version") @SuggestWith(VersionSuggestionProvider::class) versionNumber: String? = null,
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
            // The server the install resolves for: with --ignoreServerType, one that takes every Bukkit-family build.
            server = V4Server.current(ignoreServerType = ignoreServerType),
            ifSingle = { plugin ->
                async {
                    val installed = LocalPluginCache.fromPlugin(plugin)?.blocksInstall {
                        audience.sendFailure(it.reason)
                        return@async
                    }
                    if (installed == true) {
                        audience.sendInfo("${plugin.name} is already installed.")
                        return@async
                    }

                    if (platform != null && !Config.isDownloadPlatformEnabled(platform)) {
                        audience.sendFailure("Downloading from ${platform.name} is disabled in config.yml")
                        return@async
                    }

                    val targetPlatform = platform?.let { plugin.platform(it) } ?: plugin.platforms.bestDownloadable
                    if (targetPlatform == null) {
                        audience.sendFailure("No enabled marketplace offers ${plugin.name}. Check DownloadPlatforms.Disabled in config.yml.")
                        return@async
                    }

                    val options = ChangeOptions(
                        channel = channel?.takeIf { it.isNotBlank() },
                        version = versionNumber?.takeIf { it.isNotBlank() },
                        ignoreServerType = ignoreServerType,
                        ignoreMinecraftVersion = ignoreMinecraftVersion,
                    )
                    val result = PluginChanges.install(V4Target.of(plugin), platform, options) {
                        audience.sendMessage(progress("Installing", plugin.name))
                        PortalLogger.log(audience, PortalLogger.Action.INITIATED_INSTALL,
                            "${plugin.name} from ${targetPlatform.platform} with ID ${targetPlatform.platformId}")
                    }
                    when (result) {
                        is ChangeResult.Done -> {
                            val newPlugin = result.plugin
                            PortalLogger.log(audience, PortalLogger.Action.INSTALL,
                                "${plugin.name} from ${newPlugin.platform} with ID ${newPlugin.platformId}")
                            audience.sendMessage(SharedComponents.successfullyInstalledPlugin(plugin.name, newPlugin.version, newPlugin.platform))
                            changeNotes(plugin.name, result.pick, result.answer, options).forEach { audience.sendNote(it) }
                            PluginPortalBase.plugin.missingDependencies(result.file)
                                .let { audience.sendMissingDependencies(plugin.name, it, PluginPortalBase.plugin.commandName, result.answer.knownDependencies()) }
                            if (options.version != null) audience.sendInfo("${plugin.name} is excluded from updateAll because you installed a specific version.")
                        }
                        is ChangeResult.Refused -> {
                            val requested = InstallChoice(options.channel, options.version, ignoreServerType, ignoreMinecraftVersion)
                            val refusal = result.answer.refusalParts()
                            // Another marketplace's listing fits as asked; that beats an opt-in that may not load.
                            val elsewhere = result.answer.alternative?.let { marketplaceOf(it.marketplace) }?.let { market ->
                                plugin.platform(market)?.let { listing ->
                                    Component.join(JoinConfiguration.newlines(), textSecondary(refusal.elsewhere.orEmpty()),
                                        commandLine(requested.lead, requested.installCommand(listing.platformId, market)))
                                }
                            }
                            val offer = result.answer.offeredChoice()?.takeIf { elsewhere == null }?.let {
                                commandLine(it.lead, (requested + it).installCommand(targetPlatform.platformId, targetPlatform.platform))
                            }
                            audience.sendRefusal(refusal, elsewhere, offer)
                        }
                        is ChangeResult.Failed -> audience.sendFailure(result.reason)
                        is ChangeResult.UpToDate, is ChangeResult.AlreadyOn -> audience.sendInfo("${plugin.name} is already installed.")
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
