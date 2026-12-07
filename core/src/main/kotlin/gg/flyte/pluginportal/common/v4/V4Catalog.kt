package gg.flyte.pluginportal.common.v4

import gg.flyte.pluginportal.common.types.HangarPlatformEntry
import gg.flyte.pluginportal.common.types.ModrinthPlatformEntry
import gg.flyte.pluginportal.common.types.PlatformPlugin
import gg.flyte.pluginportal.common.types.Platforms
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.PolymartPlatformEntry
import gg.flyte.pluginportal.common.types.PolymartRating
import gg.flyte.pluginportal.common.types.SpigotMCPlatformEntry
import gg.flyte.pluginportal.common.types.SpigotMCRating
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import java.util.Date

/**
 * A v4 project in the shape the chat views already draw. Listings become marketplace entries; the
 * entry ID is the project ID. Versions stay empty: which version to install is a `resolve` answer.
 */
fun V4Project.toPlugin(): Plugin = plugin(id, name, downloads, listings.orEmpty().map { listing ->
    Entry(listing.marketplace, listing.id, listing.author ?: author, listing.downloads)
}, summary, icon)

fun V4ProjectSummary.toPlugin(): Plugin = plugin(id, name, downloads, listings.orEmpty().mapNotNull { listing ->
    val marketplace = listing.substringBefore(':', "")
    val id = listing.substringAfter(':', "")
    if (marketplace.isEmpty() || id.isEmpty()) null else Entry(marketplace, id, author, 0)
}, summary, icon)

private data class Entry(val marketplace: String, val id: String, val author: String?, val downloads: Long)

private fun plugin(projectId: String, name: String, downloads: Long, entries: List<Entry>, summary: String?, icon: String?): Plugin {
    // One entry per marketplace the plugin knows; GitHub listings have none and stay out of the chat views.
    val byMarketplace = entries.mapNotNull { entry -> marketplaceOf(entry.marketplace)?.let { it to entry } }
        .distinctBy { it.first }.toMap()
    fun entry(platform: MarketplacePlatform): PlatformPlugin? {
        val e = byMarketplace[platform] ?: return null
        val author = e.author ?: ""
        val count = e.downloads.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return when (platform) {
            MarketplacePlatform.MODRINTH -> ModrinthPlatformEntry(projectId, platform, e.id, author, summary, icon, count, null, emptyList(), 0, Date(0))
            MarketplacePlatform.HANGAR -> HangarPlatformEntry(projectId, platform, e.id, author, summary, icon, count, null, emptyList(), 0)
            MarketplacePlatform.SPIGOTMC -> SpigotMCPlatformEntry(projectId, platform, e.id, author, summary, icon, count, null, emptyList(), SpigotMCRating(0, 0.0))
            MarketplacePlatform.POLYMART -> PolymartPlatformEntry(projectId, platform, e.id, author, summary, icon, count, null, emptyList(), PolymartRating(0, 0.0), null)
        }
    }
    return Plugin(
        projectId, name, downloads.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        Platforms(
            entry(MarketplacePlatform.MODRINTH) as ModrinthPlatformEntry?,
            entry(MarketplacePlatform.SPIGOTMC) as SpigotMCPlatformEntry?,
            entry(MarketplacePlatform.HANGAR) as HangarPlatformEntry?,
            entry(MarketplacePlatform.POLYMART) as PolymartPlatformEntry?,
        ),
        Date(0), Date(0),
    )
}
