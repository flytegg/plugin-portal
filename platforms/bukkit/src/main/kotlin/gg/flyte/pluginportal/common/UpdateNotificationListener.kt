package gg.flyte.pluginportal.common

import gg.flyte.pluginportal.common.chat.updateNotice
import gg.flyte.pluginportal.common.commands.lamp.CommandSenderAudience
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent

class UpdateNotificationListener : Listener {
    @EventHandler
    fun sendUpdateAvailableMessage(event: PlayerJoinEvent) {
        val notice = updateNotice(
            includePluginPortal = event.player.hasPermission("pluginportal.admin"),
            includePlugins = event.player.hasPermission("pluginportal.maintain.update"),
        ) ?: return
        CommandSenderAudience(event.player).sendMessage(notice)
    }
}
