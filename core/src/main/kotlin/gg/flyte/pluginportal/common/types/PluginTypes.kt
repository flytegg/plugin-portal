package gg.flyte.pluginportal.common.types

import com.google.gson.annotations.SerializedName
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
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

    abstract val webpageURL: String
}

/** The channels marketplaces use, in order of stability. */
val knownChannels = listOf("release", "beta", "alpha")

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
    /** Required dependencies as the marketplace lists them. Missing from older API responses and SpigotMC. */
    val dependencies: List<VersionDependency>? = null,
)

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
