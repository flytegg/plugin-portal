package gg.flyte.pluginportal.common.types

import com.google.gson.JsonObject
import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.LocalPluginCache.findFile
import gg.flyte.pluginportal.common.managers.LocalPluginCache.installUpdate
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.managers.PluginModificationManager
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.ActionResponseString
import gg.flyte.pluginportal.common.util.currentMinecraftVersion
import gg.flyte.pluginportal.common.util.currentServerTypePreference
import gg.flyte.pluginportal.common.util.download
import gg.flyte.pluginportal.common.util.missingDependencies
import gg.flyte.pluginportal.common.util.networkDependencyHint
import net.kyori.adventure.audience.Audience

class SocketActions {
    val install = SocketAction("install") { data: JsonObject ->
        if (!Features.INSTALL.isEnabled()) return@SocketAction PluginActionResponse(false, "Installing plugins is disabled")
        val platform = data.get("platform")?.asString ?: return@SocketAction PluginActionResponse(false, "Missing platform")
        val id = data.get("id")?.asString ?: return@SocketAction PluginActionResponse(false, "Missing id")
        val versionNumber = data.get("version")?.asString?.takeIf { it.isNotBlank() }
        val channel = data.get("channel")?.asString?.takeIf { it.isNotBlank() }

        val marketplacePlatform = MarketplacePlatform.of(platform)
            ?: return@SocketAction PluginActionResponse(false, "Invalid platform: $platform")
        if (!Config.isDownloadPlatformEnabled(marketplacePlatform)) {
            return@SocketAction PluginActionResponse(false, "Downloading from ${marketplacePlatform.name} is disabled in config.yml")
        }
        if (LocalPluginCache.any { it.platform == marketplacePlatform && it.platformId == id }) {
            return@SocketAction PluginActionResponse(false, "Plugin already installed; use Update instead")
        }
        
        val plugin = MarketplacePluginCache.getOrFetchPluginById(marketplacePlatform, id)
            ?: return@SocketAction PluginActionResponse(false, "Plugin not found")

        val platformPlugin = plugin.platform(marketplacePlatform)
            ?: return@SocketAction PluginActionResponse(false, "Plugin not found on $marketplacePlatform")
        val serverTypes = currentServerTypePreference()
        val actualMinecraftVersion = currentMinecraftVersion()
        val ignoreMinecraft = data.get("ignoreMinecraftVersion")?.asBoolean == true
        val minecraftVersion = if (ignoreMinecraft) null else actualMinecraftVersion
        val version = if (versionNumber != null) {
            var fetched: List<Version>? = null
            val selection = platformPlugin.exactCompatibleVersionWithFallback(versionNumber, channel, serverTypes, minecraftVersion) {
                API.getPluginVersions(platformPlugin.platformWithId)?.toList().also { fetched = it }
            }

            when (selection) {
                is ExactVersionSelection.Found -> selection.version
                is ExactVersionSelection.Ambiguous ->
                    return@SocketAction PluginActionResponse(false, "Multiple compatible versions named $versionNumber exist. Select a release channel.")
                ExactVersionSelection.NotFound ->
                    return@SocketAction PluginActionResponse(false, (fetched ?: platformPlugin.versions).exactVersionFailure(versionNumber, channel, serverTypes, actualMinecraftVersion))
            }
        } else {
            when (val selection = platformPlugin.selectNewestCompatibleVersion(channel, serverTypes, minecraftVersion) { API.getPluginVersions(platformPlugin.platformWithId)?.toList() }) {
                is VersionSelection.Found -> selection.version
                is VersionSelection.Refused -> return@SocketAction refusal(plugin.name, platformPlugin, selection.reason, serverTypes, minecraftVersion)
            }
        }

        var failure: String? = null
        val localPlugin = plugin.download(
            update = false,
            marketplacePlatform = marketplacePlatform,
            audience = Audience.empty(),
            version = version,
            preferredChannel = if (versionNumber != null) version.releaseChannel else channel,
            excludedFromUpdates = versionNumber != null,
            onFailure = { failure = it },
        )
        val response = ActionResponseString(localPlugin != null, if (localPlugin == null) failure ?: "Installation failed" else null, localPlugin)
        
        val errorMessage = if (!response.success) {
            PortalLogger.warn("Install failed for $platform $id: ${response.error ?: "unknown error"}")
            response.error ?: "Installation failed"
        } else null
        val notes = localPlugin?.let {
            changeNotes(plugin.name, version, versionNumber == null && channel == null, ignoreMinecraft, actualMinecraftVersion, it.missingDependencies(), marketplacePlatform)
        }
        PluginActionResponse(response.success, errorMessage ?: notes)
    }

