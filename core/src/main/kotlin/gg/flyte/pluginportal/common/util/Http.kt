package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.AuthCreds
import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.PolymartPlatformEntry
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.newestCompatibleVersionWithFallback
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component.text
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** [onFailure] receives the user-facing reason, for callers without an audience such as network results. */
fun Plugin.download(
    update: Boolean,
    marketplacePlatform: MarketplacePlatform?,
    audience: Audience? = null,
    version: Version? = null,
    preferredChannel: String? = null,
    excludedFromUpdates: Boolean = false,
    onFailure: (String) -> Unit = {},
): LocalPlugin? {
    /** [reason] is a clause: chat shows "Can't download X: reason." */
    fun Audience?.logFailure(reason: String, consolemsg: String) {
        onFailure(reason)
        this?.sendFailure("Can't download $name: $reason.")
        if (this == null || !isConsole()) PluginPortalBase.plugin.logger.info(consolemsg)
    }

    val platformPlugin = if (marketplacePlatform != null) {
        platform(marketplacePlatform) ?: run {
            audience.logFailure(
                "it is not on ${marketplacePlatform.displayName}",
                "Download blocked for $name ($id) because ${marketplacePlatform.name} is not available."
            )
            return null
        }
    } else {
        platforms.bestDownloadable ?: run {
            audience.logFailure(
                "no enabled marketplace offers it",
                "Download blocked for $name ($id) because no enabled downloadable platform is available."
            )
            return null
        }
    }
    val platform = platformPlugin.platform
    if (!Config.isDownloadPlatformEnabled(platform)) {
        audience.logFailure(
            "downloads from ${platform.displayName} are off in config.yml",
            "Download blocked for $name ($platform ${platformPlugin.platformId}) because the platform is disabled."
        )
        return null
    }
    val targetDir = if (update) Constants.UPDATE_DIRECTORY else Constants.INSTALL_DIRECTORY
    val jarFile = File(targetDir, getFullDownloadedName(platform))
    val serverTypes = currentServerTypePreference()
    val minecraftVersion = currentMinecraftVersion()
    val version = version
        ?: platformPlugin.newestCompatibleVersionWithFallback(preferredChannel, serverTypes, minecraftVersion) {
            API.getPluginVersions(platformPlugin.platformWithId)?.toList()
        }
        ?: run {
            audience.logFailure(
                "no compatible version${preferredChannel?.let { " in the $it channel" } ?: ""}",
                "No compatible version found for $name ($platform ${platformPlugin.platformId})"
            )
            return null
        }

    if (!update && LocalPluginCache.hasPlugin(this)) {
        audience.logFailure("it is already installed", "$name is already installed")
        return null
    }

    val downloadUrl = version.downloadURL ?: if (platform == MarketplacePlatform.POLYMART) {
        val polymart = platformPlugin as? PolymartPlatformEntry
        if (polymart?.premium != null) {
            audience.logFailure(
                "Plugin Portal can't download premium Polymart plugins",
                "Unable to download premium Polymart plugin $name (${platformPlugin.platformId})"
            )
            return null
        }
        getPolymartDownloadUrl(platformPlugin.platformId)
    } else {
        null
    }

    if (downloadUrl == null) {
        audience.logFailure("its author links to an external download that Plugin Portal can't read", "Unable to determine a download URL for $name ($platform ${platformPlugin.platformId})" )
        return null
    }

    val file = download(
        URL(downloadUrl),
        jarFile,
        null, expectedSha256 = version.sha256,
        onFailure = { audience.logFailure(it, "Download failed for $name (${platformPlugin.platformId}): $it") },
    ) ?: return null

    LocalPluginCache.removeIf { plugin ->
        plugin.platformId == platformPlugin.platformId || plugin.entryId == platformPlugin.entryId || isParentOf(plugin)
    }

    val newPlugin = LocalPlugin(
        entryId = platformPlugin.entryId,
        platformId = platformPlugin.platformId,
        name = name,
        version = version.versionNumber,
        platform = platform,
        sha256 = HashType.SHA256.hash(file),
        sha512 = HashType.SHA512.hash(file),
        installedAt = System.currentTimeMillis(),
        preferredChannel = preferredChannel,
        excludedFromUpdates = excludedFromUpdates,
    )

    LocalPluginCache.add(newPlugin)
    MarketplacePluginCache.putPlugin(this, newPlugin.platformWithId)

    LocalPluginCache.save()

    if (!update) {
        DiscordWebhookNotifier.managedPluginInstalled(newPlugin, platformPlugin.webpageURL)
    }

    return newPlugin
}

fun download(url: URL, destination: File, audience: Audience?, authCreds: AuthCreds? = null, expectedSha256: String? = null, onFailure: (String) -> Unit = {}): File? = runCatching {
    downloadJar(url, destination, currentServerTypePreference(), expectedSha256, authCreds?.mclKey)
}.onFailure {
    val reason = downloadFailureReason(it)
    logger.warning("Plugin download failed: $reason")
    onFailure(reason)
    audience?.sendFailure("Can't download ${destination.name}: $reason.")
}.getOrNull()

/** Validation failures carry a user-facing message; network errors are named by type and host only. */
internal fun downloadFailureReason(failure: Throwable): String = when (failure) {
    is IllegalArgumentException, is IllegalStateException -> failure.message?.asReason() ?: "the download failed"
    is java.net.UnknownHostException -> "the host ${failure.message} could not be found"
    is java.net.SocketTimeoutException -> "the marketplace did not respond in time"
    else -> "the download failed (${failure::class.simpleName})"
}
