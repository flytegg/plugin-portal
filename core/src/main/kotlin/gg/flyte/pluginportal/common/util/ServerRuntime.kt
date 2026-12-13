package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.types.enums.ServerType

fun currentServerTypePreference(): List<ServerType> =
    runCatching { PluginPortalBase.plugin.serverTypes }.getOrDefault(listOf(ServerType.BUKKIT))

/** What messages call the folder plugins load from: Sponge loads them from mods/. */
fun currentPluginFolder(): String = if (ServerType.SPONGE in currentServerTypePreference()) "mods folder" else "plugins folder"

/** What messages call the machine Plugin Portal runs on: "proxy" on Velocity, else "server". */
fun currentServerNoun(): String = if (ServerType.VELOCITY in currentServerTypePreference()) "proxy" else "server"

fun isPaperRuntime(): Boolean = currentServerTypePreference().any { it == ServerType.PAPER || it == ServerType.FOLIA }

fun currentMinecraftVersion(): String? = runCatching {
    Regex("""\b\d+\.\d+(?:\.\d+)?\b""").find(PluginPortalBase.plugin.server.minecraftVersion)?.value
}.getOrNull()

/** Server types whose builds a Bukkit-family server can load, most specific first. */
fun bukkitServerTypePreference(detected: ServerType): List<ServerType> = when (detected) {
    // Folia refuses plugins that are not marked folia-supported, so Paper builds are not a fallback.
    ServerType.FOLIA -> listOf(detected)
    ServerType.BUKKIT -> listOf(detected)
    ServerType.SPIGOT -> listOf(detected, ServerType.BUKKIT)
    else -> listOf(detected, ServerType.PAPER, ServerType.SPIGOT, ServerType.BUKKIT).distinct()
}
