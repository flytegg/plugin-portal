package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.sendFailure
import gg.flyte.pluginportal.common.chat.quotedArgument
import gg.flyte.pluginportal.common.chat.sendPluginSearchResultsMessage
import gg.flyte.pluginportal.common.commands.lamp.MarketplacePluginSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.MarketplaceArguments
import gg.flyte.pluginportal.common.commands.lamp.MarketplaceSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.NoSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.fromArgument
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.v4.V4Answer
import gg.flyte.pluginportal.common.v4.retryMessage
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.async
import net.kyori.adventure.audience.Audience
import revxrsal.commands.annotation.Flag
import revxrsal.commands.annotation.Switch
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Named
import revxrsal.commands.annotation.Optional
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.SuggestWith
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class SearchSubCommand {

    @Subcommand("search")
    @CommandPermission("pluginportal.view")
    fun searchCommand(
        audience: Audience,
        @Named("query") @SuggestWith(MarketplacePluginSuggestionProvider::class) query: String,
        @Optional @Named("platform") @SuggestWith(NoSuggestionProvider::class) positionalPlatform: MarketplacePlatform? = null,
        @Optional @Flag(value = "from", shorthand = 'F') @Named("from") @SuggestWith(MarketplaceSuggestionProvider::class) from: MarketplacePlatform? = null,
        @Optional @Flag("page") page: Int? = null,
        @Switch("full") full: Boolean = false,
        @Optional @Switch(value = "exact", shorthand = 'e') exact: Boolean = false,
    ) {
        val platform = MarketplaceArguments.marketplace(positionalPlatform, from)
        async { search(audience, query, platform, page, full, exact) }
    }

    private fun search(audience: Audience, query: String, platform: MarketplacePlatform?, page: Int?, full: Boolean, exact: Boolean) {
        if (page != null && page < 1) return audience.sendFailure("Page must be at least 1")
        if (full && page != null) return audience.sendFailure("Use either --full or --page, not both")
        val found = when (val answer = MarketplacePluginCache.getFilteredPlugins(query, platform)) {
            is V4Answer.Ok -> answer.value
            else -> return audience.sendFailure(answer.retryMessage())
        }
        val plugins = found
            // --exact matches the full name, ignoring case, as view and install do.
            .filter { !exact || it.name.equals(query, ignoreCase = true) }
            .let { matches -> with(MarketplacePluginCache) { matches.sortedByRelevance(query) } }

        if (plugins.isEmpty()) {
            audience.sendFailure("No plugin matches \"$query\". Try a shorter name or another marketplace.")
            return
        }

        val command = "/pp search ${query.quotedArgument()}${platform.fromArgument()}${if (exact) " --exact" else ""}"
        sendPluginSearchResultsMessage(audience, query, plugins, page, full, command)
    }
}