    val uninstall = SocketAction("uninstall") { data: JsonObject ->
        if (!Features.DELETE.isEnabled()) return@SocketAction PluginActionResponse(false, "Removing plugins is disabled")
        val platform = data.get("platform")?.asString ?: return@SocketAction PluginActionResponse(false, "Missing platform")
        val id = data.get("id")?.asString ?: return@SocketAction PluginActionResponse(false, "Missing id")

        val marketplacePlatform = MarketplacePlatform.of(platform)
            ?: return@SocketAction PluginActionResponse(false, "Invalid platform: $platform")
            
        val localPlugin = LocalPluginCache.find { it.platformId == id && it.platform == marketplacePlatform }
            ?: return@SocketAction PluginActionResponse(false, "Plugin not installed")

        val response = PluginModificationManager.uninstall(Audience.empty(), localPlugin)
        val errorMessage = if (!response.success && response is ActionResponseString<*>) {
            PortalLogger.warn("Uninstall failed for $platform $id: ${response.error ?: "unknown error"}")
            response.error ?: "Uninstallation failed"
        } else null
        PluginActionResponse(response.success, errorMessage, needsRestart = response.meta != false)
    }

    val update = SocketAction("update") { data: JsonObject ->
        if (!Features.UPDATE.isEnabled()) return@SocketAction PluginActionResponse(false, "Updating plugins is disabled")
        val platform = data.get("platform")?.asString ?: return@SocketAction PluginActionResponse(false, "Missing platform")
        val id = data.get("id")?.asString ?: return@SocketAction PluginActionResponse(false, "Missing id")

        val marketplacePlatform = MarketplacePlatform.of(platform)
            ?: return@SocketAction PluginActionResponse(false, "Invalid platform: $platform")
            
        val localPlugin = LocalPluginCache.find { it.platformId == id && it.platform == marketplacePlatform }
            ?: return@SocketAction PluginActionResponse(false, "Plugin not installed")
        if (!Config.isDownloadPlatformEnabled(marketplacePlatform)) return@SocketAction PluginActionResponse(false, "Downloading from this marketplace is disabled")
        val remote = MarketplacePluginCache.getOrFetchPluginById(marketplacePlatform, id)
            ?: return@SocketAction PluginActionResponse(false, "Plugin not found")
        val platformPlugin = remote.platform(marketplacePlatform)
            ?: return@SocketAction PluginActionResponse(false, "Plugin not found on this marketplace")
        val versionNumber = data.get("version")?.asString?.takeIf { it.isNotBlank() }
        val channel = data.get("channel")?.asString?.takeIf { it.isNotBlank() } ?: localPlugin.preferredChannel
        val ignoreServerType = data.get("ignoreServerType")?.asBoolean == true
        val types = currentServerTypePreference().let { if (ignoreServerType) it.withOtherServerTypes() else it }
        val actualMinecraft = currentMinecraftVersion()
        val ignoreMinecraft = data.get("ignoreMinecraftVersion")?.asBoolean == true
        val minecraft = if (ignoreMinecraft) null else actualMinecraft
        val selected = if (versionNumber != null) {
            var fetched: List<Version>? = null
            when (val selection = platformPlugin.exactCompatibleVersionWithFallback(versionNumber, channel, types, minecraft) { API.getPluginVersions(platformPlugin.platformWithId)?.toList().also { fetched = it } }) {
                is ExactVersionSelection.Found -> selection.version
                is ExactVersionSelection.Ambiguous -> return@SocketAction PluginActionResponse(false, "Version is ambiguous; select a channel")
                ExactVersionSelection.NotFound -> return@SocketAction PluginActionResponse(false, (fetched ?: platformPlugin.versions).exactVersionFailure(versionNumber, channel, types, actualMinecraft))
            }
        } else if (data.has("channel") || ignoreMinecraft || ignoreServerType) {
            when (val selection = platformPlugin.selectNewestCompatibleVersion(channel, types, minecraft) { API.getPluginVersions(platformPlugin.platformWithId)?.toList() }) {
                is VersionSelection.Found -> selection.version
                is VersionSelection.Refused -> return@SocketAction refusal(remote.name, platformPlugin, selection.reason, types, minecraft, update = true)
            }
        } else localPlugin.targetUpdateVersion(remote)
            ?: return@SocketAction localPlugin.whyNoCompatibleUpdate(remote)
                ?.let { reason -> refusal(remote.name, platformPlugin, reason, types, minecraft, update = true) }
            ?: PluginActionResponse(true, "Plugin is already up to date", needsRestart = false)
        if (localPlugin.matchesVersion(selected)) return@SocketAction PluginActionResponse(true, "Plugin is already up to date", needsRestart = false)
            
        // Use the built-in update method from LocalPluginCache
        val response = localPlugin.installUpdate(Audience.empty(), marketplacePlugin = remote, targetVersionOverride = selected, preferredChannelOverride = channel, excludedFromUpdatesOverride = versionNumber != null || localPlugin.excludedFromUpdates)
        val errorMessage = if (!response.success && response is ActionResponseString) {
            PortalLogger.warn("Update failed for $platform $id: ${response.error ?: "unknown error"}")
            response.error ?: "Update failed"
        } else null
        val notes = response.meta?.let {
            changeNotes(remote.name, selected, versionNumber == null && channel == null, ignoreMinecraft, actualMinecraft, it.missingDependencies(), marketplacePlatform)
        }
        PluginActionResponse(response.success, errorMessage ?: notes)
    }

