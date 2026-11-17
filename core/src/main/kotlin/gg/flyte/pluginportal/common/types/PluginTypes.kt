package gg.flyte.pluginportal.common.types

import com.google.gson.annotations.SerializedName
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerPlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import java.util.*
import kotlin.collections.find

// The root response object for a plugin search
data class PluginSearchResponse(
    val plugins: List<Plugin>, val pagination: Pagination
)

// Represents a single plugin in the search results
data class Plugin(
    @SerializedName("_id") val id: String,
    val name: String,
    val totalDownloads: Int,
    val platforms: Platforms,
    val createdAt: Date,
    val updatedAt: Date
) {
    val downloadableName get() = name.replace(Regex("[/\\\\]"), "")
    fun getFullDownloadedName(platform: MarketplacePlatform) = "[PP] $downloadableName ($platform).jar"
    val sanitisedDescription get() = platforms.bestDownloadable?.description?.replace("\n", " ") ?: platforms.best?.description?.replace("\n", " ")
    val bestPlatform get() = platforms.bestDownloadable?.platform
    val iconURL
        get() = platforms.asList()
            .find { listOf(".jpg", ".png").any { ext -> it.iconURL?.contains(ext) == true } }?.iconURL
            ?: platforms.best?.iconURL

    fun isParentOf(local: LocalPlugin): Boolean = local.platformId == platform(local.platform)?.platformId

    fun platform(platform: MarketplacePlatform): PlatformPlugin? = platforms.let {
        when (platform) {
            MarketplacePlatform.MODRINTH -> it.modrinth
            MarketplacePlatform.HANGAR -> it.hangar
            MarketplacePlatform.SPIGOTMC -> it.spigotmc
            MarketplacePlatform.POLYMART -> it.polymart
        }
    }
}

// Container for the different platform-specific entries
data class Platforms(
    val modrinth: ModrinthPlatformEntry?,
    val spigotmc: SpigotMCPlatformEntry?,
    val hangar: HangarPlatformEntry?,
    val polymart: PolymartPlatformEntry?
) {
    val best get() = modrinth ?: polymart ?: hangar ?: spigotmc
    val bestDownloadable get() = asList().firstOrNull { Config.isDownloadPlatformEnabled(it.platform) }
    val available get() = asList().map(PlatformPlugin::platform)
    val availableDownloadPlatforms get() = asList()
        .filter { Config.isDownloadPlatformEnabled(it.platform) }
        .map(PlatformPlugin::platform)

    fun byEntryId(id: String): PlatformPlugin? = when (id) {
        modrinth?.entryId -> modrinth
        spigotmc?.entryId -> spigotmc
        hangar?.entryId -> hangar
        polymart?.entryId -> polymart
        else -> null
    }

    fun asList(): List<PlatformPlugin> = arrayOf(modrinth, hangar, spigotmc, polymart).filterNotNull()
    fun has(platform: MarketplacePlatform): Boolean = available.contains(platform)
}

abstract class PlatformPlugin(
    @SerializedName("_id")
    val entryId: String,
    val platform: MarketplacePlatform,
    val platformId: String,
    val author: String,
    val description: String?,
    val iconURL: String?,
    val downloads: Int,
    @SerializedName(value = "lastModified", alternate = ["lastUpdated"])
    val lastModified: Date?,
    val versions: List<Version>
) {
    // TODO: People will be able to CONFIGURE whether or not they want to use alpha/beta etc. Calculate this variable based on that config.
    val latestVersion get() = versions.getOrNull(0) ?: throw NullPointerException("$platformId has no available versions (1)")
    // TODO: Add a way to configure, per-plugin, whether or not this should be paper/bukkit ONLY (FAWE Paper, per e.g.)
    val latestBukkitPaperVersion get() = versions.find(Version::isBukkitPaper) ?: throw NullPointerException("$platformId has no available BUKKIT versions (2)")
    val bukkitPaperVersions get() = versions.filter { it.isBukkitPaper }
    val platformWithId get() = PlatformId(platformId, platform)

    fun compatibleVersions(serverTypePreference: List<ServerType>): List<Version> =
        versions.compatibleVersions(serverTypePreference)

    fun compatibleVersions(serverTypePreference: List<ServerType>, minecraftVersion: String?): List<Version> =
        versions.compatibleVersions(serverTypePreference, minecraftVersion)

    fun newestCompatibleVersion(channel: String?, serverTypePreference: List<ServerType>, minecraftVersion: String? = null): Version? =
        versions.newestCompatibleVersion(channel, serverTypePreference, minecraftVersion)

    fun exactCompatibleVersion(versionNumber: String, channel: String?, serverTypePreference: List<ServerType>, minecraftVersion: String? = null): ExactVersionSelection {
        return versions.exactCompatibleVersion(versionNumber, channel, serverTypePreference, minecraftVersion)
    }

    fun newestBukkitPaperVersion(channel: String?): Version? =
        bukkitPaperVersions.firstOrNull { channel == null || it.releaseChannel.equals(channel, ignoreCase = true) }

    fun bukkitPaperVersion(versionNumber: String): Version? =
        bukkitPaperVersions.firstOrNull { it.versionNumber == versionNumber }

    abstract val webpageURL: String
}

