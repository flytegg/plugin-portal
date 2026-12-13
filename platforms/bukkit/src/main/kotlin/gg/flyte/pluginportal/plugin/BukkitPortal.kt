package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.bootstrap.PortalEntry
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.UpdateNotificationListener
import gg.flyte.pluginportal.common.commands.lamp.CommandAliasAudience
import gg.flyte.pluginportal.common.commands.lamp.CommandSenderAudience
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.common.runtime.*
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.bukkitServerTypePreference
import org.bstats.bukkit.Metrics
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.server.ServerLoadEvent
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.util.UUID

/**
 * Plugin Portal on Bukkit, Paper and Folia. The plain-Java main class [PluginPortal] runs the self-update
 * bootstrap first and only then loads this class by name, so nothing here can stop an update.
 */
class BukkitPortal(private val plugin: JavaPlugin, private val jarFile: File) : PortalEntry {
    override fun enable() {
        PortalApplication.start(BukkitRuntime(plugin, jarFile))
        plugin.getCommand("pp")!!.apply {
            setExecutor { sender, _, label, args ->
                PluginPortalBase.lamp.dispatch(actor(sender, label), "pp " + args.joinToString(" "))
                true
            }
            setTabCompleter { sender, _, label, args ->
                gg.flyte.pluginportal.plugin.network.ServerTargets.complete(actor(sender, label), "pp " + args.joinToString(" "))
            }
        }
        plugin.server.pluginManager.registerEvents(UpdateNotificationListener(), plugin)
        Metrics(plugin, 18005)
    }

    private fun actor(sender: CommandSender, label: String) = PortalCommandActor(
        CommandAliasAudience(CommandSenderAudience(sender), label), sender.name,
        (sender as? Player)?.uniqueId ?: UUID(0, 0), sender is ConsoleCommandSender,
        { permission -> sender.hasPermission(permission) || sender.hasPermission("pluginportal.admin") },
    )

    override fun disable() {
        PortalApplication.stop()
    }
}

private class BukkitRuntime(private val plugin: JavaPlugin, override val jarFile: File) : PortalRuntime() {
    override val dataFolder get() = plugin.dataFolder
    override val platformLogger get() = plugin.logger
    override val description get() = PluginDescription(plugin.name, plugin.description.version, plugin.description.authors)
    override val server get() = ServerDescription(
        Bukkit.getName(), Bukkit.getVersion(), Bukkit.getBukkitVersion(), Bukkit.getOnlineMode(),
        Bukkit.getPluginManager().plugins.map { InstalledPlugin(it.name, PluginDescription(it.name, it.description.version, it.description.authors), it.isEnabled) },
    )
    override val updateDirectory get() = Bukkit.getUpdateFolderFile()
    override val listen get() = ListenAddress(Bukkit.getIp(), Bukkit.getPort())
    override fun afterPluginsEnabled(action: () -> Unit) {
        plugin.server.pluginManager.registerEvents(object : Listener {
            @EventHandler(priority = EventPriority.MONITOR)
            fun loaded(event: ServerLoadEvent) {
                HandlerList.unregisterAll(this)
                action()
            }
        }, plugin)
    }

    override val serverTypes: List<ServerType> by lazy {
        val descriptor = (Bukkit.getName() + " " + Bukkit.getVersion()).lowercase()
        val platform = when {
            runCatching { Class.forName("io.papermc.paper.threadedregions.RegionizedServer") }.isSuccess -> ServerType.FOLIA
            "purpur" in descriptor -> ServerType.PURPUR
            "pufferfish" in descriptor -> ServerType.PUFFERFISH
            "paper" in descriptor || runCatching { Class.forName("com.destroystokyo.paper.PaperConfig") }.isSuccess -> ServerType.PAPER
            "spigot" in descriptor -> ServerType.SPIGOT
            else -> ServerType.BUKKIT
        }
        bukkitServerTypePreference(platform)
    }
}
