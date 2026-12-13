package gg.flyte.pluginportal.common.v4

import gg.flyte.pluginportal.common.managers.ServerTelemetryManager

import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.managers.LEGACY_ENTRY_ID_PREFIX
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.LocalPluginCache.findFile
import gg.flyte.pluginportal.common.managers.LocalPluginCache.managedFiles
import gg.flyte.pluginportal.common.managers.PluginModificationManager
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.HashType
import gg.flyte.pluginportal.common.util.currentPluginFolder
import gg.flyte.pluginportal.common.util.download
import gg.flyte.pluginportal.common.util.getPluginYML
import gg.flyte.pluginportal.common.util.isJarFile
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.util.JarPluginMetadataReader
import gg.flyte.pluginportal.common.util.isPaperRuntime
import java.io.File
import java.net.URL

/** The project a pick belongs to, as far as the installer needs it. */
class V4Target(
    val projectId: String,
    val name: String,
    /** The listing ID on each marketplace, from the project or search answer. Fetched on demand when empty. */
    listings: Map<MarketplacePlatform, String> = emptyMap(),
    private val listingUrls: Map<MarketplacePlatform, String?> = emptyMap(),
) {
    private var loaded: V4Project? = null
    private var lookedUp = false
    private val listings = listings.toMutableMap()

    /** The project's full listings, asked of the API at most once. */
    private fun load(): V4Project? {
        if (lookedUp) return loaded
        lookedUp = true
        return V4Api.project(projectId).orNull()?.also { project ->
            loaded = project
            project.listings.orEmpty().forEach { listing -> marketplaceOf(listing.marketplace)?.let { listings.putIfAbsent(it, listing.id) } }
        }
    }

    /** Whether [local] tracks this project: by project ID, or for records 3.x wrote, by one of the project's listings. */
    fun tracks(local: LocalPlugin): Boolean = local.projectId == projectId || listingId(local.platform) == local.platformId

    fun listingId(marketplace: MarketplacePlatform): String? = listings[marketplace] ?: load()?.let { listings[marketplace] }

    /** The listing page when the caller already knew it; never asks the API. */
    fun knownListingUrl(marketplace: MarketplacePlatform): String? = listingUrls[marketplace] ?: loaded?.listings.orEmpty()
        .firstOrNull { marketplaceOf(it.marketplace) == marketplace }?.url

    fun listingUrl(marketplace: String?): String? {
        val platform = marketplace?.let(::marketplaceOf)
        platform?.let { listingUrls[it] }?.let { return it }
        val listing = load()?.listings.orEmpty()
        return (listing.firstOrNull { it.marketplace == marketplace } ?: listing.firstOrNull())?.url
    }

    companion object {
        fun of(plugin: gg.flyte.pluginportal.common.types.Plugin) = V4Target(
            plugin.id, plugin.name,
            plugin.platforms.asList().associate { it.platform to it.platformId },
            plugin.platforms.asList().associate { it.platform to it.webpageURL },
        )

        fun of(project: V4Project) = V4Target(
            project.id, project.name,
            project.listings.orEmpty().mapNotNull { l -> marketplaceOf(l.marketplace)?.let { it to l.id } }.toMap(),
            project.listings.orEmpty().mapNotNull { l -> marketplaceOf(l.marketplace)?.let { it to l.url } }.toMap(),
        )
    }
}

sealed interface InstallOutcome {
    data class Installed(val plugin: LocalPlugin) : InstallOutcome
    /** [reason] is one or two sentences for chat, the dashboard and the console alike; [code] is its telemetry reason code. */
    data class Failed(val reason: String, val code: String) : InstallOutcome
}

