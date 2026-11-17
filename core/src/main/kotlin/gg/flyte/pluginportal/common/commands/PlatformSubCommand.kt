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
import gg.flyte.pluginportal.common.managers.PluginModificationManager
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.VersionSelection
import gg.flyte.pluginportal.common.types.describe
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
        @Optional @Flag(value = "from", shorthand = 'F') @Named("from") @SuggestWith(MarketplaceSuggestionProvider::class) from: MarketplacePlatform? = null,
        @Switch("byId") byId: Boolean = false,
    ) {
        val targetPlatform = MarketplaceArguments.marketplace(positionalPlatform, from)
            ?: return audience.sendFailure("Choose the marketplace to switch to, for example: /pp platform ${name.quotedArgument()} --from modrinth")
        LocalPluginCache.searchPluginsWithFeedback(
            audience,
            name,
            byId,
            ifSingle = { plugin: LocalPlugin -> switchPlatform(audience, plugin, targetPlatform) }.async(),
            ifMore = { plugins: List<LocalPlugin> ->
                sendLocalPluginListMessage(
                    audience,
                    "Multiple plugins found, click one to switch platform",
                    plugins,
                    "platform",
                    targetPlatform.fromArgument()
                )
            },
        )
    }

    companion object {
        fun switchPlatform(audience: Audience, localPlugin: LocalPlugin, targetPlatform: MarketplacePlatform) =
            PluginModificationManager.exclusive { switchPlatformExclusive(audience, localPlugin, targetPlatform) }

        private fun switchPlatformExclusive(audience: Audience, localPlugin: LocalPlugin, targetPlatform: MarketplacePlatform) {
            if (!Config.isDownloadPlatformEnabled(targetPlatform)) {
                audience.sendFailure("Downloading from ${targetPlatform.name} is disabled in config.yml")
                return
            }

            if (localPlugin.platform == targetPlatform) {
                audience.sendInfo("${localPlugin.name} is already tracked on ${targetPlatform.displayName}.")
                return
            }

            val marketplacePlugin = MarketplacePluginCache.getOrFetchPluginById(localPlugin.platform, localPlugin.platformId)
                ?: return audience.sendFailure("Could not find ${localPlugin.name} in the marketplace.")

            val platformPlugin = marketplacePlugin.platform(targetPlatform)
                ?: return audience.sendFailure("${marketplacePlugin.name} is not available on ${targetPlatform.displayName}.")

            val serverTypes = currentServerTypePreference()
            val minecraftVersion = currentMinecraftVersion()
            val targetVersion = when (val selection = platformPlugin.selectNewestCompatibleVersion(localPlugin.preferredChannel, serverTypes, minecraftVersion) {
                API.getPluginVersions(platformPlugin.platformWithId)?.toList()
            }) {
                is VersionSelection.Found -> selection.version
                is VersionSelection.Refused -> return audience.sendFailure(
                    "${selection.reason.describe(marketplacePlugin.name, serverTypes, minecraftVersion)} ${localPlugin.name} stays on ${localPlugin.platform.displayName}."
                )
            }

            audience.sendInfo("Switching ${localPlugin.name} from ${localPlugin.platform.displayName} to ${targetPlatform.displayName}...")

            val newPlugin = marketplacePlugin.download(
                update = true,
                marketplacePlatform = targetPlatform,
                audience = audience,
                version = targetVersion,
                preferredChannel = localPlugin.preferredChannel,
                excludedFromUpdates = localPlugin.excludedFromUpdates,
            ) ?: return audience.sendFailure("Failed to switch ${localPlugin.name} to ${targetPlatform.displayName}.")

            LocalPluginCache.remove(localPlugin)
            LocalPluginCache.save()

            DiscordWebhookNotifier.managedPluginPlatformSwitched(localPlugin, newPlugin, platformPlugin.webpageURL)
            audience.sendSuccess("${localPlugin.name} now tracks ${targetPlatform.displayName}. Restart your server for the downloaded jar to take effect.")
        }
    }
}