sealed class ExactVersionSelection {
    data class Found(val version: Version) : ExactVersionSelection()
    data class Ambiguous(val channels: List<String>) : ExactVersionSelection()
    object NotFound : ExactVersionSelection()
}

fun List<Version>.compatibleVersions(serverTypePreference: List<ServerType>, minecraftVersion: String? = null): List<Version> =
    mapNotNull { version -> version.forRuntime(serverTypePreference) }
        .preferMinecraftVersion(minecraftVersion)

fun List<Version>.exactCompatibleVersion(versionNumber: String, channel: String?, serverTypePreference: List<ServerType>, minecraftVersion: String? = null): ExactVersionSelection {
    val matches = mapNotNull { version -> version.forRuntime(serverTypePreference) }
        .filter { version -> version.versionNumber == versionNumber }
        .filter { version -> channel == null || version.releaseChannel.equals(channel, ignoreCase = true) }
        .preferMinecraftVersion(minecraftVersion)

    if (matches.isEmpty()) return ExactVersionSelection.NotFound

    val channels = matches
        .map { version -> version.releaseChannel ?: "default" }
        .distinctBy { versionChannel -> versionChannel.lowercase() }
        .sorted()

    if (channel == null && channels.size > 1) return ExactVersionSelection.Ambiguous(channels)

    return ExactVersionSelection.Found(matches.bestCompatibleVersion(serverTypePreference)!!)
}

/** The newest release wins; within that release, the file built for the most specific server type. */
private fun List<Version>.bestCompatibleVersion(serverTypePreference: List<ServerType>): Version? {
    val newest = maxByOrNull { version -> version.releasedAt } ?: return null
    val release = newest.releaseKey
    return filter { version -> version.releaseKey == release }.minWithOrNull(
        compareBy<Version> { version -> version.bestServerTypeRank(serverTypePreference) }
            .thenByDescending { version -> version.releasedAt }
    )
}

internal val serverTypeTokens = ServerType.values().map { it.name.lowercase() }.toSet() + "bungee"

/** One release can ship per-server files such as `2.8.0-paper` and `2.8.0-bukkit`. */
internal val Version.releaseKey: String
    get() = versionNumber.lowercase().split('-', '+', '_').filterNot { it in serverTypeTokens }.joinToString("-")

/**
 * With a channel, only that channel qualifies. Without one, the newest compatible stable build wins;
 * when no stable build fits, the newest compatible beta, then any other prerelease.
 */
fun List<Version>.newestCompatibleVersion(channel: String?, serverTypePreference: List<ServerType>, minecraftVersion: String? = null): Version? {
    val runtime = mapNotNull { version -> version.forRuntime(serverTypePreference) }
    val tiers = if (channel != null) listOf(runtime.filter { version -> version.releaseChannel.equals(channel, ignoreCase = true) })
    else runtime.groupBy { version -> version.defaultTier }.toSortedMap().values
    return tiers.firstNotNullOfOrNull { tier -> tier.preferMinecraftVersion(minecraftVersion).bestCompatibleVersion(serverTypePreference) }
}

/** The default order without a channel: stable, beta, then other prereleases. */
private val Version.defaultTier: Int
    get() = when {
        isStable -> 0
        releaseChannel.equals("beta", ignoreCase = true) -> 1
        else -> 2
    }

