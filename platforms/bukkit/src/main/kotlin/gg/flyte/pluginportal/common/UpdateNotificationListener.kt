package gg.flyte.pluginportal.common

import gg.flyte.pluginportal.common.chat.appendPrimary
import gg.flyte.pluginportal.common.chat.textPrimary
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent

class UpdateNotificationListener : Listener {

    val updatePluginPortalComponent = textPrimary("An update is available for Plugin Portal! ").append(
        Component.text("[Click Here]", NamedTextColor.GRAY).decorate(TextDecoration.UNDERLINED).clickEvent(ClickEvent.suggestCommand("/pp upgrade"))
    ).appendPrimary(" to update.")

    @EventHandler
    fun sendUpdateAvailableMessage(event: PlayerJoinEvent) {
        val audience = gg.flyte.pluginportal.common.commands.lamp.CommandSenderAudience(event.player) {
            gg.flyte.pluginportal.plugin.PluginPortal.instance.audiences
        }
        if (event.player.hasPermission("pluginportal.admin") && PluginPortalBase.updateIsAvailable) {
            audience.sendMessage(updatePluginPortalComponent)
        }

        if (!event.player.hasPermission("pluginportal.maintain.update")) return
        val (notice, command) = MarketplacePluginCache.pluginUpdateNotice(
            MarketplacePluginCache.pluginUpdateCount, "/pp", PluginPortalBase.info.hasPremiumEntitlement(),
        ) ?: return
        audience.sendMessage(
            textPrimary(notice)
                .clickEvent(ClickEvent.suggestCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text("Click to suggest $command")))
        )
    }
}
