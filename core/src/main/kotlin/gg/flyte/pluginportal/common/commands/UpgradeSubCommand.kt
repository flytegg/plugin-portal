package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.managers.ServerTelemetryManager
import gg.flyte.pluginportal.bootstrap.SelfUpdate
import gg.flyte.pluginportal.common.LatestVersion
import gg.flyte.pluginportal.common.util.currentServerNoun
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.ReleaseChannelSuggestionProvider
import gg.flyte.pluginportal.common.managers.PluginPortalSelfUpdateManager
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor.*
import net.kyori.adventure.text.format.TextDecoration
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
        val updater = PluginPortalSelfUpdateManager.updater()
            ?: return audience.sendFailure("The updater did not start. Check the console from ${currentServerNoun()} startup.")
        val currentVersion = updater.version()
        val currentChannel = PluginPortalSelfUpdateManager.installedChannel(currentVersion)
        val requestedChannel = PluginPortalSelfUpdateManager.normalizeChannel(channel) ?: currentChannel
        if (requestedChannel == "unknown") return audience.sendFailure("Plugin Portal has no $channel channel. Use stable or beta.")

        audience.sendInfo("Checking for updates...")

        thread(isDaemon = true, name = "PluginPortal-upgrade") {
            try {
                // The same signed-manifest check the bootstrap runs at startup, without the gradual rollout.
                val decision = PluginPortalSelfUpdateManager.checkForUpgrade(updater, requestedChannel)
                    ?: return@thread audience.updaterStopped()
                val target = decision.target
                if (target == null) {
                    return@thread if (decision.forced || updater.lastError() != null || decision.reason.startsWith("Self-update is off")) {
                        audience.sendFailure(decision.reason)
                    } else {
                        audience.sendSuccess("Plugin Portal is already up to date on channel $requestedChannel!")
                    }
                }
                if (confirm) {
                    performUpgrade(audience, updater, decision)
                } else {
                    val latest = LatestVersion(target.version, target.channel, target.url, target.notes.takeIf { it.isNotBlank() })
                    showAvailableUpdates(audience, currentVersion, currentChannel, requestedChannel, listOf(latest), decision.retry)
                }
            } catch (e: Exception) {
                val reason = e.message ?: e::class.simpleName
                audience.sendFailure("An error occurred while checking for updates: $reason")
                PluginPortalBase.plugin.logger.warning("Failed to check for Plugin Portal updates: $reason")
            }
        }
    }

    private fun showAvailableUpdates(
        audience: Audience,
        currentVersion: String,
        currentChannel: String,
        requestedChannel: String,
        versions: List<LatestVersion>,
        retry: Boolean,
    ) {
        var message = Component.empty()
        
        // Header
        message = message.append(startLine())
        message = message.append(
            centerComponentLine(
                text("Plugin Portal Upgrade", AQUA, TextDecoration.BOLD)
            )
        )
        message = message.append(Component.newline())
        
        // Current version
        message = message.append(
            centerComponentLine(
                Component.empty()
                    .append(text("Current Version: ", GRAY))
                    .append(text(currentVersion.substringBefore("-"), WHITE))
                    .append(text(" (", DARK_GRAY))
                    .append(text(currentChannel.uppercase(), getChannelColor(currentChannel)))
                    .append(text(")", DARK_GRAY))
            )
        )
        message = message.append(Component.newline())
        
        // Available updates header
        message = message.append(
            centerComponentLine(
                text("Available Updates:", YELLOW)
            )
        )
        message = message.append(Component.newline())
        
        // List each available version
        versions.sortedByDescending { getChannelPriority(it.channel) }.forEach { version ->
            val versionString = if (!version.channel.equals("release", ignoreCase = true) && !version.channel.equals("stable", ignoreCase = true)) {
                "${version.version}-${version.channel}"
            } else {
                version.version
            }
            
            // Version header with arrow
            message = message.append(text("  ", DARK_GRAY))
            message = message.append(text("→ ", GOLD))
            message = message.append(text(version.version, WHITE))
            message = message.append(text(" (", DARK_GRAY))
            message = message.append(text(version.channel.uppercase(), getChannelColor(version.channel)))
            message = message.append(text(")", DARK_GRAY))
            message = message.append(Component.newline())
            
            if (retry) message = message.append(retryWarning())

            // Changelog if available
            val changelog = version.changelog
            if (changelog != null) {
                changelog.split("\n").forEach { line ->
                    message = message.append(text("    ", DARK_GRAY))
                    message = message.append(text(line, GRAY))
                    message = message.append(Component.newline())
                }
            }
            if (!retry) message = message.append(Component.newline())
        }
        
        // Upgrade button for the latest stable or specified channel
        val channelSuffix = if (requestedChannel == currentChannel) "" else " --channel $requestedChannel"
        val upgradeCommand = "/pp upgrade --yes$channelSuffix"
        
        if (audience.isConsole()) {
            // For console, show the command to run
            message = message.append(
                centerComponentLine(
                    Component.empty()
                        .append(text("To upgrade, run: ", GRAY))
                        .append(text(upgradeCommand, GREEN))
                )
            )
        } else {
            // For players, show clickable button
            message = message.append(
                centerComponentLine(
                    Component.empty()
                        .append(text("[", DARK_GRAY))
                        .append(
                            text("Upgrade to ${versions.first().version}", AQUA, TextDecoration.UNDERLINED)
                                .clickEvent(ClickEvent.suggestCommand(upgradeCommand))
                                .hoverEvent(HoverEvent.showText(text("Click to fill in $upgradeCommand", AQUA)))
                        )
                        .append(text("]", DARK_GRAY))
                )
            )
        }
        message = message.append(Component.newline())
        
        message = message.append(endLine())
        
        audience.sendMessage(message)
    }
    
    private fun retryWarning() = text("    This version failed to start here twice.", YELLOW).append(Component.newline())

    internal fun performUpgrade(audience: Audience, updater: SelfUpdate, decision: SelfUpdate.Decision) {
        val versionString = decision.target.version

        audience.sendMessage(
            Component.empty()
                .append(startLine())
                .append(text("[PluginPortal] ", DARK_GRAY))
                .append(text("Starting upgrade to ", GRAY))
                .append(text(versionString, AQUA))
                .append(text("...", GRAY))
                .append(Component.newline())
                .append(if (decision.retry) retryWarning() else Component.empty())
                .append(endLine())
        )

        try {
            updater.stage(decision) ?: return audience.updaterStopped()
            if (decision.newlyStaged) {
                ServerTelemetryManager.recordSucceeded(ServerTelemetryManager.Change.SELF_UPDATE)
                DiscordWebhookNotifier.pluginPortalUpdated(updater.version(), versionString, automatic = false)
            }
            sendUpgradeSuccess(audience, versionString, updater)
        } catch (e: SelfUpdate.OwnerChange) {
            audience.sendFailure(e.message!!)
        } catch (e: SelfUpdate.Superseded) {
            audience.sendFailure(e.message!!, "Check again with ", e.command)
        } catch (e: Exception) {
            ServerTelemetryManager.recordFailed(ServerTelemetryManager.Change.SELF_UPDATE, "download_failed")
            val reason = e.message ?: e::class.simpleName
            audience.sendFailure("Failed to download update: $reason")
        }
    }

    private fun Audience.updaterStopped() =
        sendFailure("The updater stopped.", "When Plugin Portal starts, run ", "/pp upgrade")

    internal fun sendUpgradeSuccess(audience: Audience, versionString: String, updater: SelfUpdate) {
        audience.sendMessage(
            Component.empty()
                .append(startLine())
                .append(text("[SUCCESS] ", GREEN))
                .append(text("Plugin Portal has been upgraded to ", GRAY))
                .append(text(versionString, AQUA))
                .append(Component.newline())
                .append(Component.newline())
                .append(text("  ", DARK_GRAY))
                .append(text("Please restart your ${updater.serverType()} to apply the update.", YELLOW))
                .append(Component.newline())
                .append(endLine())
        )
    }
    
    private fun getChannelColor(channel: String) = when(channel) {
        "stable", "release" -> GREEN
        "rc" -> GOLD
        "beta" -> YELLOW
        "alpha" -> RED
        else -> GRAY
    }
    
    private fun getChannelPriority(channel: String) = when(channel) {
        "stable", "release" -> 4
        "rc" -> 3
        "beta" -> 2
        "alpha" -> 1
        else -> 0
    }
}
