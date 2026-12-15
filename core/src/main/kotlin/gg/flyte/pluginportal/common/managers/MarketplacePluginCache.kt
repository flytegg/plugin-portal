package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.sendFailure
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.*
import net.kyori.adventure.audience.Audience
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import gg.flyte.pluginportal.common.v4.V4Answer
import gg.flyte.pluginportal.common.v4.V4Api
import gg.flyte.pluginportal.common.v4.V4PluginUpdate
import gg.flyte.pluginportal.common.v4.V4Server
import gg.flyte.pluginportal.common.v4.logText
import gg.flyte.pluginportal.common.v4.retryMessage
import gg.flyte.pluginportal.common.v4.toPlugin
import java.util.concurrent.TimeUnit

object MarketplacePluginCache: PluginCache<Plugin>() {

    internal sealed interface SearchResolution {
        data object NotFound : SearchResolution
        data class Exact(val plugin: Plugin) : SearchResolution
        data class AmbiguousExact(val plugins: List<Plugin>) : SearchResolution
        data class Results(val plugins: List<Plugin>) : SearchResolution
    }

    private val pp: PortalRuntime get() = PluginPortalBase.plugin

    private val pluginCache = ExpiringCache<PlatformId, Plugin>(2, TimeUnit.HOURS, maxSize = 10_000)

    private var timer: CancellableTimer<*>? = null

    fun startCacheLoader() {
        if (timer != null) return
        timer = asyncTimer(20 * 60 * 60, 0) { loadLocalPluginData() }
    }

    fun stopCacheLoader() {
        timer?.cancel()
        timer = null
    }

    /** Tracked plugins that updateAll would update, from the last background check. */
    @Volatile var pluginUpdateCount = 0
        private set
    @Volatile private var updatesAnnounced = false
    /** An answer and the JAR it was asked about. It says nothing about another JAR, such as an update staged since. */
    private class Checked(val sha256: String, val answer: V4PluginUpdate)
    @Volatile private var lastAnswers: Map<PlatformId, Checked> = emptyMap()

    /** The update the API offered for this plugin's JAR in the last check, or null when unknown or current. */
    fun latestVersionFor(plugin: LocalPlugin): String? = if (plugin.manualUpdateUnresolved) null
        else lastAnswers[plugin.platformWithId]?.takeIf { it.sha256.equals(plugin.sha256, ignoreCase = true) }?.answer?.update?.version

    /**
     * Asks the API about every installed plugin in one `POST /v4/updates` and keeps the answers for the
     * join notice and the list views. Null when the API gave no answer.
     */
    fun checkUpdates(tracked: List<LocalPlugin>): Map<LocalPlugin, V4PluginUpdate>? {
        val plugins = tracked.filterNot { it.manualUpdateUnresolved }
        if (plugins.isEmpty()) return emptyMap()
        val answer = V4Api.updates(plugins.map(LocalPlugin::toInstalled))
        val updates = (answer as? V4Answer.Ok)?.value?.plugins
        if (updates == null || updates.size != plugins.size) {
            pp.logger.warning("Update check skipped: ${if (updates == null) answer.logText() else "the API answered for ${updates.size} of ${plugins.size} plugins."}")
            return null
        }
        val byPlugin = plugins.zip(updates).toMap()
        lastAnswers = lastAnswers + byPlugin.map { (plugin, update) -> plugin.platformWithId to Checked(plugin.sha256, update) }
        return byPlugin
    }

    /** Checks every tracked plugin and returns how many updateAll would update; null when the API gave no answer. */
    fun refreshUpdateCount(): Int? {
        val tracked = LocalPluginCache.filter { it.name != pp.description.name }
        checkUpdates(tracked) ?: return null
        val configured = Config.getUpdateAllExclusions()
        return tracked.count { latestVersionFor(it) != null && Config.updateAllExclusion(it, configured) == null }
            .also { pluginUpdateCount = it }
    }