/** Channels, lowercase, in which [newestCompatibleVersion] finds a build for this server: release, beta, alpha, then others. */
fun List<Version>.compatibleChannels(serverTypePreference: List<ServerType>, minecraftVersion: String? = null): List<String> =
    mapNotNull { version -> version.releaseChannel?.lowercase()?.takeIf(String::isNotBlank) }
        .distinct()
        .filter { channel -> newestCompatibleVersion(channel, serverTypePreference, minecraftVersion) != null }
        .sortedWith(compareBy<String> { channel -> knownChannels.indexOf(channel).let { if (it < 0) knownChannels.size else it } }.thenBy { it })

/** The channels marketplaces use, in order of stability. */
val knownChannels = listOf("release", "beta", "alpha")

/**
 * `--version` values: version numbers newest first, those with a build for this server and its
 * Minecraft version before the rest. With [channel], only that channel.
 */
fun List<Version>.versionSuggestions(serverTypePreference: List<ServerType>, minecraftVersion: String?, channel: String? = null): List<String> {
    fun fits(version: Version) = version.forRuntime(serverTypePreference)?.let { build ->
        minecraftVersion == null || build.supportedMinecraftVersions.isEmpty() || build.explicitlySupportsMinecraftVersion(minecraftVersion)
    } == true
    return filter { it.inChannel(channel) }
        .sortedWith(compareBy<Version> { !fits(it) }.thenByDescending { it.releasedAt })
        .map { it.versionNumber }
        .distinct()
}

private fun Version.inChannel(channel: String?): Boolean =
    channel == null || releaseChannel.equals(channel, ignoreCase = true)

fun PlatformPlugin.newestCompatibleVersionWithFallback(
    channel: String?,
    serverTypePreference: List<ServerType>,
    minecraftVersion: String? = null,
    fetchVersions: () -> List<Version>?
): Version? {
    // The cached slice is partial: a prerelease from it is final only when a channel was asked for,
    // since an older stable build may sit beyond the slice.
    val cached = newestCompatibleVersion(channel, serverTypePreference, minecraftVersion)
        ?.takeIf { channel != null || it.isStable }
    if (cached != null && cached.isSpecificMatch(serverTypePreference, minecraftVersion)) return cached

    // A successful lookup with no match is authoritative, not a reason to reuse the slice.
    val full = fetchVersions()
    if (full != null) return full.newestCompatibleVersion(channel, serverTypePreference, minecraftVersion)
    return cached
}

sealed class VersionSelection {
    data class Found(val version: Version) : VersionSelection()
    data class Refused(val reason: Unavailable) : VersionSelection()
}

/** [newestCompatibleVersionWithFallback], with the reason for a refusal taken from the same version list. */
fun PlatformPlugin.selectNewestCompatibleVersion(
    channel: String?,
    serverTypePreference: List<ServerType>,
    minecraftVersion: String?,
    fetchVersions: () -> List<Version>?,
): VersionSelection {
    var fetched: List<Version>? = null
    val version = newestCompatibleVersionWithFallback(channel, serverTypePreference, minecraftVersion) { fetchVersions().also { fetched = it } }
    return if (version != null) VersionSelection.Found(version)
    else VersionSelection.Refused((fetched ?: versions).whyUnavailable(channel, serverTypePreference, minecraftVersion))
}

/** Why the requested selection found no build, and the one explicit choice that would install something. */
sealed class Unavailable {
    /** No stable build fits, but this prerelease does. */
    data class Prerelease(val version: Version) : Unavailable()
    /** Only a build for another server of the same family fits, such as a Paper-only build on Spigot. */
    data class OtherServerType(val version: Version) : Unavailable()
    /** Builds exist for this server, but none lists this Minecraft version. */
    data class OtherMinecraftVersions(val version: Version, val minecraftVersions: List<String>) : Unavailable()
    data class EmptyChannel(val channel: String) : Unavailable()
    /** [suggestions]: the newest version numbers that fit this server, to name instead. */
    data class VersionNotFound(val versionNumber: String, val suggestions: List<String> = emptyList()) : Unavailable()
    /** Nothing fits this server; [serverTypes] lists what the builds are for. */
    data class NoServerBuild(val serverTypes: List<ServerType>) : Unavailable()
}

/**
 * Explain why [newestCompatibleVersion] (or, with [versionNumber], an exact selection) found nothing.
 * The first reason that has a working alternative wins. Nothing here is installed automatically.
 */