/** Downloads exactly what the API picked, checks it against the answer's hash, and tracks it. */
object V4Installer {
    /**
     * [replacing] is the installed plugin for an update or marketplace switch: the new JAR is staged in the
     * update folder under the installed file name, which Spigot's update folder needs.
     */
    fun install(
        target: V4Target,
        pick: V4Pick,
        replacing: LocalPlugin? = null,
        preferredChannel: String? = replacing?.preferredChannel,
        excludedFromUpdates: Boolean = replacing?.excludedFromUpdates ?: false,
    ): InstallOutcome {
        val kind = if (replacing == null) ServerTelemetryManager.Change.INSTALL else ServerTelemetryManager.Change.UPDATE
        val outcome = try {
            PluginModificationManager.exclusive { installExclusive(target, pick, replacing, preferredChannel, excludedFromUpdates) }
        } catch (e: Exception) {
            ServerTelemetryManager.recordFailed(kind, "error")
            throw e
        }
        when (outcome) {
            is InstallOutcome.Installed -> ServerTelemetryManager.recordSucceeded(kind)
            is InstallOutcome.Failed -> {
                ServerTelemetryManager.recordFailed(kind, outcome.code)
                // download() already logged the file, host and cause.
                if (outcome.code != "download_failed") logChangeFailed(
                    "${if (replacing == null) "Install" else "Update"} of ${target.name} ${pick.version}", "${outcome.reason} [${outcome.code}]")
            }
        }
        return outcome
    }

