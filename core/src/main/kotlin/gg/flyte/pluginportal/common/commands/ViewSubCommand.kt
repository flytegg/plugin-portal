package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.chat.sendPluginListMessage
import gg.flyte.pluginportal.common.commands.lamp.MarketplacePluginSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.MarketplaceArguments
import gg.flyte.pluginportal.common.commands.lamp.MarketplaceSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.NoSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.fromArgument
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.getImageComponent
import gg.flyte.pluginportal.common.v4.ResolveQuery
import gg.flyte.pluginportal.common.v4.V4Api
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import revxrsal.commands.annotation.*
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class ViewSubCommand {

    @Subcommand("view")
    @CommandPermission("pluginportal.view")
    fun viewCommand(
        audience: Audience,
        @Named("name") @SuggestWith(MarketplacePluginSuggestionProvider::class) name: String,
        @Optional @Named("platform") @SuggestWith(NoSuggestionProvider::class) positionalPlatform: MarketplacePlatform? = null,
        @Optional @Flag(value = "from", shorthand = 'F') @Named("from") @SuggestWith(MarketplaceSuggestionProvider::class) from: MarketplacePlatform? = null,
        @Optional @Switch("byId") byId: Boolean = false,
        @Optional @Switch(value="exact", shorthand='e') exact: Boolean = false,
        @Optional @Flag("page") page: Int? = null,
    ) {
        val platform = MarketplaceArguments.marketplace(positionalPlatform, from)
        MarketplacePluginCache.handlePluginSearchFeedback(
            audience,
            name,
            platform,
            byId,
            exact = exact,
            ifSingle = { plugin ->
                if (audience.isConsole()) {
                    var details = Component.empty().append(textPrimary(plugin.name).bold())
                        .append(Component.newline()).appendSecondary(plugin.sanitisedDescription ?: "")
                        .append(Component.newline()).appendSecondary("Downloads: ${plugin.totalDownloads}")
                    plugin.platforms.asList().forEach { entry ->
                        details = details.append(Component.newline()).appendPrimary("${entry.platform}: ${entry.platformId}")
                            .append(Component.newline()).appendSecondary(entry.webpageURL)
                            .append(Component.newline()).appendSecondary("/pp install \"${entry.platformId}\"${entry.platform.fromArgument()} --byId")
                    }
                    audience.sendMessage(details.boxed())
                } else audience.sendMessage(plugin.getImageComponent(V4Api.resolve(ResolveQuery(plugin.id)).orNull()).boxed())
            },
            ifMore = {
                val pageCommand = "/pp view ${name.quotedArgument()}${platform.fromArgument()}${if (exact) " --exact" else ""}"
                sendPluginListMessage(audience, "Choose a plugin to view", it, "view", page = page, pageCommand = pageCommand)
            }
        )
    }
}