fun List<Version>.whyUnavailable(
    channel: String?,
    serverTypes: List<ServerType>,
    minecraftVersion: String?,
    versionNumber: String? = null,
): Unavailable {
    val candidates = if (versionNumber == null) this else filter { it.versionNumber == versionNumber }
    if (versionNumber != null && candidates.isEmpty())
        return Unavailable.VersionNotFound(versionNumber, versionSuggestions(serverTypes, minecraftVersion).take(3))
    if (channel != null && candidates.none { it.releaseChannel.equals(channel, ignoreCase = true) }) return Unavailable.EmptyChannel(channel)
    // Without a channel any build may install, so only an explicit channel narrows the alternatives.
    val selectable: (Version) -> Boolean = { version -> version.inChannel(channel) }
    val runtime = candidates.mapNotNull { it.forRuntime(serverTypes) }

    if (versionNumber == null && (channel == null || isStableChannel(channel))) {
        val prereleases = runtime.filterNot { it.isStable }.preferMinecraftVersion(minecraftVersion)
        val safest = prereleases.filter { it.releaseChannel.equals("beta", ignoreCase = true) }.ifEmpty { prereleases }
        safest.bestCompatibleVersion(serverTypes)?.let { return Unavailable.Prerelease(it) }
    }

    val otherTypes = serverTypes.withOtherServerTypes()
    if (otherTypes != serverTypes) {
        candidates.mapNotNull { it.forRuntime(otherTypes) }.filter(selectable).preferMinecraftVersion(minecraftVersion)
            .bestCompatibleVersion(otherTypes)
            ?.let { return Unavailable.OtherServerType(it) }
    }

    if (minecraftVersion != null) {
        val forServer = runtime.filter(selectable).ifEmpty { if (channel == null) runtime else emptyList() }
        forServer.bestCompatibleVersion(serverTypes)?.let { newest ->
            val supported = forServer.flatMap { it.supportedMinecraftVersions }.distinct().sortedWith(minecraftVersionOrder)
            return Unavailable.OtherMinecraftVersions(newest, supported)
        }
    }

    return Unavailable.NoServerBuild(candidates.flatMap { version ->
        version.artifacts?.flatMap { it.serverTypes.toList() }.orEmpty() + version.serverTypes
    }.distinct())
}

/** Bukkit-family servers can opt in to builds for other Bukkit-family servers; proxies cannot. */
private val bukkitFamily = listOf(ServerType.PAPER, ServerType.PURPUR, ServerType.PUFFERFISH, ServerType.FOLIA, ServerType.SPIGOT, ServerType.BUKKIT)

fun List<ServerType>.withOtherServerTypes(): List<ServerType> =
    if (any { it in bukkitFamily }) (this + bukkitFamily).distinct() else this

/** Releases without a channel come from marketplaces that do not mark prereleases. */
val Version.isStable: Boolean get() = releaseChannel.isNullOrBlank() || isStableChannel(releaseChannel)

private fun isStableChannel(channel: String) = channel.equals("release", ignoreCase = true) || channel.equals("stable", ignoreCase = true)

internal val minecraftVersionOrder = Comparator<String> { left, right ->
    val leftParts = left.split(".").map { it.toIntOrNull() ?: 0 }
    val rightParts = right.split(".").map { it.toIntOrNull() ?: 0 }
    (0 until maxOf(leftParts.size, rightParts.size))
        .map { index -> leftParts.getOrElse(index) { 0 }.compareTo(rightParts.getOrElse(index) { 0 }) }
        .firstOrNull { it != 0 } ?: 0
}

fun PlatformPlugin.exactCompatibleVersionWithFallback(
    versionNumber: String,
    channel: String?,
    serverTypePreference: List<ServerType>,
    minecraftVersion: String? = null,
    fetchVersions: () -> List<Version>?
): ExactVersionSelection {
    val cached = exactCompatibleVersion(versionNumber, channel, serverTypePreference, minecraftVersion)
    if (cached is ExactVersionSelection.Found && cached.version.isSpecificMatch(serverTypePreference, minecraftVersion)) {
        return cached
    }

    return when (val full = fetchVersions()?.exactCompatibleVersion(versionNumber, channel, serverTypePreference, minecraftVersion)) {
        null, ExactVersionSelection.NotFound -> cached
        else -> full
    }
}