    private fun installExclusive(
        target: V4Target,
        pick: V4Pick,
        replacing: LocalPlugin?,
        preferredChannel: String?,
        excludedFromUpdates: Boolean,
    ): InstallOutcome {
        val plan = when (val plan = planDownload(pick)) {
            is DownloadPlan.Fetch -> plan
            is DownloadPlan.Refused -> return InstallOutcome.Failed(plan.reason, "untrusted_file")
            is DownloadPlan.Manual -> return InstallOutcome.Failed(manualDownload(target, pick, plan.marketplace), "manual_download")
        }

        // The source the API chose names the marketplace; a source without one (GitHub) keeps the tracked listing.
        val sourcePlatform = marketplaceOf(plan.marketplace)
        val platform = sourcePlatform ?: replacing?.platform ?: target.anyListing()?.first
            ?: return InstallOutcome.Failed("${target.name} has no marketplace listing Plugin Portal can track.", "no_listing")
        // The tracked listing when the source is unchanged; otherwise the project's listing on the new marketplace.
        val platformId = replacing?.platformId?.takeIf { replacing.platform == platform }
            ?: target.listingId(platform)
            ?: return InstallOutcome.Failed("Could not find ${target.name}'s ${platform.displayName} listing.", "no_listing")
        // Every resolve and updates call excludes the marketplaces config.yml turns off, so the source is enabled.
        val replaced = replacing ?: LocalPluginCache.find(target::tracks)
        val installedName = replacing?.let { runCatching { it.managedFiles() }.getOrNull()?.firstOrNull()?.name ?: it.findFile()?.name }
        // The update folder replaces a JAR by its file name; without the installed file there is nothing to replace.
        if (replacing != null && installedName == null) {
            return InstallOutcome.Failed("Could not find ${replacing.name}'s JAR in the ${currentPluginFolder()}. Install it again with /pp install.", "jar_missing")
        }
        val fileName = if (isPaperRuntime()) Config.getJarName(platform, platformId, target.name, pick.version) else installedName ?: "[PP] ${target.name.replace(UNSAFE_NAME, "")} ($platform).jar"
        val jar = File(if (replacing != null) Constants.UPDATE_DIRECTORY else Constants.INSTALL_DIRECTORY, fileName)
        if (jar.exists()) {
            val sha256 = HashType.SHA256.hash(jar)
            val ownedHere = LocalPluginCache.any { owner ->
                owner.sha256.equals(sha256, true) && (owner === replacing || owner.projectId == target.projectId ||
                    (owner.platform == platform && owner.platformId == platformId))
            }
            if (!ownedHere) return InstallOutcome.Failed("${jar.name} is already there and isn't tracked. Rename or remove it first.", "file_conflict")
        }
        if (replacing == null && replaced != null) return InstallOutcome.Failed("This plugin is already installed", "already_installed")

        var failure: String? = null
        val file = download(URL(plan.url), jar, null, expectedSha256 = plan.sha256, expectedSha512 = plan.sha512,
            unhashedHosts = UNHASHED_HOSTS, onFailure = { failure = it })
            ?: return InstallOutcome.Failed(failure ?: "Download failed", "download_failed")

        // A copy Plugin Portal doesn't track (installed by hand) would load twice. Keep the existing one.
        if (replacing == null) {
            val identity = file.pluginIdentity()
            val twin = identity?.let { id ->
                Constants.INSTALL_DIRECTORY.listFiles().orEmpty().firstOrNull { it != file && it.isJarFile() && it.pluginIdentity() == id }
            }
            if (twin != null) {
                file.delete()
                return InstallOutcome.Failed("$identity is already installed as ${twin.name}. Run /pp recognize to let Plugin Portal manage it.", "already_installed")
            }
        }

        LocalPluginCache.removeIf { plugin ->
            plugin === replacing || target.tracks(plugin) || (plugin.platform == platform && plugin.platformId == platformId)
        }
        val descriptorMetadata = JarPluginMetadataReader.read(file)
        val installed = LocalPlugin(
            // 3.x reads entryId; one it resolves itself keeps a rollback working. The project ID has its own field.
            entryId = replacing?.entryId?.takeIf { replacing.platform == platform && replacing.platformId == platformId }
                ?: legacyEntryId(platform, platformId),
            platformId = platformId,
            name = replacing?.name ?: target.name,
            version = pick.version,
            platform = platform,
            sha256 = HashType.SHA256.hash(file),
            sha512 = HashType.SHA512.hash(file),
            descriptorName = descriptorMetadata?.name,
            descriptorMainClass = descriptorMetadata?.mainClass,
            descriptorVersion = descriptorMetadata?.version,
            installedAt = System.currentTimeMillis(),
            preferredChannel = preferredChannel,
            excludedFromUpdates = excludedFromUpdates,
            projectId = target.projectId,
            versionId = pick.download?.versionId ?: pick.id,
        )
        LocalPluginCache.add(installed)
        LocalPluginCache.save()

        val link = target.knownListingUrl(platform)
        if (replacing == null) DiscordWebhookNotifier.managedPluginInstalled(installed, link)
        else if (replacing.platform != platform) DiscordWebhookNotifier.managedPluginPlatformSwitched(replacing, installed, link)
        else DiscordWebhookNotifier.managedPluginUpdated(replacing, installed, link = link)
        return InstallOutcome.Installed(installed)
    }

    private fun V4Target.anyListing(): Pair<MarketplacePlatform, String>? =
        MarketplacePlatform.entries.firstNotNullOfOrNull { platform -> listingId(platform)?.let { platform to it } }

    private val UNSAFE_NAME = Regex("[/\\\\]")
}

/** The entry ID 3.x writes for a listing it has not resolved yet, and resolves itself on load. */
internal fun legacyEntryId(platform: MarketplacePlatform, platformId: String) =
    "$LEGACY_ENTRY_ID_PREFIX${platform.name.lowercase()}:$platformId"

/** Said when the API picked a version but has no direct download for it. */
fun manualDownload(target: V4Target, pick: V4Pick, marketplace: String?): String {
    val url = target.listingUrl(marketplace)
    return "${target.name} ${pick.version} has no direct download. Download it from ${url ?: "its marketplace page"}, " +
        "put it in the ${currentPluginFolder()}, then run /${runCatching { PluginPortalBase.plugin.commandName }.getOrDefault("pp")} recognize."
}

/** The name a server loads this JAR as (plugin.yml name or Velocity id), or null when it has none. */
private fun File.pluginIdentity(): String? = runCatching { getPluginYML()?.let { it["name"] ?: it["id"] } }.getOrNull()?.toString()
