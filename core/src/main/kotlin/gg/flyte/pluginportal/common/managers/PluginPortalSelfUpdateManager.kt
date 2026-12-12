package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.bootstrap.SelfUpdate

/**
 * Plugin Portal's own updates. The signed release manifest is the only source, read by the plain-Java
 * [SelfUpdate] bootstrap: at startup before anything else loads, and here for `/pp upgrade`.
 */
object PluginPortalSelfUpdateManager {
    const val DEFAULT_CHANNEL = "stable"

    /** Null when the platform main class didn't start the updater. */
    fun updater(): SelfUpdate? = SelfUpdate.installed()

    /** The manifest knows `stable` and `beta`; `release` is the old name for stable. */
    fun normalizeChannel(channel: String?): String? =
        when (channel?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }) {
            null -> null
            "stable", "release" -> "stable"
            "beta" -> "beta"
            else -> "unknown"
        }

    /** Stable for stable installs; a prerelease install follows beta. */
    fun installedChannel(version: String) = if ('-' in version) "beta" else DEFAULT_CHANNEL
}

internal fun comparePluginPortalVersions(left: String, right: String): Int = SelfUpdate.compareVersions(left, right)
