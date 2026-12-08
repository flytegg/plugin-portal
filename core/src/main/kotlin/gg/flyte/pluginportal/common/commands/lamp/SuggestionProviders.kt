package gg.flyte.pluginportal.common.commands.lamp

import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.PluginSearches
import gg.flyte.pluginportal.common.SearchPlugins
import gg.flyte.pluginportal.plugin.network.ServerTargets
import gg.flyte.pluginportal.common.types.knownChannels
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.managers.ExternalPluginManager
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.v4.V4Versions
import gg.flyte.pluginportal.common.v4.suggestions
import revxrsal.commands.autocomplete.SuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import revxrsal.commands.node.ExecutionContext
import revxrsal.commands.stream.StringStream

abstract class CustomSuggestionProvider(val suggestions: (ExecutionContext<PortalCommandActor>) -> List<String>): SuggestionProvider<PortalCommandActor> {
    override fun getSuggestions(context: ExecutionContext<PortalCommandActor>) = suggestions(context)
}

/** Bukkit completes on the server thread, so a search that is not cached runs in the background. */
class MarketplacePluginSuggestionProvider : SuggestionProvider<PortalCommandActor> {
    override fun getSuggestions(context: ExecutionContext<PortalCommandActor>) =
        pluginNameSuggestions(context.input().toArgs().last(), searches = searchesFor(context.input().source()))
}

/** Plugins that fit this server, or of every server type when [input] targets other servers with `--servers`. */
internal fun searchesFor(input: String): PluginSearches = if (ServerTargets.targetsOtherServers(input)) SearchPlugins.anyServer else SearchPlugins

internal fun pluginNameSuggestions(
    searchName: String,
    fetch: ((String) -> Array<Plugin>?)? = null,
    run: (() -> Unit) -> Unit = ::async,
    searches: PluginSearches = SearchPlugins,
): List<String> {
    if (searchName.length <= 2) return listOf(completionHint("Keep typing..."))
    val plugins = searches.cachedOrStart(searchName, fetch ?: searches.fetch, run) ?: return listOf(SEARCHING)
    return plugins.map(Plugin::name).filter { it.startsWith(searchName, true) }
}

internal val SEARCHING = completionHint("Searching...")

/**
 * A completion that explains instead of inserting a value. ServerTargets.complete never quotes or filters it.
 * Name providers return plain names; ServerTargets.complete adds the quotes.
 */
fun completionHint(text: String) = "($text)"
fun isCompletionHint(suggestion: String) = suggestion.startsWith('(') && suggestion.endsWith(')')

class InstalledPluginSuggestionProvider: CustomSuggestionProvider({
    LocalPluginCache.map(LocalPlugin::name)
})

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

/** `--channel`: the channels the API takes. Which builds a channel has for this server is the API's answer. */
class ReleaseChannelSuggestionProvider: CustomSuggestionProvider({ knownChannels })

/**
 * `--version`: the named plugin's versions from the API, those that fit this server first. A miss loads the
 * list once in the background, so completion never waits.
 */
class VersionSuggestionProvider: CustomSuggestionProvider({ context ->
    val args = context.input().toArgs()
    val ref = namedRef(args)
    if (ref == null) emptyList()
    else V4Versions.cachedOrLoad(ref, flagValue(args, "--channel", "-c"))?.suggestions() ?: listOf(LOADING_VERSIONS)
})

internal val LOADING_VERSIONS = completionHint("Loading versions...")

/** The project `install` or `update` would ask the API about, once the plugin is known. */
private fun namedRef(args: List<String>): String? = when (args.getOrNull(1)?.lowercase()) {
    "install" -> namedPlugins(args)?.let { plugins ->
        val marketplace = flagValue(args, "--from", "-F")?.let(MarketplacePlatform::of) ?: args.getOrNull(3)?.let(MarketplacePlatform::of)
        (plugins.singleOrNull() ?: plugins.firstOrNull { marketplace != null && it.platforms.has(marketplace) })?.id
    }
    "update" -> localPlugin(args)?.ref
    else -> null
}

/** The value typed after [names], such as `--channel beta`; null without it. */
private fun flagValue(args: List<String>, vararg names: String): String? {
    val index = args.indexOfFirst { arg -> names.any { it.equals(arg, ignoreCase = it.startsWith("--")) } }
    return args.getOrNull(index + 1)?.takeIf { index >= 0 && it.isNotBlank() && !it.startsWith("-") }
}

/** Search results for the typed plugin name: exact name matches when there are any. Null until the search is cached. */
private fun namedPlugins(args: List<String>): List<Plugin>? {
    val name = args.getOrNull(2)?.takeIf { it.isNotBlank() } ?: return null
    if (args.any { it.equals("--byId", ignoreCase = true) }) return null
    val results = cachedSearch(name, searchesFor(args.joinToString(" "))) ?: return null
    return results.filter { it.name.equals(name, ignoreCase = true) }
        .ifEmpty { results.filter { it.name.contains(name, ignoreCase = true) } }
        .ifEmpty { results }
}

/** Cached search results; a miss starts the same search name completion uses, off the server thread. */
private fun cachedSearch(query: String, searches: PluginSearches = SearchPlugins): List<Plugin>? =
    if (query.length > 2) searches.cachedOrStart(query, searches.fetch, ::async) else searches.getCachedSearch(query)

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
