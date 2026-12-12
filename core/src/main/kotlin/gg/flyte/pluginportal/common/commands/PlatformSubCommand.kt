package gg.flyte.pluginportal.common.commands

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
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.switchMarketplace
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.async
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

            audience.sendInfo("Switching ${localPlugin.name} from ${localPlugin.platform.displayName} to ${targetPlatform.displayName}...")
            switchMarketplace(localPlugin, targetPlatform)?.let { return audience.sendFailure(it) }

            audience.sendSuccess("${localPlugin.name} now tracks ${targetPlatform.displayName}. Restart your server for the downloaded jar to take effect.")
        }
    }
}
