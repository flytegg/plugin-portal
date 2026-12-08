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
            MarketplacePlatform.ORE -> it.ore
        }
    }
}

// Container for the different platform-specific entries
data class Platforms(
    val modrinth: ModrinthPlatformEntry?,
    val spigotmc: SpigotMCPlatformEntry?,
    val hangar: HangarPlatformEntry?,
    val polymart: PolymartPlatformEntry?,
    /** Sponge plugins on Ore; only v4 answers fill it. */
    val ore: OrePlatformEntry? = null,
) {
    val best get() = modrinth ?: polymart ?: hangar ?: spigotmc ?: ore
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
        ore?.entryId -> ore
        else -> null
    }

    fun asList(): List<PlatformPlugin> = arrayOf(modrinth, hangar, spigotmc, polymart, ore).filterNotNull()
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
    val platformWithId get() = PlatformId(platformId, platform)

    fun newestCompatibleVersion(channel: String?, serverTypePreference: List<ServerType>, minecraftVersion: String? = null): Version? =
        versions.newestCompatibleVersion(channel, serverTypePreference, minecraftVersion)

    abstract val webpageURL: String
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

/** The channels marketplaces use, in order of stability. */
val knownChannels = listOf("release", "beta", "alpha")

/**
 * Only Plugin Portal's own self-update still picks a version here, from the 3.x listing, until it moves to
 * `GET /v4/self`. Every other plugin's version is the API's `resolve` or `updates` answer.
 */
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

/** Releases without a channel come from marketplaces that do not mark prereleases. */
val Version.isStable: Boolean get() = releaseChannel.isNullOrBlank() || isStableChannel(releaseChannel)

private fun isStableChannel(channel: String) = channel.equals("release", ignoreCase = true) || channel.equals("stable", ignoreCase = true)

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

class OrePlatformEntry(
    entryId: String,
    platform: MarketplacePlatform,
    platformId: String,
    author: String,
    description: String?,
    iconURL: String?,
    downloads: Int,
    lastModified: Date?,
    versions: List<Version>,
    private val url: String?,
) : PlatformPlugin(entryId, platform, platformId, author, description, iconURL, downloads, lastModified, versions) {
    override val webpageURL: String get() = url ?: "https://ore.spongepowered.org"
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