/** Explain an exact-selection failure without confusing missing releases with Minecraft mismatches. */
fun List<Version>.exactVersionFailure(versionNumber: String, channel: String?, serverTypes: List<ServerType>, minecraft: String?): String {
    val matching = filter { it.versionNumber == versionNumber && (channel == null || it.releaseChannel.equals(channel, ignoreCase = true)) }
    if (matching.isEmpty()) return "Version $versionNumber${channel?.let { " in the $it channel" } ?: ""} was not found. Refresh the version list and choose a published release."
    val runtime = matching.exactCompatibleVersion(versionNumber, channel, serverTypes, null)
    if (runtime == ExactVersionSelection.NotFound) return "Version $versionNumber has no ${serverTypes.first().name}-compatible JAR. Choose another version or marketplace."
    return "Version $versionNumber is not marked compatible with Minecraft $minecraft on ${serverTypes.first().name}. Choose another version, or retry with --ignoreMinecraftVersion to skip the Minecraft check. In the dashboard, select Install anyway."
}

private fun List<Version>.preferMinecraftVersion(minecraftVersion: String?): List<Version> {
    val normalized = normalizeMinecraftVersion(minecraftVersion) ?: return this
    val explicitMatches = filter { version -> version.explicitlySupportsMinecraftVersion(normalized) }
    if (explicitMatches.isNotEmpty()) return explicitMatches

    return filter { version -> version.mcVersions.isNullOrEmpty() }
}

private fun Version.isSpecificMatch(serverTypePreference: List<ServerType>, minecraftVersion: String?): Boolean {
    val exactServerType = bestServerTypeRank(serverTypePreference) == 0
    val normalizedMinecraftVersion = normalizeMinecraftVersion(minecraftVersion)
    return exactServerType && (normalizedMinecraftVersion == null || explicitlySupportsMinecraftVersion(normalizedMinecraftVersion))
}

// Detailed entry for a plugin on Modrinth
class ModrinthPlatformEntry(
    entryId: String,
    platform: MarketplacePlatform,
    platformId: String,
    author: String,
    description: String?,
    iconURL: String?,
    downloads: Int,
    lastModified: Date?,
    versions: List<Version>,
    val followers: Int,
    val lastSynced: Date,
) : PlatformPlugin(entryId, platform, platformId, author, description, iconURL, downloads, lastModified, versions) {
    override val webpageURL: String get() = "https://modrinth.com/plugin/${platformId}"
}

// Detailed entry for a plugin on SpigotMC
class SpigotMCPlatformEntry(
    entryId: String,
    platform: MarketplacePlatform,
    platformId: String,
    author: String,
    description: String?,
    iconURL: String?,
    downloads: Int,
    lastModified: Date?,
    versions: List<Version>,
    val rating: SpigotMCRating,
) : PlatformPlugin(entryId, platform, platformId, author, description, iconURL, downloads, lastModified, versions) {
    override val webpageURL: String get() = "https://www.spigotmc.org/resources/${platformId}"
}

class PolymartPlatformEntry(
    entryId: String,
    platform: MarketplacePlatform,
    platformId: String,
    author: String,
    description: String?,
    iconURL: String?,
    downloads: Int,
    lastModified: Date?,
    versions: List<Version>,

    val reviews: PolymartRating,
    val premium: PolymartPremium?
) : PlatformPlugin(entryId, platform, platformId, author, description, iconURL, downloads, lastModified, versions) {
    override val webpageURL: String get() = "https://polymart.org/product/${platformId}&ref=41023"
}

class HangarPlatformEntry(
    entryId: String,
    platform: MarketplacePlatform,
    platformId: String,
    author: String,
    description: String?,
    iconURL: String?,
    downloads: Int,
    lastModified: Date?,
    versions: List<Version>,
    val stars: Int,
) : PlatformPlugin(entryId, platform, platformId, author, description, iconURL, downloads, lastModified, versions) {
    override val webpageURL: String get() = "https://hangar.papermc.io/${author}/${platformId}"
}

data class SpigotMCRating(
    val count: Int, val average: Double
)

data class PolymartRating(
    val count: Int, val stars: Double
)

data class PolymartPremium(
    val price: Double, val currency: String
)

