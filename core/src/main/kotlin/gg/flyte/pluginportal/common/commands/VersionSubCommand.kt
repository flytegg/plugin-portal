package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.managers.PluginPortalSelfUpdateManager
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import gg.flyte.pluginportal.plugin.PortalApplication
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor.*
import net.kyori.adventure.text.format.TextDecoration
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Subcommand

@Command("pp", "pluginportal", "ppm")
@CommandPermission("pluginportal.view")
class VersionSubCommand {
    @Subcommand("info", "version")
    @CommandPermission("pluginportal.view")
    fun onCommand(audience: Audience) {
        val plugin = PluginPortalBase.plugin
        val version = plugin.description.version
        val networkStatus = PortalApplication.network.status
        val versionLine = textSecondary("Version: ").append(Component.text(version, WHITE))
        val platformLine = textSecondary("Platform: ").append(Component.text(plugin.server.name, WHITE))
            .append(textDark("  |  ")).append(textSecondary("Plan: ")).append(
                Component.text(PortalApplication.planLabel(), if (PortalApplication.isAuthed()) GREEN else WHITE))
        val networkLine = textSecondary("Network: ").append(Component.text(networkStatus,
            if (networkStatus == "Connected") GREEN else GRAY))
        var message = Component.empty().decoration(TextDecoration.BOLD, false)
            .append(centerComponentLine(textPrimary("Plugin Portal Info").bold()))
            .append(Component.newline()).append(detailLine(versionLine))
            .append(Component.newline()).append(detailLine(platformLine))
            .append(Component.newline()).append(detailLine(networkLine))
        if (Config.getApiKey().isNullOrBlank()) {
            val account = "pluginportal.link/dashboard?tab=account"
            val link = textPrimary(account).clickEvent(ClickEvent.openUrl("https://$account"))
                .hoverEvent(HoverEvent.showText(textSecondary("Open your account to manage API keys")))
            message = message.append(Component.newline()).append(detailLine(textSecondary("API keys: ").append(link)))
        }
        val restartCount = plugin.inventory.snapshot().restartCount
        if (restartCount > 0) message = message.append(Component.newline()).append(detailLine(
            Component.text("Restart needed: $restartCount ${if (restartCount == 1) "change applies" else "changes apply"} after restart", YELLOW)))
        audience.sendMessage(message.boxed())
        // Show local information immediately, even when the update API is unavailable.
        PortalApplication.runtime.executor.execute {
            val channel = PluginPortalSelfUpdateManager.installedChannel(version)
            val latest = runCatching { PluginPortalSelfUpdateManager.updater()?.check(channel, true)?.takeUnless { it.retry }?.target }.getOrNull()
            if (latest != null) {
                audience.sendMessage(detailLine(textSecondary("Update available: ").append(Component.text(latest.version, WHITE))
                    .append(Component.text("  [Review]", GREEN))
                    .clickEvent(ClickEvent.suggestCommand("/pp upgrade"))
                    .hoverEvent(HoverEvent.showText(textSecondary("Review the update before downloading")))).boxed())
            }
        }
    }

    private fun detailLine(component: Component): Component =
        centerComponentLine(component.decoration(TextDecoration.BOLD, false))
}
