package gg.flyte.pluginportal.common.commands.lamp

import gg.flyte.pluginportal.plugin.PluginPortal
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import net.kyori.adventure.text.serializer.json.JSONOptions
import org.bukkit.Bukkit
import org.bukkit.entity.Player

/**
 * Spigot has no Adventure of its own. Send players chat JSON in this server's own format
 * (Minecraft 1.21.5 renamed clickEvent/hoverEvent), through vanilla tellraw, which always
 * parses its own version's format. adventure-platform-bukkit is unmaintained and sends the
 * pre-1.21.5 format, so clicks and hovers were lost.
 */
internal object SpigotChat {
    @Suppress("DEPRECATION")
    private val json by lazy { serializer(Bukkit.getUnsafe().dataVersion) }

    fun serializer(dataVersion: Int): GsonComponentSerializer =
        GsonComponentSerializer.builder().options(JSONOptions.byDataVersion().at(dataVersion)).build()

    fun send(player: Player, message: Component) {
        val command = "minecraft:tellraw ${player.uniqueId} ${json.serialize(message)}"
        val dispatch = Runnable { Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command) }
        // Spigot refuses commands from other threads; messages also come from background tasks.
        if (Bukkit.isPrimaryThread()) dispatch.run() else Bukkit.getScheduler().runTask(PluginPortal.instance, dispatch)
    }
}
