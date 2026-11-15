package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.sendFailure
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.newestCompatibleVersionWithFallback
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.*
import net.kyori.adventure.audience.Audience
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import java.io.File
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
    private var updatesAnnounced = false
    @Volatile private var latestVersions: Map<PlatformId, String> = emptyMap()

    /** The newer compatible version found by the last background check, or null when unknown or current. */
    fun latestVersionFor(plugin: LocalPlugin): String? =
        latestVersions[plugin.platformWithId]?.takeIf { it != plugin.version }

    private fun loadLocalPluginData() {
        val plugins = API.fetchLocalPluginRemotes() ?: return pp.logger.warning("Failed to fetch installed plugin data from server")
        if (plugins.isEmpty()) return // unlucky

        plugins.forEach { (entryid, plugin) ->
            if (plugin == null) return@forEach pp.logger.severe("Failed to load plugin with EID: $entryid")
            val platformId = plugin.platforms.byEntryId(entryid)?.platformWithId ?: return@forEach pp.logger.severe("Failed to load platform with EID $entryid")
            putPlugin(plugin, platformId)
        }

        if (!Features.UPDATE.isEnabled()) return
        val tracked = LocalPluginCache.filter { it.name != pp.description.name }
        latestVersions = tracked.mapNotNull { local ->
            runCatching { local.targetUpdateVersion() }.getOrNull()?.let { local.platformWithId to it.versionNumber }
        }.toMap()
        val configured = Config.getUpdateAllExclusions()
        pluginUpdateCount = tracked.count { latestVersionFor(it) != null && Config.updateAllExclusion(it, configured) == null }
        // Console hears about updates once per startup; joins read the latest count.
        if (updatesAnnounced) return
        updatesAnnounced = true
        pluginUpdateNotice(pluginUpdateCount, "/${pp.commandName}", PluginPortalBase.info.hasPremiumEntitlement())
            ?.let { pp.logger.info(it.text) }
    }

    /** What a tracked-plugin update notice says and suggests. [text] is the full console line. */
    data class UpdateNotice(val subject: String, val next: String, val label: String, val command: String) {
        val text get() = "$subject $next"
    }

    /** The notice, or null when nothing needs an update. */
    fun pluginUpdateNotice(count: Int, command: String, premium: Boolean): UpdateNotice? {
        if (count <= 0) return null
        val subject = if (count == 1) "1 tracked plugin has an update." else "$count tracked plugins have updates."
        return if (premium) UpdateNotice(subject, "Run $command updateAll to install ${if (count == 1) "it" else "them"}.", "Update all", "$command updateAll")
        else UpdateNotice(subject, "Run $command list --outdated to see them, then $command update <name>.", "Show updates", "$command list --outdated")
    }

    fun getFilteredPlugins(prefix: String, platform: MarketplacePlatform? = null): List<Plugin> = API.getPlugins(prefix, platform = platform)?.toList() ?: listOf()
    fun getCachedPluginById(platform: MarketplacePlatform, platformId: String): Plugin? = pluginCache[PlatformId(platformId, platform)]
    fun getOrFetchPluginById(platform: MarketplacePlatform, platformId: String): Plugin? {
        val hit = getCachedPluginById(platform, platformId)
        if (hit != null) return hit
        val lookupId = PlatformId(platformId, platform)
        val remote = API.getPluginByPlatformId(lookupId) ?: findPluginByPlatformQuery(platform, platformId)
        if (remote == null) {
            pp.logger.warning("MarketplaceCache failed to fetch ($platform $platformId)")
            return null
        }
        putPlugin(remote, lookupId)
        return remote
    }

    fun refreshPluginById(platform: MarketplacePlatform, platformId: String): Plugin? {
        val lookupId = PlatformId(platformId, platform)
        val remote = API.getPluginByPlatformId(lookupId) ?: return null
        putPlugin(remote, lookupId)
        return remote
    }

    private fun findPluginByPlatformQuery(platform: MarketplacePlatform, query: String): Plugin? {
        val normalizedQuery = query.normalizedLookup()
        return getFilteredPlugins(query, platform)
            .firstOrNull { plugin ->
                plugin.name.normalizedLookup() == normalizedQuery ||
                    plugin.platform(platform)?.platformId?.normalizedLookup() == normalizedQuery
            }
    }

    fun putPlugin(plugin: Plugin, primaryPlatformId: PlatformId? = null) {
        primaryPlatformId?.let { pluginCache.put(it, plugin) }
        plugin.platforms.asList().forEach { platformPlugin ->
            pluginCache.put(platformPlugin.platformWithId, plugin)
        }
    }

    /** Exclusively designed for usage by the RecognizeAll Command. */
    fun addRecognizeAllPluginsToCache(newPlugins: List<LocalPlugin>) {
        val plugins = API.getAllPluginsByPlatformIds(newPlugins.map(LocalPlugin::platformWithId))
            ?: return logger.severe("Failed to fetch newly recognized plugins, they cannot be added to the cache.")

        plugins.keys.forEach { platform ->
            plugins[platform]!!.values.forEach { plugin ->
                val pid = plugin?.platform(platform)?.platformWithId ?: return@forEach
                putPlugin(plugin, pid)
            }
        }
    }

    fun handlePluginSearchFeedback(
        audience: Audience,
        name: String,
        platform: MarketplacePlatform?,
        nameIsId: Boolean,
        ifSingle: (Plugin) -> Unit,
        ifMore: (List<Plugin>) -> Unit,
        exact: Boolean = false
    ) = async {
        when {
            nameIsId -> {
                if (platform == null) {
                    audience.sendFailure("Can't look up ID $name: add --from <marketplace>.")
                } else {
                   getOrFetchPluginById(platform, name)?.let { ifSingle(it) } ?: audience.sendFailure("No plugin has ID $name on ${platform.displayName}.")
                }
            }

            else -> {
                when (val resolution = resolvePluginSearch(name, getFilteredPlugins(name, platform), exact)) {
                    SearchResolution.NotFound -> audience.sendFailure("No plugin matches \"$name\".")
                    is SearchResolution.Exact -> ifSingle(resolution.plugin)
                    is SearchResolution.AmbiguousExact -> ifMore(resolution.plugins)
                    is SearchResolution.Results -> ifMore(resolution.plugins)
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

    fun installPlugin(
        audience: Audience,
        plugin: Plugin,
        platform: MarketplacePlatform,
        targetDirectory: File,
    ): ActionResponse<LocalPlugin> {
        if (!Config.isDownloadPlatformEnabled(platform)) {
            return ActionResponseString(false, "downloads from ${platform.displayName} are off in config.yml")
        }

        val platformPlugin = plugin.platform(platform) ?: return ActionResponseString(false, "it is not on ${platform.displayName}")
        val serverTypes = currentServerTypePreference()
        val minecraftVersion = currentMinecraftVersion()
        val latestVersion = platformPlugin.newestCompatibleVersionWithFallback(null, serverTypes, minecraftVersion) {
            API.getPluginVersions(platformPlugin.platformWithId)?.toList()
        }
            ?: return ActionResponseString(false, "no compatible version on ${platform.displayName}")

        val downloadURL = latestVersion.downloadURL
        if (downloadURL == null && platform != MarketplacePlatform.POLYMART) {
            return ActionResponseString(false, "${platform.displayName} has no download link for it")
        }

        if (downloadURL != null && !isValidDownload(downloadURL)) {
            val errorMsg = when {
                downloadURL.contains("/versions") || downloadURL.contains("/releases") ->
                    "it uses an external download page. Download it by hand from $downloadURL"

                downloadURL.contains("github.com") && !downloadURL.contains("/download") ->
                    "its link is a GitHub page, not a direct download"

                else ->
                    "its download link does not lead to a JAR: $downloadURL"
            }
            return ActionResponseString(false, errorMsg)
        }

        val targetMessage = "${plugin.name} from ${platform.name} with ID ${plugin.id}"
        PortalLogger.log(audience, PortalLogger.Action.INITIATED_INSTALL, targetMessage)

        val newPlugin = plugin.download(
            false,
            platform,
            audience,
            version = latestVersion,
        )
        return if (newPlugin != null) {
            PortalLogger.log(audience, PortalLogger.Action.INSTALL, targetMessage)
            ActionResponseString(true, "Downloaded ${plugin.name} from ${platform.name}.", newPlugin)
        } else {
            PortalLogger.log(audience, PortalLogger.Action.FAILED_INSTALL, targetMessage)
            ActionResponseString(false, "the download failed")
        }
    }

    /**
     * Sorts the plugins by relevance to the query, this also takes downloads etc. into account
     */
    fun List<Plugin>.sortedByRelevance(query: String): List<Plugin> = sortedByDescending {
        it.totalDownloads * if (query.equals(it.name, true)) 50 else 1 // Arbitrary bias to exact matches
    }

    private fun String.normalizedLookup(): String =
        lowercase().filter { it.isLetterOrDigit() }
}
