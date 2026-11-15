package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.InstalledPluginNotPortalSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.MarketplaceArguments
import gg.flyte.pluginportal.common.commands.lamp.MarketplaceSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.NoSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.fromArgument
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.VersionSelection
import gg.flyte.pluginportal.common.types.reason
import gg.flyte.pluginportal.common.types.selectNewestCompatibleVersion
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.util.currentMinecraftVersion
import gg.flyte.pluginportal.common.util.currentServerTypePreference
import gg.flyte.pluginportal.common.util.download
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
class PlatformSubCommand {

    @EnabledCommand(Features.UPDATE)
    @Subcommand("platform")
    @CommandPermission("pluginportal.maintain.update")
    fun platformCommand(
        audience: Audience,
        @Named("name") @SuggestWith(InstalledPluginNotPortalSuggestionProvider::class) name: String,
        @Optional @Named("platform") @SuggestWith(NoSuggestionProvider::class) positionalPlatform: MarketplacePlatform? = null,
        @Optional @Flag("from") @Named("from") @SuggestWith(MarketplaceSuggestionProvider::class) from: MarketplacePlatform? = null,
        @Switch("byId") byId: Boolean = false,
    ) {
        val targetPlatform = MarketplaceArguments.marketplace(positionalPlatform, from)
            ?: return audience.sendFailure("Can't switch $name: choose a marketplace, for example /pp platform ${name.quotedArgument()} --from modrinth.")
        LocalPluginCache.searchPluginsWithFeedback(
            audience,
            name,
            byId,
            ifSingle = { plugin: LocalPlugin -> switchPlatform(audience, plugin, targetPlatform) }.async(),
            ifMore = { plugins: List<LocalPlugin> ->
                sendLocalPluginListMessage(
                    audience,
                    "Choose a plugin to switch",
                    plugins,
                    "platform",
                    targetPlatform.fromArgument()
                )
            },
        )
    }

    companion object {
        fun switchPlatform(audience: Audience, localPlugin: LocalPlugin, targetPlatform: MarketplacePlatform) {
            if (!Config.isDownloadPlatformEnabled(targetPlatform)) {
                audience.sendFailure("Can't switch ${localPlugin.name}: downloads from ${targetPlatform.displayName} are off in config.yml.")
                return
            }

            if (localPlugin.platform == targetPlatform) {
                audience.sendInfo("${localPlugin.name} already uses ${targetPlatform.displayName}.")
                return
            }

            val marketplacePlugin = MarketplacePluginCache.getOrFetchPluginById(localPlugin.platform, localPlugin.platformId)
                ?: return audience.sendFailure("Can't switch ${localPlugin.name}: the marketplace has no data for it.")

            val platformPlugin = marketplacePlugin.platform(targetPlatform)
                ?: return audience.sendFailure("Can't switch ${localPlugin.name}: it is not on ${targetPlatform.displayName}.")

            val serverTypes = currentServerTypePreference()
            val minecraftVersion = currentMinecraftVersion()
            val targetVersion = when (val selection = platformPlugin.selectNewestCompatibleVersion(localPlugin.preferredChannel, serverTypes, minecraftVersion) {
                API.getPluginVersions(platformPlugin.platformWithId)?.toList()
            }) {
                is VersionSelection.Found -> selection.version
                is VersionSelection.Refused -> return audience.sendFailure(
                    "Can't switch ${localPlugin.name} to ${targetPlatform.displayName}: ${selection.reason.reason(serverTypes, minecraftVersion)}. It stays on ${localPlugin.platform.displayName}."
                )
            }

            audience.sendMessage(progress("Switching", "${localPlugin.name} to ${targetPlatform.displayName}"))

            val newPlugin = marketplacePlugin.download(
                update = true,
                marketplacePlatform = targetPlatform,
                audience = audience,
                version = targetVersion,
                preferredChannel = localPlugin.preferredChannel,
                excludedFromUpdates = localPlugin.excludedFromUpdates,
            ) ?: return

            LocalPluginCache.remove(localPlugin)
            LocalPluginCache.save()

            DiscordWebhookNotifier.managedPluginPlatformSwitched(localPlugin, newPlugin, platformPlugin.webpageURL)
            audience.sendSuccess("Switched ${localPlugin.name} to ${targetPlatform.displayName}.", restartNote("load the new JAR"))
        }
    }
}
