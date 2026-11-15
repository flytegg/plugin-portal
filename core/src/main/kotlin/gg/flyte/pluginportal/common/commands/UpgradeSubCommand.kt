package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.LatestVersion
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.ReleaseChannelSuggestionProvider
import gg.flyte.pluginportal.common.managers.PluginPortalSelfUpdateManager
import gg.flyte.pluginportal.common.managers.PluginPortalSelfUpdateManager.AvailableUpdate
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import gg.flyte.pluginportal.common.types.Version
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor.AQUA
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Flag
import revxrsal.commands.annotation.Optional
import revxrsal.commands.annotation.SuggestWith
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.Switch
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import kotlin.concurrent.thread

@Command("pp", "pluginportal", "ppm")
@CommandPermission("pluginportal.admin")
class UpgradeSubCommand {
    @Subcommand("upgrade")
    @CommandPermission("pluginportal.admin")
    fun onCommand(
        audience: Audience,
        @Optional @Switch("yes") confirm: Boolean,
        @Optional @Flag("channel") @SuggestWith(ReleaseChannelSuggestionProvider::class) channel: String? = null,
    ) {
        val plugin = PluginPortalBase.plugin
        val currentVersion = plugin.description.version
        val currentChannel = currentVersion.split("-", limit = 2).getOrNull(1) ?: "release"
        val requestedChannel = PluginPortalSelfUpdateManager.normalizeChannel(channel)

        audience.sendInfo("Checking for Plugin Portal updates…")
        
        thread {
            try {
                val marketplaceUpdate = PluginPortalSelfUpdateManager.findMarketplaceUpdate(currentVersion, requestedChannel)

                if (marketplaceUpdate != null) {
                    if (confirm) {
                        performMarketplaceUpgrade(audience, marketplaceUpdate)
                    } else {
                        showAvailableUpdates(
                            audience,
                            currentVersion,
                            currentChannel,
                            requestedChannel,
                            listOf(marketplaceUpdate.targetVersion.toLatestVersion())
                        )
                    }
                    return@thread
                }

                val canonicalPlugin = PluginPortalSelfUpdateManager.fetchCanonicalPlugin()
                if (canonicalPlugin != null) {
                    val target = PluginPortalSelfUpdateManager.findMarketplaceTarget(requestedChannel)
                    if (target == null) {
                        return@thread audience.sendFailure("Can't upgrade Plugin Portal: no compatible version in the $requestedChannel channel.")
                    }
                    return@thread audience.sendInfo("Plugin Portal $currentVersion is up to date in the $requestedChannel channel.")
                }

                if (requestedChannel != PluginPortalSelfUpdateManager.DEFAULT_CHANNEL) {
                    return@thread audience.sendFailure("Can't check the $requestedChannel channel: the Plugin Portal marketplace entry is unavailable.")
                }

                val updateCheck = API.checkForPPUpdate(currentVersion)
                    ?: return@thread audience.sendFailure("Can't check for Plugin Portal updates. Check the server's internet connection.")

                val latest = updateCheck.latest
                if (!updateCheck.updateAvailable || latest == null) {
                    return@thread audience.sendInfo("Plugin Portal $currentVersion is up to date.")
                }
                
                if (confirm) {
                    performLegacyUpgrade(audience, latest)
                } else {
                    showAvailableUpdates(audience, currentVersion, currentChannel, requestedChannel, listOf(latest))
                }
                
            } catch (e: Exception) {
                val reason = e.message ?: e::class.simpleName
                audience.sendFailure("Can't check for Plugin Portal updates: $reason.")
                PluginPortalBase.plugin.logger.warning("Failed to check for Plugin Portal updates: $reason")
            }
        }
    }
    
