package gg.flyte.pluginportal.common.types

import com.google.gson.JsonObject
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.managers.PluginModificationManager
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.ActionResponseString
import gg.flyte.pluginportal.common.util.missingDependencies
import gg.flyte.pluginportal.common.util.networkDependencyHint
import gg.flyte.pluginportal.common.v4.ChangeOptions
import gg.flyte.pluginportal.common.v4.ChangeResult
import gg.flyte.pluginportal.common.v4.InstallOutcome
import gg.flyte.pluginportal.common.v4.PluginChanges
import gg.flyte.pluginportal.common.v4.ResolveQuery
import gg.flyte.pluginportal.common.v4.V4Answer
import gg.flyte.pluginportal.common.v4.V4Api
import gg.flyte.pluginportal.common.v4.V4Installer
import gg.flyte.pluginportal.common.v4.V4Resolve
import gg.flyte.pluginportal.common.v4.V4Target
import gg.flyte.pluginportal.common.v4.blocksInstall
import gg.flyte.pluginportal.common.v4.changeNotes
import gg.flyte.pluginportal.common.v4.failureMessage
import gg.flyte.pluginportal.common.v4.logChangeFailed
import gg.flyte.pluginportal.common.v4.logText
import gg.flyte.pluginportal.common.v4.marketplaceOf
import gg.flyte.pluginportal.common.v4.offeredChoice
import gg.flyte.pluginportal.common.v4.refusal
import gg.flyte.pluginportal.common.v4.retryMessage
import gg.flyte.pluginportal.common.v4.knownDependencies
import gg.flyte.pluginportal.common.v4.skippedText
import gg.flyte.pluginportal.common.v4.text
import gg.flyte.pluginportal.common.v4.v4Name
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
        val tracked = LocalPluginCache.find { it.platform == marketplacePlatform && it.platformId == id }
        if (tracked?.blocksInstall { return@SocketAction PluginActionResponse(false, it.reason) } == true) {
            return@SocketAction PluginActionResponse(false, "Plugin already installed; use Update instead")
        }
        
        val plugin = when (val found = MarketplacePluginCache.getOrFetchPluginById(marketplacePlatform, id)) {
            is V4Answer.Ok -> found.value
            is V4Answer.Problem -> return@SocketAction PluginActionResponse(false, "Plugin not found")
            is V4Answer.Failed -> return@SocketAction PluginActionResponse(false, found.retryMessage())
        }
        val options = ChangeOptions(
            channel = channel,
            version = versionNumber,
            ignoreMinecraftVersion = data.get("ignoreMinecraftVersion")?.asBoolean == true,
        )
        when (val result = PluginChanges.install(V4Target.of(plugin), marketplacePlatform, options)) {
            is ChangeResult.Done -> PluginActionResponse(true, notes(plugin.name, result, options, marketplacePlatform))
            is ChangeResult.Refused -> refusal(result.answer, id, marketplacePlatform)
            is ChangeResult.Failed -> PluginActionResponse(false, result.reason)
            is ChangeResult.UpToDate, is ChangeResult.AlreadyOn -> PluginActionResponse(false, "Plugin already installed; use Update instead")
        }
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
        val options = ChangeOptions(
            channel = data.get("channel")?.asString?.takeIf { it.isNotBlank() },
            version = data.get("version")?.asString?.takeIf { it.isNotBlank() },
            ignoreServerType = data.get("ignoreServerType")?.asBoolean == true,
            ignoreMinecraftVersion = data.get("ignoreMinecraftVersion")?.asBoolean == true,
        )
        when (val result = PluginChanges.update(localPlugin, options)) {
            is ChangeResult.Done -> PluginActionResponse(true, notes(localPlugin.name, result, options, marketplacePlatform))
            is ChangeResult.AlreadyOn -> PluginActionResponse(true, "Plugin is already up to date", needsRestart = false)
            is ChangeResult.UpToDate -> PluginActionResponse(true, listOfNotNull(
                "Plugin is already up to date.",
                result.answer.skippedText().ifEmpty { null },
                result.answer.offeredChoice()?.networkHint(id, marketplacePlatform, update = true),
            ).joinToString(" "), needsRestart = false)
            is ChangeResult.Refused -> refusal(result.answer, id, marketplacePlatform, update = true)
            is ChangeResult.Failed -> PluginActionResponse(false, result.reason)
        }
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

        val message = switchMarketplace(localPlugin, targetPlatform)
        PluginActionResponse(message == null, message)
    }
}

/**
 * Moves [localPlugin] to [target]: the API resolves the version on that marketplace only, and the JAR is staged
 * as an update. Null on success, else the reason.
 */
fun switchMarketplace(localPlugin: LocalPlugin, target: MarketplacePlatform): String? {
    if (localPlugin.manualUpdateUnresolved) return LocalPluginCache.heldReason(localPlugin)
    val options = ChangeOptions(channel = localPlugin.preferredChannel)
    val answer = when (val resolved = V4Api.resolve(ResolveQuery(localPlugin.ref, channel = options.channel, from = target), options.server)) {
        is V4Answer.Ok -> resolved.value
        else -> return resolved.failureMessage().also {
            logChangeFailed("Switch of ${localPlugin.name} to ${target.displayName}", "the catalog lookup failed: ${resolved.logText()}")
        }
    }
    val pick = answer.pick ?: return "${answer.refusal()} ${localPlugin.name} stays on ${localPlugin.platform.displayName}."
    if (marketplaceOf(pick.download?.marketplace ?: target.v4Name) != target) {
        return "${answer.project.name} has no ${target.displayName} download. ${localPlugin.name} stays on ${localPlugin.platform.displayName}."
    }
    return when (val outcome = V4Installer.install(V4Target(answer.project.id, answer.project.name), pick, replacing = localPlugin)) {
        is InstallOutcome.Installed -> null
        is InstallOutcome.Failed -> "Platform switch failed: ${outcome.reason}"
    }
}

/** Remote results are text: the API's reason, then the dashboard choice or console command that would install it. */
private fun refusal(answer: V4Resolve, platformId: String, marketplace: MarketplacePlatform, update: Boolean = false) =
    PluginActionResponse(false, listOfNotNull(
        answer.refusal(),
        answer.offeredChoice()?.networkHint(platformId, marketplace, update),
    ).joinToString(" "))

/** What the local command says after an install or update, as one text for the dashboard or proxy. */
private fun notes(name: String, result: ChangeResult.Done, options: ChangeOptions, marketplace: MarketplacePlatform): String? =
    (listOfNotNull(changeNotes(name, result.pick, result.answer, options).text()) +
        PluginPortalBase.plugin.missingDependencies(result.file).map { networkDependencyHint(name, it, result.answer.knownDependencies(), marketplace) })
        .joinToString(" ").ifEmpty { null }

class SocketAction<T>(
    val name: String, 
    private val execute: (T) -> PluginActionResponse
) {
    /** Remote and editor changes share the local commands' lock. */
    fun run(data: T): PluginActionResponse = PluginModificationManager.exclusive { execute(data) }
}
