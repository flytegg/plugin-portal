package gg.flyte.pluginportal.common.commands.lamp

import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.PlatformVersions
import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.SearchPlugins
import gg.flyte.pluginportal.common.types.compatibleChannels
import gg.flyte.pluginportal.common.types.knownChannels
import gg.flyte.pluginportal.common.types.versionSuggestions
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.util.currentMinecraftVersion
import gg.flyte.pluginportal.common.util.currentServerTypePreference
import gg.flyte.pluginportal.common.managers.ExternalPluginManager
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import revxrsal.commands.autocomplete.SuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import revxrsal.commands.node.ExecutionContext
import revxrsal.commands.stream.StringStream

abstract class CustomSuggestionProvider(val suggestions: (ExecutionContext<PortalCommandActor>) -> List<String>): SuggestionProvider<PortalCommandActor> {
    override fun getSuggestions(context: ExecutionContext<PortalCommandActor>) = suggestions(context)
}

/** Bukkit completes on the server thread, so a search that is not cached runs in the background. */
class MarketplacePluginSuggestionProvider : SuggestionProvider<PortalCommandActor> {
    override fun getSuggestions(context: ExecutionContext<PortalCommandActor>) = pluginNameSuggestions(context.input().toArgs().last())
}

internal fun pluginNameSuggestions(searchName: String, fetch: (String) -> Array<Plugin>? = { API.getPlugins(it) }, run: (() -> Unit) -> Unit = ::async): List<String> {
    if (searchName.length <= 2) return listOf(completionHint("Keep typing..."))
    val plugins = SearchPlugins.cachedOrStart(searchName, fetch, run) ?: return listOf(SEARCHING)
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

/** `--channel`: only channels with a build for this server, for the named plugin and marketplace. */
class ReleaseChannelSuggestionProvider: CustomSuggestionProvider({ context ->
    namedVersionsId(context.input().toArgs())?.let(PlatformVersions::cachedOrLoad)
        ?.compatibleChannels(currentServerTypePreference(), currentMinecraftVersion())
        ?: knownChannels
})

/**
 * `--version`: the named plugin's version numbers, newest first, those that fit this server first.
 * Reads the cached version list; a miss loads it once in the background, so completion never waits.
 */
class VersionSuggestionProvider: CustomSuggestionProvider({ context ->
    val args = context.input().toArgs()
    val id = namedVersionsId(args)
    if (id == null) emptyList()
    else PlatformVersions.cachedOrLoad(id)
        ?.versionSuggestions(currentServerTypePreference(), currentMinecraftVersion(), flagValue(args, "--channel", "-c"))
        ?: listOf(LOADING_VERSIONS)
})

internal val LOADING_VERSIONS = completionHint("Loading versions...")

/** The marketplace listing whose versions `install` or `update` would use, once the plugin is known. */
private fun namedVersionsId(args: List<String>): PlatformId? = when (args.getOrNull(1)?.lowercase()) {
    "install" -> namedPlugins(args)?.let { plugins ->
        val marketplace = chosenMarketplace(args)
        val plugin = plugins.singleOrNull() ?: plugins.firstOrNull { marketplace != null && it.platforms.has(marketplace) }
        (if (marketplace != null) plugin?.platform(marketplace) else plugin?.platforms?.bestDownloadable)?.platformWithId
    }
    "update" -> localPlugin(args)?.let { PlatformId(it.platformId, it.platform) }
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
    val results = cachedSearch(name) ?: return null
    return results.filter { it.name.equals(name, ignoreCase = true) }
        .ifEmpty { results.filter { it.name.contains(name, ignoreCase = true) } }
        .ifEmpty { results }
}

/** Cached search results; a miss starts the same search name completion uses, off the server thread. */
private fun cachedSearch(query: String): List<Plugin>? =
    if (query.length > 2) SearchPlugins.cachedOrStart(query, { API.getPlugins(it) }, ::async) else SearchPlugins.getCachedSearch(query)

private fun chosenMarketplace(args: List<String>): MarketplacePlatform? {
    return flagValue(args, "--from", "-F")?.let(MarketplacePlatform::of)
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
