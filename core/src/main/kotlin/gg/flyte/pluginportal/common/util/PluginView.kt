package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.fromArgument
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.*
import gg.flyte.pluginportal.common.types.enums.ServerPlatform
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ComponentLike
import net.kyori.adventure.text.event.HoverEvent

/** Per-marketplace facts, shown when hovering the downloads line. Hover text does not wrap, so each fact gets a line. */
fun Plugin.platformDetails(): Component {
    val result = mutableListOf<Component>()
    platforms.asList().forEach { platform ->
        if (result.isNotEmpty()) result += Component.empty()
        result += value(platform.platform.displayName)
        result += line(body("By "), value(platform.author))
        result += line(value(platform.downloads.format()), body(" downloads"))
        when (platform) {
            is ModrinthPlatformEntry -> result += line(value(platform.followers.format()), body(" followers"))
            is HangarPlatformEntry -> result += line(value(platform.stars.format()), body(" stars"))
            is SpigotMCPlatformEntry -> result += line(body("Rated "), value("${platform.rating.average}/5"), body(" from ${platform.rating.count.format()} reviews"))
            is PolymartPlatformEntry -> {
                result += line(body("Rated "), value("${platform.reviews.stars}/5"), body(" from ${platform.reviews.count.format()} reviews"))
                platform.premium?.let { result += line(body("Price "), value("${it.price} ${it.currency}")) }
            }
        }
        platform.lastModified?.let { result += line(body("Updated "), value(it.human())) }
        val version = platform.newestCompatibleVersion(null, currentServerTypePreference(), currentMinecraftVersion())
        if (version == null) result += body("No build for this server")
        else {
            result += line(body("Latest for this server "), value(version.versionNumber))
            result += line(body("Minecraft "), value(version.supportLabel))
            result += body(if (ServerPlatform.FOLIA in version.serverPlatforms) "Supports Folia" else "No Folia support")
        }
    }
    return lines(result)
}

/** `/pp view`: title and author, one-line description, compact facts, then actions. */
fun Audience.sendPluginView(plugin: Plugin) {
    val best = plugin.platforms.best
    val local = LocalPluginCache.fromPlugin(plugin)
    val version = best?.newestCompatibleVersion(null, currentServerTypePreference(), currentMinecraftVersion())
    val description = plugin.sanitisedDescription?.takeIf(String::isNotBlank)
    val result = mutableListOf<Component>()

    result += line(title(plugin.name), *listOfNotNull(best?.author?.let { body(" by $it") }).toTypedArray())
    description?.let {
        val short = it.shortenToLine(0)
        result += body(short).let { text -> if (short == it) text else text.hoverEvent(HoverEvent.showText(hoverText(it))) }
    }
    result += line(value(plugin.totalDownloads.format()), body(" downloads on ${plugin.platforms.available.joinToString(", ") { it.displayName }}"))
        .hoverEvent(HoverEvent.showText(plugin.platformDetails()))
    result += if (version == null) body("No build fits this server.")
        else line(body("Minecraft "), value(version.supportLabel).hoverEvent(HoverEvent.showText(hoverText(version.supportDetails))))

    if (isConsole()) {
        plugin.platforms.asList().forEach { entry ->
            result += line(value(entry.platform.displayName), meta("  ${entry.webpageURL}"))
            result += body("  /pp install \"${entry.platformId}\"${entry.platform.fromArgument()} --byId")
        }
        return sendMessage(lines(result))
    }

    val actions = mutableListOf<ComponentLike>()
    fun add(component: Component) { if (actions.isNotEmpty()) actions += Component.text("  "); actions += component }
    val downloadable = plugin.platforms.bestDownloadable
    when {
        local != null -> {
            val update = MarketplacePluginCache.getCachedPluginById(local.platform, local.platformId)
                ?.takeUnless { local.isUpToDate }?.let(local::targetUpdateVersion)
            if (update != null) add(action("Update to ${update.versionNumber}", "Update ${local.name} from ${local.version} to ${update.versionNumber}.",
                "/pp update \"${local.platformId}\" --byId"))
            else add(meta("Installed ${local.version}"))
            add(action("Uninstall", "Remove ${local.name} from this server.", "/pp uninstall \"${local.platformId}\" --byId"))
        }
        downloadable != null -> add(action("Install", "Install ${plugin.name} from ${downloadable.platform.displayName}.",
            "/pp install \"${downloadable.platformId}\"${downloadable.platform.fromArgument()} --byId"))
        else -> add(meta("Downloads are off for its marketplaces"))
    }
    best?.let { add(link("Open page", "Open ${plugin.name} on ${it.platform.displayName}.", it.webpageURL)) }
    result += line(*actions.toTypedArray())
    sendMessage(lines(result))
}

internal val Version.supportLabel: String
    get() {
        val versions = supportedMinecraftVersions.sortedWith(compareBy(
            { it.split('.')[0].toInt() },
            { it.split('.')[1].toInt() },
            { it.split('.').getOrNull(2)?.toInt() ?: 0 },
        ))
        return when (versions.size) {
            0 -> supportDetails
            1 -> versions.single()
            else -> "${versions.first()} - ${versions.last()}"
        }
    }

internal val Version.supportDetails: String
    get() = supportedMinecraftVersions.takeIf { it.isNotEmpty() }?.joinToString(", ")
        ?: serverTypes.joinToString(", ") { it.name.lowercase() }.takeIf { it.isNotBlank() }
        ?: "Unknown"