    val toggleBlacklist = SocketAction("toggleBlacklist") { data: JsonObject ->
        val platform = data.get("platform")?.asString ?: return@SocketAction PluginActionResponse(false, "Missing platform")
        val id = data.get("id")?.asString ?: return@SocketAction PluginActionResponse(false, "Missing id")

        val marketplacePlatform = MarketplacePlatform.of(platform)
            ?: return@SocketAction PluginActionResponse(false, "Invalid platform: $platform")

        val localPlugin = LocalPluginCache.find { it.platformId == id && it.platform == marketplacePlatform }
            ?: return@SocketAction PluginActionResponse(false, "Plugin not installed")

        localPlugin.excludedFromUpdates = !localPlugin.excludedFromUpdates
        LocalPluginCache.save()
        PluginActionResponse(true)
    }

    val switchPlatform = SocketAction("switchPlatform") { data: JsonObject ->
        val platform = data.get("platform")?.asString ?: return@SocketAction PluginActionResponse(false, "Missing platform")
        val id = data.get("id")?.asString ?: return@SocketAction PluginActionResponse(false, "Missing id")
        val target = data.get("targetPlatform")?.asString ?: return@SocketAction PluginActionResponse(false, "Missing target platform")

        val marketplacePlatform = MarketplacePlatform.of(platform)
            ?: return@SocketAction PluginActionResponse(false, "Invalid platform: $platform")
        val targetPlatform = MarketplacePlatform.of(target)
            ?: return@SocketAction PluginActionResponse(false, "Invalid platform: $target")
        if (!Config.isDownloadPlatformEnabled(targetPlatform)) {
            return@SocketAction PluginActionResponse(false, "Downloading from ${targetPlatform.name} is disabled in config.yml")
        }

        val localPlugin = LocalPluginCache.find { it.platformId == id && it.platform == marketplacePlatform }
            ?: return@SocketAction PluginActionResponse(false, "Plugin not installed")

        val marketplacePlugin = MarketplacePluginCache.getOrFetchPluginById(localPlugin.platform, localPlugin.platformId)
            ?: return@SocketAction PluginActionResponse(false, "Plugin not found")
        val platformPlugin = marketplacePlugin.platform(targetPlatform)
            ?: return@SocketAction PluginActionResponse(false, "${marketplacePlugin.name} is not available on $targetPlatform")
        val serverTypes = currentServerTypePreference()
        val minecraftVersion = currentMinecraftVersion()
        val version = when (val selection = platformPlugin.selectNewestCompatibleVersion(localPlugin.preferredChannel, serverTypes, minecraftVersion) {
            API.getPluginVersions(platformPlugin.platformWithId)?.toList()
        }) {
            is VersionSelection.Found -> selection.version
            is VersionSelection.Refused -> return@SocketAction refusal(marketplacePlugin.name, platformPlugin, selection.reason, serverTypes, minecraftVersion)
        }

        var failure: String? = null
        val newPlugin = marketplacePlugin.download(
            update = true,
            marketplacePlatform = targetPlatform,
            audience = Audience.empty(),
            version = version,
            preferredChannel = localPlugin.preferredChannel,
            excludedFromUpdates = localPlugin.excludedFromUpdates,
            onFailure = { failure = it },
        ) ?: return@SocketAction PluginActionResponse(false, failure?.let { "Platform switch failed: $it" } ?: "Platform switch failed")

        LocalPluginCache.remove(localPlugin)
        LocalPluginCache.save()
        DiscordWebhookNotifier.managedPluginPlatformSwitched(localPlugin, newPlugin, platformPlugin.webpageURL)
        PluginActionResponse(true)
    }
}