    private fun showAvailableUpdates(
        audience: Audience,
        currentVersion: String,
        currentChannel: String,
        requestedChannel: String,
        versions: List<LatestVersion>
    ) {
        val result = mutableListOf<Component>(
            title("Plugin Portal upgrade"),
            line(body("Installed "), value(currentVersion.substringBefore("-")), meta(" ${currentChannel.lowercase()}")),
        )
        versions.sortedByDescending { getChannelPriority(it.channel) }.forEach { version ->
            result += line(body("Available "), value(version.version), meta(" ${version.channel.lowercase()}"))
            version.changelog?.split("\n")?.forEach { result += body("  $it") }
        }

        val recommendedVersion = versions.find { it.channel.equals("release", ignoreCase = true) || it.channel.equals("stable", ignoreCase = true) } ?: versions.first()
        val channelSuffix = if (requestedChannel == PluginPortalSelfUpdateManager.DEFAULT_CHANNEL) "" else " --channel $requestedChannel"
        val upgradeCommand = "/pp upgrade --yes$channelSuffix"
        result += if (audience.isConsole()) line(body("To upgrade, run: "), text(upgradeCommand, AQUA))
            else action("Upgrade to ${recommendedVersion.version}", "Download Plugin Portal ${recommendedVersion.version}. It loads after a restart.", upgradeCommand, run = true)
        audience.sendMessage(lines(result))
    }

    private fun performMarketplaceUpgrade(audience: Audience, update: AvailableUpdate) {
        val versionString = update.versionString
        
        audience.sendMessage(progress("Upgrading Plugin Portal to", versionString))
        
        try {
            val currentVersion = PluginPortalBase.plugin.description.version
            PluginPortalBase.plugin.logger.info("Downloading Plugin Portal update $currentVersion -> $versionString")
            val downloaded = PluginPortalSelfUpdateManager.downloadMarketplaceUpdate(update, audience)

            if (!downloaded) {
                PluginPortalBase.plugin.logger.warning("Marketplace Plugin Portal update failed; trying legacy update endpoint.")
                return performLegacyUpgrade(audience, update.targetVersion.toLatestVersion())
            }

            PluginPortalBase.plugin.logger.info("Successfully downloaded Plugin Portal v$versionString")
            DiscordWebhookNotifier.pluginPortalUpdated(currentVersion, versionString, automatic = false)
            sendUpgradeSuccess(audience, versionString)
        } catch (e: Exception) {
            val reason = e.message ?: e::class.simpleName
            audience.sendFailure("Can't download the Plugin Portal update: $reason.")
            PluginPortalBase.plugin.logger.warning("Failed to download Plugin Portal update: $reason")
        }
    }

    private fun performLegacyUpgrade(audience: Audience, targetVersion: LatestVersion) {
        val versionString = targetVersion.version

        try {
            PluginPortalBase.plugin.logger.info("Downloading Plugin Portal update ${PluginPortalBase.plugin.description.version} -> $versionString")
            val result = API.downloadPluginPortalUpdate(versionString, targetVersion.channel.toLegacyUpdateChannel())

            if (!result) return audience.sendFailure("Can't download the Plugin Portal update. The console log has details.")

            PluginPortalBase.plugin.logger.info("Successfully downloaded Plugin Portal v$versionString")
            DiscordWebhookNotifier.pluginPortalUpdated(PluginPortalBase.plugin.description.version, versionString, automatic = false)
            sendUpgradeSuccess(audience, versionString)
        } catch (e: Exception) {
            val reason = e.message ?: e::class.simpleName
            audience.sendFailure("Can't download the Plugin Portal update: $reason.")
            PluginPortalBase.plugin.logger.warning("Failed to download Plugin Portal update: $reason")
        }
    }

    private fun sendUpgradeSuccess(audience: Audience, versionString: String) {
        audience.send(Status.SUCCESS, line(body("Downloaded Plugin Portal "), value(versionString), body(".")), restartNote("upgrade"))
    }
    
    private fun getChannelPriority(channel: String) = when(channel) {
        "stable", "release" -> 4
        "rc" -> 3
        "beta" -> 2
        "alpha" -> 1
        else -> 0
    }

    private fun Version.toLatestVersion() = LatestVersion(
        version = versionNumber,
        channel = releaseChannel ?: "release",
        downloadUrl = downloadURL ?: "",
        changelog = null
    )

    private fun String.toLegacyUpdateChannel(): String =
        if (equals("release", ignoreCase = true)) "stable" else this
}