    /** The onboarding summary already told the console about updates this run. */
    fun markUpdatesAnnounced() {
        updatesAnnounced = true
    }

    private fun loadLocalPluginData() {
        if (!Features.UPDATE.isEnabled()) return
        refreshUpdateCount() ?: return
        // Console hears about updates once per startup; joins read the latest count.
        if (updatesAnnounced) return
        updatesAnnounced = true
        pluginUpdateNotice(pluginUpdateCount, "/${pp.commandName}", PluginPortalBase.info.hasPremiumEntitlement())
            ?.let { pp.logger.info(it.first) }
    }

    /** The notice text and the command it suggests, or null when nothing needs an update. */
    fun pluginUpdateNotice(count: Int, command: String, premium: Boolean): Pair<String, String>? {
        if (count <= 0) return null
        val subject = if (count == 1) "1 tracked plugin has an update." else "$count tracked plugins have updates."
        return if (premium) "$subject Run $command updateAll to install ${if (count == 1) "it" else "them"}." to "$command updateAll"
        else "$subject Run $command list --outdated to see ${if (count == 1) "it" else "them"}, then $command update <name>." to "$command list --outdated"
    }

    /** [server] keeps plugins with a build for that server type; null keeps every type. An empty list is the API's answer, never a failed search. */
    fun getFilteredPlugins(prefix: String, platform: MarketplacePlatform? = null, server: V4Server? = V4Server.current()): V4Answer<List<Plugin>> =
        API.getPlugins(prefix, platform = platform, server = server)
    fun getCachedPluginById(platform: MarketplacePlatform, platformId: String): Plugin? = pluginCache[PlatformId(platformId, platform)]

    /** The plugin with that listing; a problem when the catalog has none, a failure when it gave no answer. */
    fun getOrFetchPluginById(platform: MarketplacePlatform, platformId: String): V4Answer<Plugin> {
        getCachedPluginById(platform, platformId)?.let { return V4Answer.Ok(it) }
        val lookupId = PlatformId(platformId, platform)
        val listed = API.getPluginByPlatformId(lookupId)
        // The catalog answered that it has no such listing ID: a name or ID that differs only in case or punctuation still finds it.
        val remote = if (listed is V4Answer.Problem) findPluginByPlatformQuery(platform, platformId, listed) else listed
        when (remote) {
            is V4Answer.Ok -> putPlugin(remote.value, lookupId)
            else -> pp.logger.warning("MarketplaceCache failed to fetch ($platform $platformId)")
        }
        return remote
    }

    fun refreshPluginById(platform: MarketplacePlatform, platformId: String): Plugin? {
        val lookupId = PlatformId(platformId, platform)
        val remote = API.getPluginByPlatformId(lookupId).orNull() ?: return null
        putPlugin(remote, lookupId)
        return remote
    }

    /** [notListed] is the catalog's own answer, returned when the search finds no exact match either. */
    private fun findPluginByPlatformQuery(platform: MarketplacePlatform, query: String, notListed: V4Answer.Problem): V4Answer<Plugin> {
        val normalizedQuery = query.normalizedLookup()
        // An exact match: the install's resolve, not the search, says whether it fits the server.
        return when (val found = getFilteredPlugins(query, platform, server = null)) {
            is V4Answer.Ok -> found.value.firstOrNull { plugin ->
                plugin.name.normalizedLookup() == normalizedQuery ||
                    plugin.platform(platform)?.platformId?.normalizedLookup() == normalizedQuery
            }?.let { V4Answer.Ok(it) } ?: notListed
            is V4Answer.Problem -> found
            is V4Answer.Failed -> found
        }
    }

    fun putPlugin(plugin: Plugin, primaryPlatformId: PlatformId? = null) {
        primaryPlatformId?.let { pluginCache.put(it, plugin) }
        plugin.platforms.asList().forEach { platformPlugin ->
            pluginCache.put(platformPlugin.platformWithId, plugin)
        }
    }

