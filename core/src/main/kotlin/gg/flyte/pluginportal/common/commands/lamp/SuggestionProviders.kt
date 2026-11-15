package gg.flyte.pluginportal.common.commands.lamp

import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.SearchPlugins
import gg.flyte.pluginportal.common.managers.ExternalPluginManager
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import revxrsal.commands.autocomplete.AsyncSuggestionProvider
import revxrsal.commands.autocomplete.SuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import revxrsal.commands.node.ExecutionContext
import revxrsal.commands.stream.StringStream
import java.util.concurrent.CompletableFuture

abstract class CustomSuggestionProvider(val suggestions: (ExecutionContext<PortalCommandActor>) -> List<String>): SuggestionProvider<PortalCommandActor> {
    override fun getSuggestions(context: ExecutionContext<PortalCommandActor>) = suggestions(context)
}

class MarketplacePluginSuggestionProvider : AsyncSuggestionProvider<PortalCommandActor> {
    override fun getSuggestionsAsync(context: ExecutionContext<PortalCommandActor>): CompletableFuture<Collection<String>> {
        val searchName = context.input().toArgs().last()
        if (searchName.length <= 2) {
            return CompletableFuture.completedFuture(listOf("Keep typing..."))
        }

        return CompletableFuture.supplyAsync {
            SearchPlugins.search(searchName.take(3))
                .map(Plugin::name)
                .filter { it.startsWith(searchName, true) }
                .flatMap(::completionForms)
        }
    }
}

class InstalledPluginSuggestionProvider: CustomSuggestionProvider({
    LocalPluginCache.map(LocalPlugin::name).flatMap(::completionForms)
})

/**
 * Lamp keeps only suggestions that start with what was typed, so offer the plain name
 * (matches `Luck`) and, for names with spaces, a quoted form (matches `"Ench`).
 * ServerTargets.complete quotes spaced names when no quote was typed.
 */
private fun completionForms(name: String): List<String> = if (' ' in name) listOf(name, "\"$name\"") else listOf(name)

class InstalledPluginNotPortalSuggestionProvider: CustomSuggestionProvider({
    LocalPluginCache.map(LocalPlugin::name).filter { it != PluginPortalBase.plugin.description.name }
})

class ExternalPluginSuggestionProvider: CustomSuggestionProvider({
    ExternalPluginManager.ids
})

class KeyActionSuggestionProvider: CustomSuggestionProvider({
    listOf("get", "set", "clear")
})

class ReleaseChannelSuggestionProvider: CustomSuggestionProvider({ context ->
    val args = context.input().toArgs()
    val command = args.getOrNull(1)?.lowercase()
    val channels = when (command) {
        "install" -> installChannelSuggestions(args)
        "update" -> updateChannelSuggestions(args)
        else -> emptyList()
    }

    channels.ifEmpty { listOf("release", "beta", "alpha") }
})

private fun installChannelSuggestions(args: List<String>): List<String> {
    val name = args.getOrNull(2)?.trim('"') ?: return emptyList()
    val platform = args.getOrNull(3)?.let(MarketplacePlatform::of)
    val plugins = SearchPlugins.getCachedSearch(name) ?: return emptyList()
    val plugin = plugins.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: plugins.firstOrNull()
    val platformPlugin = platform?.let { plugin?.platform(it) } ?: plugin?.platforms?.bestDownloadable
    return platformPlugin?.versions?.mapNotNull { it.releaseChannel }?.distinctChannels() ?: emptyList()
}

private fun updateChannelSuggestions(args: List<String>): List<String> {
    val name = args.getOrNull(2)?.trim('"') ?: return emptyList()
    val byId = args.any { it.equals("--byId", ignoreCase = true) }
    val localPlugin = if (byId) LocalPluginCache.find { it.platformId == name }
        else LocalPluginCache.firstOrNull { it.name.equals(name, ignoreCase = true) }
    if (localPlugin == null) return emptyList()
    return (MarketplacePluginCache.getCachedPluginById(localPlugin.platform, localPlugin.platformId)
        ?: runCatching { localPlugin.marketplacePlugin }.getOrNull())
        ?.platform(localPlugin.platform)
        ?.versions
        ?.mapNotNull { it.releaseChannel }
        ?.distinctChannels()
        ?: emptyList()
}

private fun List<String>.distinctChannels(): List<String> =
    distinctBy { it.lowercase() }.sorted()

private fun StringStream.toArgs(): List<String> {
    var args = mutableListOf<String>()
    var c = ""
    val words = source().split(" ")
    for (word in words) {
        if (c.isEmpty()) {
            if (!word.startsWith("\"")) args += word
            else {
                c += word.substringAfter("\"")
                if (c.contains("\"")) {
                    args.add(c.substringBefore("\""))
                    c = ""
                }
            }
        } else {
            if (word.contains("\"")) {
                args.add("$c ${word.substringBefore("\"")}")
                c = ""
            } else {
                c += " $word"
            }
        }
    }

    if (c.isNotEmpty()) args.add(c.substringBefore("\""))
    if (words.last() == "\"" && source().count { it == '"' } % 2 != 0) args += ""
    return args
}
