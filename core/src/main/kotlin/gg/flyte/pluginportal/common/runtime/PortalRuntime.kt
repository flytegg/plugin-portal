package gg.flyte.pluginportal.common.runtime

import gg.flyte.pluginportal.common.logging.PortalLogging
import gg.flyte.pluginportal.common.types.enums.ServerType
import java.io.File
import java.util.logging.Logger

data class PluginDescription(val name: String, val version: String, val authors: List<String> = emptyList())
data class InstalledPlugin(val name: String, val description: PluginDescription, val isEnabled: Boolean)
data class ServerDescription(
    val name: String,
    val version: String,
    val minecraftVersion: String,
    val onlineMode: Boolean,
    val plugins: List<InstalledPlugin>,
)
/** A bind address. An empty host means every interface. */
data class ListenAddress(val host: String, val port: Int)
/** A server registered in velocity.toml; [address] is "host:port", or "[ipv6]:port". */
data class ProxyBackend(val name: String, val address: String)

/** Platform APIs never cross this boundary into shared services. */
abstract class PortalRuntime : AutoCloseable {
    abstract val dataFolder: File
    /** The platform's own logger. Log through [logger], which also keeps warnings for `/pp dump`. */
    protected abstract val platformLogger: Logger
    val logger: Logger by lazy { PortalLogging(platformLogger) }
    abstract val description: PluginDescription
    abstract val server: ServerDescription
    abstract val serverTypes: List<ServerType>
    abstract val jarFile: File
    open val installDirectory: File get() = dataFolder.parentFile
    abstract val updateDirectory: File
    open val commandName: String = "pp"
    /** This server's own bind address, when the platform reports one. */
    open val listen: ListenAddress? get() = null
    /** Servers this proxy forwards to; empty on Bukkit. */
    open val backends: List<ProxyBackend> get() = emptyList()
    /** When Plugin Portal started. The server had read every plugin JAR it loads at this start by then. */
    val startedAt: Long = System.currentTimeMillis()
    /** Whether the whole server is stopping. False when only Plugin Portal stops, as a plugin manager can do, or when the server can't tell. */
    open val serverStopping: Boolean get() = true

    val inventory by lazy { PluginInventory(this) }

    val executor = LoggedScheduledExecutor(4, "PluginPortal-worker") { logger }.apply {
        removeOnCancelPolicy = true
        // Delayed chat follow-ups, such as remote results, must not hold up a shutdown.
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }

    val config: YamlConfiguration by lazy { YamlConfiguration.loadConfiguration(File(dataFolder, "config.yml")) }
    fun saveDefaultConfig() { saveResource("config.yml", false) }
    fun saveConfig() = config.save(File(dataFolder, "config.yml"))
    fun reloadConfig() = config.loadFromString(File(dataFolder, "config.yml").readText())
    fun saveResource(name: String, replace: Boolean) {
        val destination = File(dataFolder, name)
        if (destination.exists() && !replace) return
        destination.parentFile.mkdirs()
        requireNotNull(PortalRuntime::class.java.classLoader.getResourceAsStream(name)) { "Missing resource $name" }
            .use { input -> destination.outputStream().use(input::copyTo) }
    }

    override fun close() {
        executor.shutdown()
        if (!executor.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)) executor.shutdownNow()
    }
}