// Represents a single version of a plugin
data class Version(
    val versionNumber: String,
    val releasedAt: Date,
    @SerializedName("channel")
    val releaseChannel: String?,
    val downloadURL: String?,
    val supportedVersions: String?,
    @SerializedName("mcVersions")
    val mcVersions: List<String>? = null,
    val serverTypes: Array<ServerType>,
    val sha256: String?,
    val artifacts: List<VersionArtifact>? = null,
    /** Required dependencies as the marketplace lists them. Missing from older API responses and SpigotMC. */
    val dependencies: List<VersionDependency>? = null,
) {
    fun forRuntime(preference: List<ServerType>): Version? {
        if (artifacts.isNullOrEmpty()) return this.takeIf { isCompatibleWith(preference) }
        val artifact = artifacts.minByOrNull { candidate ->
            preference.indexOfFirst { it in candidate.serverTypes }.takeIf { it >= 0 } ?: Int.MAX_VALUE
        }?.takeIf { candidate -> preference.any { it in candidate.serverTypes } } ?: return null
        return copy(downloadURL = artifact.downloadURL, sha256 = artifact.sha256, serverTypes = artifact.serverTypes,
            mcVersions = artifact.mcVersions ?: mcVersions, artifacts = null)
    }

    val supportedMinecraftVersions: List<String>
        get() = (extractMinecraftVersions(supportedVersions) + mcVersions.orEmpty().mapNotNull(::normalizeMinecraftVersion))
            .distinct()

    val serverPlatforms: Set<ServerPlatform> get() = serverTypes?.map { it.platform }?.toSet() ?: throw NullPointerException("serverTypes array is null!")
    val isBukkitPaper get() = serverPlatforms.let { it.contains(ServerPlatform.BUKKIT) || it.contains(ServerPlatform.PAPER) }

    fun isCompatibleWith(serverTypePreference: List<ServerType>): Boolean =
        bestServerTypeRank(serverTypePreference) != Int.MAX_VALUE

    fun explicitlySupportsMinecraftVersion(minecraftVersion: String?): Boolean {
        val normalized = normalizeMinecraftVersion(minecraftVersion) ?: return false
        // Structured marketplace versions are exact versions, not minor-version wildcards.
        if (!mcVersions.isNullOrEmpty()) return mcVersions.any { it.equals(normalized, ignoreCase = true) }
        return supportedMinecraftVersions.any { supported -> minecraftVersionsMatch(supported, normalized) }
    }

    fun bestServerTypeRank(serverTypePreference: List<ServerType>): Int {
        val availableTypes = serverTypes.toSet()
        val exactServerType = serverTypePreference.firstOrNull()
        if (exactServerType != null && exactServerType in availableTypes) return 0
        val fallbackPreference = serverTypePreference.drop(1)
        val bukkitFallbackRank = fallbackPreference.indexOfFirst { it.platform == ServerPlatform.BUKKIT }
            .takeIf { it >= 0 }
            ?.plus(1)

        fallbackPreference.forEachIndexed { index, preferred ->
            if (preferred in availableTypes) {
                return if (preferred.platform == ServerPlatform.BUKKIT) bukkitFallbackRank ?: index + 1 else index + 1
            }
        }

        return Int.MAX_VALUE
    }
}

private val minecraftVersionPattern = Regex("""\b\d+\.\d+(?:\.\d+)?\b""")

private fun extractMinecraftVersions(value: String?): List<String> =
    value
        ?.let { minecraftVersionPattern.findAll(it).mapNotNull { match -> normalizeMinecraftVersion(match.value) }.toList() }
        ?: emptyList()

private fun normalizeMinecraftVersion(value: String?): String? =
    value
        ?.let { minecraftVersionPattern.find(it)?.value }
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

private fun minecraftVersionsMatch(supported: String, target: String): Boolean {
    if (supported == target) return true
    val supportedParts = supported.split(".")
    val targetParts = target.split(".")
    if (supportedParts.size == 2 && targetParts.size >= 2) {
        return supportedParts[0] == targetParts[0] && supportedParts[1] == targetParts[1]
    }
    if (targetParts.size == 2 && supportedParts.size >= 2) {
        return supportedParts[0] == targetParts[0] && supportedParts[1] == targetParts[1]
    }
    return false
}

// Represents the file hashes for a version
data class Hashes(
    val sha256: String?, val sha512: String?
)

// Holds pagination metadata for the search results
data class Pagination(
    val total: Int, val limit: Int, val offset: Int, val hasMore: Boolean
)

/** A marketplace project another version needs. Only names the project; the JAR decides what is missing. */
data class VersionDependency(val platformId: String, val name: String, val slug: String? = null)

data class VersionArtifact(val serverTypes: Array<ServerType>, val downloadURL: String, val sha256: String?, val mcVersions: List<String>? = null)
