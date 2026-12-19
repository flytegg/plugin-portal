package gg.flyte.pluginportal.common.v4

import gg.flyte.pluginportal.common.types.HangarPlatformEntry
import gg.flyte.pluginportal.common.types.ModrinthPlatformEntry
import gg.flyte.pluginportal.common.types.OrePlatformEntry
import gg.flyte.pluginportal.common.types.PlatformPlugin
import gg.flyte.pluginportal.common.types.Platforms
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.PolymartPlatformEntry
import gg.flyte.pluginportal.common.types.PolymartRating
import gg.flyte.pluginportal.common.types.SpigotMCPlatformEntry
import gg.flyte.pluginportal.common.types.SpigotMCRating
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.PolymartPremium
import java.time.Instant
import java.util.Date

/**
 * A v4 project in the shape the chat views already draw. Each listing becomes a marketplace entry with its own
 * stats; the entry ID is the project ID. Versions stay empty: which version to install is a `resolve` answer.
 */
fun V4Project.toPlugin(): Plugin {
    val byMarketplace = listings.orEmpty().mapNotNull { listing -> marketplaceOf(listing.marketplace)?.let { it to listing } }
        .distinctBy { it.first }.toMap()
    fun Long.int() = coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    fun entry(platform: MarketplacePlatform): PlatformPlugin? {
        val l = byMarketplace[platform] ?: return null
        val author = l.author ?: this.author ?: ""
        val summary = l.summary ?: summary
        val icon = l.icon ?: icon
        val updated = l.updatedAt?.let { runCatching { Date.from(Instant.parse(it)) }.getOrNull() }
        return when (platform) {
            MarketplacePlatform.MODRINTH -> ModrinthPlatformEntry(id, platform, l.id, author, summary, icon, l.downloads.int(), updated, emptyList(), (l.followers ?: 0).int(), Date(0))
            MarketplacePlatform.HANGAR -> HangarPlatformEntry(id, platform, l.id, author, summary, icon, l.downloads.int(), updated, emptyList(), (l.stars ?: 0).int())
            MarketplacePlatform.SPIGOTMC -> SpigotMCPlatformEntry(id, platform, l.id, author, summary, icon, l.downloads.int(), updated, emptyList(),
                SpigotMCRating(l.rating?.count?.int() ?: 0, l.rating?.average ?: 0.0))
            MarketplacePlatform.POLYMART -> PolymartPlatformEntry(id, platform, l.id, author, summary, icon, l.downloads.int(), updated, emptyList(),
                PolymartRating(l.reviews?.count?.int() ?: 0, l.reviews?.stars ?: 0.0), l.price?.let { PolymartPremium(it.amount, it.currency) })
            MarketplacePlatform.ORE -> OrePlatformEntry(id, platform, l.id, author, summary, icon, l.downloads.int(), updated, emptyList(), l.url)
        }
    }
    // GitHub listings have no entry and stay out of the chat views.
    return Plugin(
        id, name, downloads.int(),
        Platforms(
            entry(MarketplacePlatform.MODRINTH) as ModrinthPlatformEntry?,
            entry(MarketplacePlatform.SPIGOTMC) as SpigotMCPlatformEntry?,
            entry(MarketplacePlatform.HANGAR) as HangarPlatformEntry?,
            entry(MarketplacePlatform.POLYMART) as PolymartPlatformEntry?,
            entry(MarketplacePlatform.ORE) as OrePlatformEntry?,
        ),
        Date(0), Date(0),
    )
}
