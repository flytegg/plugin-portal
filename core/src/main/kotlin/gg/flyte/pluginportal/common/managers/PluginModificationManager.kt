package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.adapters.DownloadManager
import gg.flyte.pluginportal.common.adapters.DownloadRequest
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.managers.LocalPluginCache.managedFiles
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.util.ActionResponse
import gg.flyte.pluginportal.common.util.ActionResponseString
import gg.flyte.pluginportal.common.util.isPluginPortal
import gg.flyte.pluginportal.common.util.isPluginPortalMarketplaceEntry
import net.kyori.adventure.audience.Audience
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

object PluginModificationManager {
    @PublishedApi internal val changes = ReentrantLock()

    /**
     * Runs one plugin change at a time. Local commands, the editor and network operations all install,
     * update, uninstall and switch marketplaces through here. Reentrant, so nested changes are safe.
     * Callers run on worker threads, never the server main thread.
     */
    inline fun <T> exclusive(change: () -> T): T = changes.withLock(change)

    @Deprecated("Use Plugin#download instead")
    fun install(audience: Audience, plugin: Plugin, platformFlag: MarketplacePlatform?): ActionResponse<LocalPlugin> {
        if (LocalPluginCache.hasPlugin(plugin)) {
            return ActionResponseString(false, "Plugin already installed, use the update command instead")
        }

        if (plugin.isPluginPortalMarketplaceEntry) {
            return ActionResponseString(false, "Plugin Portal is already installed")
        }

        val platform = platformFlag ?: plugin.bestPlatform ?: return ActionResponseString(false, "We couldn't find a valid platform!")

        // Use the new download adapter system
        val request = DownloadRequest(
            plugin = plugin,
            targetDirectory = Constants.INSTALL_DIRECTORY,
            audience = audience
        )
        
        val result = DownloadManager.download(request)
        
        return if (result.success) {
            ActionResponseString(true, "Successfully installed ${plugin.name}", result.localPlugin)
        } else {
            ActionResponseString(false, result.error ?: "Installation failed")
        }
    }
    /** On success, meta says whether a restart is needed: false when the server never loaded the plugin. */
    fun uninstall(audience: Audience, localPlugin: LocalPlugin): ActionResponse<Boolean> = exclusive { uninstallExclusive(audience, localPlugin) }

    private fun uninstallExclusive(audience: Audience, localPlugin: LocalPlugin): ActionResponse<Boolean> {
        val targetPlatform = localPlugin.platform
        val targetMessage = "${localPlugin.name} from $targetPlatform with ID ${localPlugin.platformId}"

        if (localPlugin.isPluginPortal) {
            return ActionResponseString(false, "You cannot delete Plugin Portal")
        }

        val files = try { localPlugin.managedFiles() } catch (failure: IllegalArgumentException) {
            return ActionResponseString(false, failure.message ?: "Could not identify plugin JARs safely")
        }

        val loaded = PluginPortalBase.plugin.inventory.recordRemoval(localPlugin, files)

        if (files.isEmpty()) {
            LocalPluginCache.remove(localPlugin)
            LocalPluginCache.save()
            return ActionResponseString(false, "Could not find plugin jar to delete")
        }

        val failedDeletes = LocalPluginCache.deletePlugin(localPlugin, files)
        if (failedDeletes.isNotEmpty()) {
            val fileNames = failedDeletes.joinToString(", ") { it.file.name }
            val failures = failedDeletes.joinToString("; ") { "${it.file.path}: ${it.reason}" }
            PortalLogger.warn("Failed to delete plugin jar for $targetMessage: $failures")
            return ActionResponseString(false, "Could not delete plugin jar: $fileNames. Stop the server and delete it manually.")
        }

        PortalLogger.log(audience, PortalLogger.Action.DELETE, targetMessage)
        DiscordWebhookNotifier.managedPluginUninstalled(localPlugin, localPlugin.marketplaceUrlOrNull())
        return ActionResponseString(true, "Successfully deleted ${localPlugin.name}", loaded)
    }

    private fun LocalPlugin.marketplaceUrlOrNull(): String? =
        runCatching { marketplacePlugin.platform(platform)?.webpageURL }.getOrNull()
}