    /**
     * Finds the plugin [name] means. A name search keeps plugins with a build for [server]; pass null when the
     * plugin is for other servers, whose own resolve decides what fits them. [ifMore] gets several plugins with
     * that exact name, or the search results when none has it; [ifFuzzy] takes the second case when given.
     */
    fun handlePluginSearchFeedback(
        audience: Audience,
        name: String,
        platform: MarketplacePlatform?,
        nameIsId: Boolean,
        ifSingle: (Plugin) -> Unit,
        ifMore: (List<Plugin>) -> Unit,
        exact: Boolean = false,
        server: V4Server? = V4Server.current(),
        ifFuzzy: (List<Plugin>) -> Unit = ifMore,
    ) = async {
        val projectId = isProjectId(name)
        when {
            nameIsId || projectId -> {
                // A prj_ ID, or without a marketplace any v4 ref: marketplace:id or an old ID.
                val found = if (platform == null || projectId) V4Api.project(name).map { it.toPlugin() } else getOrFetchPluginById(platform, name)
                when (found) {
                    is V4Answer.Ok -> ifSingle(found.value)
                    is V4Answer.Problem -> audience.sendFailure("No plugin found")
                    is V4Answer.Failed -> audience.sendFailure(found.retryMessage())
                }
            }

            else -> {
                /** The search's results, or null once [audience] knows the search got no answer. */
                fun searched(server: V4Server?): List<Plugin>? = when (val answer = getFilteredPlugins(name, platform, server)) {
                    is V4Answer.Ok -> answer.value
                    else -> null.also { audience.sendFailure(answer.retryMessage()) }
                }
                val found = resolvePluginSearch(name, searched(server) ?: return@async, exact)
                // Nothing for this server: a plugin with exactly that name for another server type still answers,
                // so the install refuses it with the reason instead of claiming no plugin has that name.
                val resolution = if (found != SearchResolution.NotFound || server == null) found
                    else resolvePluginSearch(name, searched(null) ?: return@async, exactOnly = true)
                when (resolution) {
                    SearchResolution.NotFound -> audience.sendFailure("No plugin matches \"$name\". Try a shorter name or another marketplace.")
                    is SearchResolution.Exact -> ifSingle(resolution.plugin)
                    is SearchResolution.AmbiguousExact -> ifMore(resolution.plugins)
                    is SearchResolution.Results -> ifFuzzy(resolution.plugins)
                }
            }
        }
    }

    internal fun resolvePluginSearch(
        query: String,
        plugins: List<Plugin>,
        exactOnly: Boolean = false,
    ): SearchResolution {
        val ranked = plugins.sortedByRelevance(query)
        val exactMatches = ranked.filter { it.name.equals(query, ignoreCase = true) }

        return when {
            exactMatches.size == 1 -> SearchResolution.Exact(exactMatches.first())
            exactMatches.size > 1 -> SearchResolution.AmbiguousExact(exactMatches)
            exactOnly || ranked.isEmpty() -> SearchResolution.NotFound
            else -> SearchResolution.Results(ranked)
        }
    }

    /**
     * Sorts the plugins by relevance to the query, this also takes downloads etc. into account
     */
    fun List<Plugin>.sortedByRelevance(query: String): List<Plugin> = sortedByDescending {
        it.totalDownloads * if (query.equals(it.name, true)) 50 else 1 // Arbitrary bias to exact matches
    }

    /** A Plugin Portal project ID, `prj_` and 12 letters or digits; it names one plugin, so it needs no --byId. */
    internal fun isProjectId(name: String) = PROJECT_ID.matches(name)
    private val PROJECT_ID = Regex("^prj_[0-9A-Za-z]{12}$")

    private fun String.normalizedLookup(): String =
        lowercase().filter { it.isLetterOrDigit() }
}
