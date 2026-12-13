package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.AuthCreds
import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.logging.logText
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.LocalPluginCache.findFile
import gg.flyte.pluginportal.common.managers.LocalPluginCache.managedFiles
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.managers.PluginModificationManager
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
): LocalPlugin? = PluginModificationManager.exclusive {
    downloadExclusive(update, marketplacePlatform, audience, version, preferredChannel, excludedFromUpdates, onFailure)
}

private fun Plugin.downloadExclusive(
    update: Boolean,
    marketplacePlatform: MarketplacePlatform?,
    audience: Audience?,
    version: Version?,
    preferredChannel: String?,
    excludedFromUpdates: Boolean,
    onFailure: (String) -> Unit,
): LocalPlugin? {
    fun Audience?.logFailure(msg: String, consolemsg: String) {
        onFailure(msg)
        this?.sendFailure(msg)
        if (this == null || !isConsole()) PluginPortalBase.plugin.logger.info(consolemsg)
    }

    val platformPlugin = if (marketplacePlatform != null) {
        platform(marketplacePlatform) ?: run {
            audience.logFailure(
                "$name is not available on ${marketplacePlatform.displayName}.",
                "Download blocked for $name ($id) because ${marketplacePlatform.displayName} is not available."
            )
            return null
        }
    } else {
        platforms.bestDownloadable ?: run {
            audience.logFailure(
                "No enabled downloadable platform is available for $name.",
                "Download blocked for $name ($id) because no enabled downloadable platform is available."
            )
            return null
        }
    }
    val platform = platformPlugin.platform
    if (!Config.isDownloadPlatformEnabled(platform)) {
        audience.logFailure(
            "Downloading from ${platform.name} is disabled in config.yml.",
            "Download blocked for $name ($platform ${platformPlugin.platformId}) because the platform is disabled."
        )
        return null
    }
    val serverTypes = currentServerTypePreference()
    val minecraftVersion = currentMinecraftVersion()
    val version = version
        ?: platformPlugin.newestCompatibleVersionWithFallback(preferredChannel, serverTypes, minecraftVersion) {
            API.getPluginVersions(platformPlugin.platformWithId)?.toList()
        }
        ?: run {
            audience.logFailure(
                "No compatible version found for ${preferredChannel ?: "the default channel"}",
                "No compatible version found for $name ($platform ${platformPlugin.platformId})"
            )
            return null
        }

    // Spigot's update folder replaces the installed JAR with the same file name, so an update keeps that name.
    val replacing = if (update) LocalPluginCache.find(::isParentOf) else null
    val installedName = replacing?.let { runCatching { it.managedFiles() }.getOrNull()?.firstOrNull()?.name ?: it.findFile()?.name }
    val jarFile = if (isPaperRuntime()) File(if (update) Constants.UPDATE_DIRECTORY else Constants.INSTALL_DIRECTORY, Config.getJarName(platform, platformPlugin.platformId, name, version.versionNumber))
        else if (update) File(Constants.UPDATE_DIRECTORY, installedName ?: getFullDownloadedName(platform))
        else File(Constants.INSTALL_DIRECTORY, getFullDownloadedName(platform))
    if (jarFile.exists()) {
        val sha256 = HashType.SHA256.hash(jarFile)
        val ownedHere = LocalPluginCache.any { owner ->
            owner.sha256.equals(sha256, true) &&
                (owner === replacing || (owner.platform == platform && owner.platformId == platformPlugin.platformId))
        }
        if (!ownedHere) {
            audience.logFailure(
                "${jarFile.name} is already there and isn't tracked. Rename or remove it first.",
                "Download blocked for $name ($platform ${platformPlugin.platformId}) because ${jarFile.name} exists and is not tracked for this plugin."
            )
            return null
        }
    }
    if (!update && LocalPluginCache.hasPlugin(this)) {
        audience.logFailure("This plugin is already installed", "$name is already installed")
        return null
    }

    val downloadUrl = version.downloadURL ?: if (platform == MarketplacePlatform.POLYMART) {
        val polymart = platformPlugin as? PolymartPlatformEntry
        if (polymart?.premium != null) {
            audience.logFailure(
                "Downloading premium Polymart plugins is currently not supported.",
                "Unable to download premium Polymart plugin $name (${platformPlugin.platformId})"
            )
            return null
        }
        getPolymartDownloadUrl(platformPlugin.platformId)
    } else {
        null
    }

    if (downloadUrl == null) {
        audience.logFailure("""
            PluginPortal cannot determine a download URL for this plugin.
            This is usually because the plugin author is using an external download link not recognizable by plugin portal.
            """.trimIndent(), "Unable to determine a download URL for $name ($platform ${platformPlugin.platformId})" )
        return null
    }

    val file = download(
        URL(downloadUrl),
        jarFile,
        audience, expectedSha256 = version.sha256, onFailure = onFailure,
    ) ?: return null

    LocalPluginCache.removeIf { plugin ->
        plugin.platformId == platformPlugin.platformId || plugin.entryId == platformPlugin.entryId || isParentOf(plugin)
    }

    val descriptorMetadata = JarPluginMetadataReader.read(file)
    val newPlugin = LocalPlugin(
        entryId = platformPlugin.entryId,
        platformId = platformPlugin.platformId,
        name = name,
        version = version.versionNumber,
        platform = platform,
        sha256 = HashType.SHA256.hash(file),
        sha512 = HashType.SHA512.hash(file),
        descriptorName = descriptorMetadata?.name,
        descriptorMainClass = descriptorMetadata?.mainClass,
        descriptorVersion = descriptorMetadata?.version,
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

fun download(url: URL, destination: File, audience: Audience?, authCreds: AuthCreds? = null, expectedSha256: String? = null, onFailure: (String) -> Unit = {}, expectedSha512: String? = null, unhashedHosts: Set<String>? = null): File? = runCatching {
    downloadJar(url, destination, currentServerTypePreference(), expectedSha256, authCreds?.mclKey, expectedSha512, unhashedHosts)
}.onFailure {
    val reason = downloadFailureReason(it)
    // The reason names a network error by type only; the log adds its message (URLs cut to the host).
    val detail = if (it is IllegalArgumentException || it is IllegalStateException) "" else " (${it.logText()})"
    logger.warning("Download of ${destination.name} from ${url.host} failed: $reason$detail")
    onFailure(reason)
    audience?.sendFailure(reason)
}.getOrNull()

/** Validation failures carry a user-facing message; network errors are named by type and host only. */
internal fun downloadFailureReason(failure: Throwable): String = when (failure) {
    is IllegalArgumentException, is IllegalStateException -> failure.message ?: "Download failed"
    is java.net.UnknownHostException -> "Download failed: cannot resolve ${failure.message}."
    is java.net.SocketTimeoutException -> "Download failed: the marketplace did not respond in time."
    else -> "Download failed: ${failure::class.simpleName}."
}
