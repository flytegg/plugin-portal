package gg.flyte.pluginportal.velocity

import com.velocitypowered.api.command.CommandManager
import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import gg.flyte.pluginportal.bootstrap.PortalEntry
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.commands.lamp.CommandAliasAudience
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.common.runtime.*
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.plugin.PortalApplication
import gg.flyte.pluginportal.plugin.network.ServerTargets
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import net.kyori.adventure.pointer.Pointers
import net.kyori.adventure.text.Component
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.logging.Logger

/**
 * Plugin Portal on Velocity. The plain-Java main class [VelocityPluginPortal] runs the self-update
 * bootstrap first and only then loads this class by name, so nothing here can stop an update.
 */
class VelocityPortal(
    private val proxy: ProxyServer,
    private val dataDirectory: File,
    private val plugin: Any,
    /** Pending updates existed before the bootstrap ran: the last run ended without a clean shutdown. */
    private val hadPending: Boolean,
) : PortalEntry {
    override fun enable() {
        val runtime = VelocityRuntime(proxy, dataDirectory)
        // Updates are normally applied on a clean shutdown. A crash or kill leaves them pending: apply them
        // now so the files match what plugins.json records; they load on the next restart.
        if (hadPending && runtime.updateDirectory.listFiles { f -> f.extension == "jar" }.orEmpty().isNotEmpty()) {
            val failures = StagedUpdates.apply(runtime.updateDirectory, runtime.installDirectory, File(runtime.dataFolder, "backups"))
            failures.forEach { runtime.logger.warning(it) }
            runtime.logger.warning("Applied updates left from the last run. Restart the proxy again to load them.")
        }
        PortalApplication.start(runtime)
        registerPpv(proxy.commandManager, plugin)
    }

    override fun disable() = PortalApplication.stop()
}

/** `ppv <args>` runs the shared `pp <args>` command tree as the console or the player who typed it. */
internal fun registerPpv(
    commands: CommandManager,
    plugin: Any,
    dispatch: (PortalCommandActor, String) -> Unit = { actor, command -> PluginPortalBase.lamp.dispatch(actor, command) },
) {
    commands.register(commands.metaBuilder("ppv").aliases("pluginportalvelocity").plugin(plugin).build(), object : SimpleCommand {
        override fun hasPermission(invocation: SimpleCommand.Invocation) = allows(invocation.source(), "pluginportal.view")
        override fun execute(invocation: SimpleCommand.Invocation) {
            dispatch(actor(invocation), "pp " + invocation.arguments().joinToString(" "))
        }
        override fun suggest(invocation: SimpleCommand.Invocation): List<String> =
            ServerTargets.complete(actor(invocation), "pp " + invocation.arguments().joinToString(" "))
        override fun suggestAsync(invocation: SimpleCommand.Invocation): CompletableFuture<List<String>> =
            CompletableFuture.supplyAsync({ suggest(invocation) }, PortalApplication.runtime.executor)
    })
}

private fun allows(source: CommandSource, permission: String) =
    source !is Player || source.hasPermission(permission) || source.hasPermission("pluginportal.admin")

private fun actor(invocation: SimpleCommand.Invocation): PortalCommandActor {
    val source = invocation.source()
    val player = source as? Player
    val name = player?.username ?: "CONSOLE"
    val id = player?.uniqueId ?: UUID(0, 0)
    val audience = object : Audience {
        override fun pointers() = Pointers.builder().withStatic(Identity.NAME, name).apply {
            if (player != null) withStatic(Identity.UUID, id)
        }.build()
        // Only sendMessage(Component) exists in both Adventure 4 and 5.
        override fun sendMessage(message: Component) = source.sendMessage(message)
    }
    val alias = invocation.alias()
    return PortalCommandActor(CommandAliasAudience(audience, alias), name, id, player == null) { permission ->
        allows(source, permission)
    }
}
/** A velocity.toml server as the shared backend matcher reads it: "host:port", or "[ipv6]:port". */
internal fun proxyBackend(name: String, address: java.net.InetSocketAddress): ProxyBackend {
    val host = address.hostString.let { if (':' in it) "[$it]" else it }
    return ProxyBackend(name, "$host:${address.port}")
}

internal class VelocityRuntime(
    private val proxy: ProxyServer,
    override val dataFolder: File,
    override val jarFile: File = File(VelocityPluginPortal::class.java.protectionDomain.codeSource.location.toURI()),
) : PortalRuntime() {
    override val platformLogger: Logger = Logger.getLogger("PluginPortal")
    override val description get() = PluginDescription("PluginPortal", proxy.pluginManager.getPlugin("pluginportal").get().description.version.orElse("unknown"), listOf("Flyte"))
    override val server get() = ServerDescription(
        "Velocity", proxy.version.version, "", proxy.configuration.isOnlineMode,
        // Velocity registers itself as a plugin; it is the platform, not something to manage.
        proxy.pluginManager.plugins.filter { it.description.id != "velocity" }.map { InstalledPlugin(it.description.name.orElse(it.description.id), PluginDescription(it.description.name.orElse(it.description.id), it.description.version.orElse("unknown"), it.description.authors), true) },
    )
    override val serverTypes = listOf(ServerType.VELOCITY)
    override val updateDirectory get() = File(dataFolder, "pending-updates")
    override val commandName = "ppv"
    override val listen get() = proxy.boundAddress.let { ListenAddress(it.hostString, it.port) }
    override val backends get() = proxy.allServers.map { proxyBackend(it.serverInfo.name, it.serverInfo.address) }
    override fun close() {
        super.close()
        if (!executor.isTerminated || !PortalApplication.network.isStopped) {
            logger.warning("Pending updates retained because plugin tasks did not stop. Apply them while the proxy is stopped.")
            return
        }
        gg.flyte.pluginportal.common.runtime.StagedUpdates.apply(updateDirectory, installDirectory, File(dataFolder, "backups"))
            .forEach { logger.warning(it) }
    }
}
