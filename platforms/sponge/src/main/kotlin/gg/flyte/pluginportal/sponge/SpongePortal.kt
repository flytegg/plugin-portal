package gg.flyte.pluginportal.sponge

import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.commands.lamp.CommandAliasAudience
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.common.runtime.*
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.SPONGE_DESCRIPTOR
import gg.flyte.pluginportal.common.util.getPluginDescriptors
import gg.flyte.pluginportal.plugin.PortalApplication
import gg.flyte.pluginportal.plugin.network.ServerTargets
import net.kyori.adventure.text.Component
import org.spongepowered.api.Platform
import org.spongepowered.api.Sponge
import org.spongepowered.api.command.Command
import org.spongepowered.api.command.CommandCause
import org.spongepowered.api.command.CommandCompletion
import org.spongepowered.api.command.CommandResult
import org.spongepowered.api.command.parameter.ArgumentReader
import org.spongepowered.api.entity.living.player.server.ServerPlayer
import org.spongepowered.api.event.lifecycle.RegisterCommandEvent
import org.spongepowered.plugin.PluginContainer
import java.io.File
import java.util.Optional
import java.util.UUID
import java.util.jar.JarFile
import java.util.logging.Logger

/**
 * Plugin Portal on SpongeVanilla, SpongeForge and SpongeNeo. It manages Sponge plugins only: the plain-Java
 * main class [SpongePluginPortal] runs the self-update bootstrap first and only then loads this class by name.
 */
class SpongePortal(
    private val container: PluginContainer,
    private val dataDirectory: File,
    private val jarFile: File?,
    /** Pending updates existed before the bootstrap ran: the last run ended without a clean shutdown. */
    private val hadPending: Boolean,
) : SpongeEntry {
    override fun registerCommands(registerCommandEvent: Any) {
        @Suppress("UNCHECKED_CAST")
        (registerCommandEvent as RegisterCommandEvent<Command.Raw>).register(container, PpCommand, "pp", "pluginportal", "ppm")
    }

    override fun enable() {
        val runtime = SpongeRuntime(container, dataDirectory, requireNotNull(jarFile) { "Plugin Portal's JAR is not in the mods folder" })
        if (hadPending && runtime.updateDirectory.listFiles { f -> f.extension == "jar" }.orEmpty().isNotEmpty()) {
            StagedUpdates.apply(runtime.updateDirectory, runtime.installDirectory, File(runtime.dataFolder, "backups"), runtime.serverTypes)
                .forEach { runtime.logger.warning(it) }
            runtime.logger.warning("Applied updates left from the last run. Restart the server again to load them.")
        }
        PortalApplication.start(runtime)
        runtime.logger.info("Plugin Portal on Sponge is experimental. Report problems at https://github.com/flytegg/plugin-portal/issues.")
        runtime.mods.takeIf { it > 0 }?.let { count ->
            runtime.logger.info("Plugin Portal manages Sponge plugins only. $count ${if (count == 1) "mod" else "mods"} in the mods folder ${if (count == 1) "is" else "are"} not managed.")
        }
    }

    override fun disable() = PortalApplication.stop()
}

/** `pp <args>` runs the shared command tree as the console or the player who typed it. */
private object PpCommand : Command.Raw {
    override fun process(cause: CommandCause, arguments: ArgumentReader.Mutable): CommandResult {
        PluginPortalBase.lamp.dispatch(actor(cause), "pp " + arguments.remaining())
        return CommandResult.success()
    }

    override fun complete(cause: CommandCause, arguments: ArgumentReader.Mutable): List<CommandCompletion> =
        ServerTargets.complete(actor(cause), "pp " + arguments.remaining()).map(CommandCompletion::of)

    override fun canExecute(cause: CommandCause) = allows(cause, "pluginportal.view")
    override fun shortDescription(cause: CommandCause): Optional<Component> = Optional.of(Component.text("Manage plugins on this server"))
    override fun extendedDescription(cause: CommandCause): Optional<Component> = Optional.empty()
    override fun usage(cause: CommandCause): Component = Component.text("/pp help")
}

private fun allows(cause: CommandCause, permission: String) =
    cause.subject() !is ServerPlayer || cause.hasPermission(permission) || cause.hasPermission("pluginportal.admin")

private fun actor(cause: CommandCause): PortalCommandActor {
    val player = cause.subject() as? ServerPlayer
    return PortalCommandActor(
        CommandAliasAudience(cause.audience(), "pp"), player?.name() ?: "CONSOLE",
        player?.uniqueId() ?: UUID(0, 0), player == null,
    ) { permission -> allows(cause, permission) }
}

private val MOD_DESCRIPTORS = listOf("META-INF/neoforge.mods.toml", "META-INF/mods.toml", "fabric.mod.json")

internal class SpongeRuntime(
    private val container: PluginContainer,
    override val dataFolder: File,
    override val jarFile: File,
) : PortalRuntime() {
    override val platformLogger: Logger = Logger.getLogger("PluginPortal")
    override val description get() = PluginDescription("PluginPortal", container.metadata().version().toString(), listOf("Flyte"))
    override val installDirectory: File = Sponge.game().gameDirectory().resolve("mods").toFile()
    override val updateDirectory get() = File(dataFolder, "pending-updates")
    override val serverTypes = listOf(ServerType.SPONGE)

    /** Sponge plugins in the mods folder by id. Sponge loads them only at startup, so this never changes while running. */
    private val pluginIds: Set<String> by lazy {
        installDirectory.listFiles { f -> f.isFile && f.extension == "jar" }.orEmpty()
            .mapNotNull { it.getPluginDescriptors()[SPONGE_DESCRIPTOR]?.get("id")?.toString() }.toSet()
    }

    /**
     * Forge and NeoForge mods in the mods folder on SpongeForge and SpongeNeo: JARs that declare a mod and no
     * Sponge plugin. Sponge's own launcher JAR and plain libraries declare neither.
     */
    val mods: Int by lazy {
        installDirectory.listFiles { f -> f.isFile && f.extension == "jar" }.orEmpty().count { file ->
            runCatching {
                JarFile(file).use { jar -> jar.getJarEntry(SPONGE_DESCRIPTOR) == null && MOD_DESCRIPTORS.any { jar.getJarEntry(it) != null } }
            }.getOrDefault(false)
        }
    }

    override val server: ServerDescription by lazy {
        val platform = Sponge.platform()
        val implementation = platform.container(Platform.Component.IMPLEMENTATION).metadata()
        ServerDescription(
            implementation.name().orElse(implementation.id()), implementation.version().toString(),
            platform.minecraftVersion().name(), Sponge.server().isOnlineModeEnabled,
            Sponge.pluginManager().plugins().filter { it.metadata().id() in pluginIds }.map {
                val metadata = it.metadata()
                val name = metadata.name().orElse(metadata.id())
                InstalledPlugin(name, PluginDescription(name, metadata.version().toString(), metadata.contributors().map { c -> c.name() }), true)
            },
        )
    }

    override fun close() {
        super.close()
        if (!executor.isTerminated || !PortalApplication.network.isStopped) {
            logger.warning("Pending updates retained because plugin tasks did not stop. Apply them while the server is stopped.")
            return
        }
        StagedUpdates.apply(updateDirectory, installDirectory, File(dataFolder, "backups"), serverTypes).forEach { logger.warning(it) }
    }
}
