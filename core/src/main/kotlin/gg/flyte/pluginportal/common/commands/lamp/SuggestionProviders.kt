package gg.flyte.pluginportal.common.commands.lamp

import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.PlatformVersions
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.SearchPlugins
import gg.flyte.pluginportal.common.types.compatibleChannels
import gg.flyte.pluginportal.common.types.knownChannels
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.util.currentMinecraftVersion
import gg.flyte.pluginportal.common.util.currentServerTypePreference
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

/** Positional forms kept for 3.x commands; completion offers `--from` and `--channel` instead. */
class NoSuggestionProvider: CustomSuggestionProvider({ emptyList() })

/** `--from`: only marketplaces that list the named plugin, once its search results are known. */
class MarketplaceSuggestionProvider: CustomSuggestionProvider({ context ->
    val args = context.input().toArgs()
    val all = MarketplacePlatform.entries
    val marketplaces = when (args.getOrNull(1)?.lowercase()) {
        "install", "view" -> namedPlugins(args)?.flatMap { it.platforms.available }
        "search" -> args.getOrNull(2)?.let(::cachedSearch)?.flatMap { it.platforms.available }
        "platform" -> localPlugin(args)?.let { local ->
            (MarketplacePluginCache.getCachedPluginById(local.platform, local.platformId)?.platforms?.available ?: all) - local.platform
        }
        else -> null
    } ?: all
    marketplaces.distinct().sortedBy { it.ordinal }.map { it.commandName }
})

/** `--channel`: only channels with a build for this server, for the named plugin and marketplace. */
class ReleaseChannelSuggestionProvider: CustomSuggestionProvider({ context ->
    val args = context.input().toArgs()
    val versionsId = when (args.getOrNull(1)?.lowercase()) {
        "install" -> namedPlugins(args)?.let { plugins ->
            val marketplace = chosenMarketplace(args)
            val plugin = plugins.singleOrNull() ?: plugins.firstOrNull { marketplace != null && it.platforms.has(marketplace) }
            (if (marketplace != null) plugin?.platform(marketplace) else plugin?.platforms?.bestDownloadable)?.platformWithId
        }
        "update" -> localPlugin(args)?.let { PlatformId(it.platformId, it.platform) }
        else -> null
    }
    versionsId?.let(PlatformVersions::cachedOrLoad)
        ?.compatibleChannels(currentServerTypePreference(), currentMinecraftVersion())
        ?: knownChannels
})

/** Search results for the typed plugin name: exact name matches when there are any. Null until the search is cached. */
private fun namedPlugins(args: List<String>): List<Plugin>? {
    val name = args.getOrNull(2)?.takeIf { it.isNotBlank() } ?: return null
    if (args.any { it.equals("--byId", ignoreCase = true) }) return null
    val results = cachedSearch(name) ?: return null
    return results.filter { it.name.equals(name, ignoreCase = true) }
        .ifEmpty { results.filter { it.name.contains(name, ignoreCase = true) } }
        .ifEmpty { results }
}

/** Cached search results; a miss starts the same search name completion uses, off the server thread. */
private fun cachedSearch(query: String): List<Plugin>? {
    SearchPlugins.getCachedSearch(query)?.let { return it }
    if (query.length > 2) async { SearchPlugins.search(query.take(3)) }
    return null
}

private fun chosenMarketplace(args: List<String>): MarketplacePlatform? {
    val from = args.indexOfFirst { it.equals("--from", ignoreCase = true) }
    return args.getOrNull(from + 1)?.takeIf { from >= 0 }?.let(MarketplacePlatform::of)
        ?: args.getOrNull(3)?.let(MarketplacePlatform::of)
}

private fun localPlugin(args: List<String>): LocalPlugin? {
    val name = args.getOrNull(2)?.takeIf { it.isNotBlank() } ?: return null
    return if (args.any { it.equals("--byId", ignoreCase = true) }) LocalPluginCache.find { it.platformId == name }
    else LocalPluginCache.firstOrNull { it.name.equals(name, ignoreCase = true) }
}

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
