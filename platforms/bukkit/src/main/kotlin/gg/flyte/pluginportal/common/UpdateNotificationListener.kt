package gg.flyte.pluginportal.common

import gg.flyte.pluginportal.common.chat.action
import gg.flyte.pluginportal.common.chat.line
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor.YELLOW
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent

class UpdateNotificationListener : Listener {

    @EventHandler
    fun sendUpdateAvailableMessage(event: PlayerJoinEvent) {
        val audience = gg.flyte.pluginportal.common.commands.lamp.CommandSenderAudience(event.player)
        if (event.player.hasPermission("pluginportal.admin") && PluginPortalBase.updateIsAvailable) {
            audience.sendMessage(line(Component.text("A Plugin Portal update is available.", YELLOW), Component.text("  "),
                action("Review", "See what's new before you upgrade.", "/pp upgrade")))
        }

        if (!event.player.hasPermission("pluginportal.maintain.update")) return
        val notice = MarketplacePluginCache.pluginUpdateNotice(
            MarketplacePluginCache.pluginUpdateCount, "/pp", PluginPortalBase.info.hasPremiumEntitlement(),
        ) ?: return
        audience.sendMessage(line(Component.text(notice.subject, YELLOW), Component.text("  "),
            action(notice.label, notice.next, notice.command)))
    }
}
