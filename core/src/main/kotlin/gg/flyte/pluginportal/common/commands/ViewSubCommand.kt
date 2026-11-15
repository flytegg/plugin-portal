package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.chat.sendPluginListMessage
import gg.flyte.pluginportal.common.commands.lamp.MarketplacePluginSuggestionProvider
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.getImageComponent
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
        @Optional @Named("platform") platform: MarketplacePlatform? = null,
        @Optional @Switch("byId") byId: Boolean = false,
        @Optional @Switch(value="exact", shorthand='e') exact: Boolean = false,
        @Optional @Flag("page") page: Int? = null,
    ) {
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
                            .append(Component.newline()).appendSecondary("/pp install \"${entry.platformId}\" ${entry.platform} --byId")
                    }
                    audience.sendMessage(details.boxed())
                } else audience.sendMessage(plugin.getImageComponent().boxed())
            },
            ifMore = {
                val pageCommand = "/pp view ${name.quotedArgument()}${platform?.let { " $it" } ?: ""}${if (exact) " --exact" else ""}"
                sendPluginListMessage(audience, "Choose a plugin to view", it, "view", page = page, pageCommand = pageCommand)
            }
        )
    }
}