/** Remote results are text: the reason, then the dashboard choice or console command that would install it. */
private fun refusal(pluginName: String, platformPlugin: PlatformPlugin, reason: Unavailable, serverTypes: List<gg.flyte.pluginportal.common.types.enums.ServerType>, minecraftVersion: String?, update: Boolean = false) =
    PluginActionResponse(false, listOfNotNull(
        reason.describe(pluginName, serverTypes, minecraftVersion),
        reason.choice?.networkHint(platformPlugin.platformId, platformPlugin.platform, update),
    ).joinToString(" "))

/**
 * What the local command says after an install or update, as text for the dashboard or proxy:
 * the Minecraft warning, the prerelease notice, then one hint per missing dependency.
 */
internal fun changeNotes(
    pluginName: String,
    version: Version,
    defaultChannel: Boolean,
    ignoredMinecraft: Boolean,
    minecraftVersion: String?,
    missingDependencies: List<String>,
    marketplace: MarketplacePlatform,
): String? =
    (listOfNotNull(
        if (ignoredMinecraft) version.minecraftMismatchWarning(pluginName, minecraftVersion) else null,
        if (defaultChannel) version.prereleaseNotice(pluginName) else null,
    ) + missingDependencies.map { networkDependencyHint(pluginName, it, version.dependencies.orEmpty(), marketplace) })
        .joinToString(" ").ifEmpty { null }

private fun LocalPlugin.missingDependencies(): List<String> =
    findFile()?.let(PluginPortalBase.plugin::missingDependencies).orEmpty()

class SocketAction<T>(
    val name: String, 
    private val execute: (T) -> PluginActionResponse
) {
    /** Remote and editor changes share the local commands' lock. */
    fun run(data: T): PluginActionResponse = PluginModificationManager.exclusive { execute(data) }
}
