package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.SearchPlugins
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.types.ModrinthPlatformEntry
import gg.flyte.pluginportal.common.types.Platforms
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.currentMinecraftVersion
import gg.flyte.pluginportal.common.util.currentServerTypePreference
import gg.flyte.pluginportal.plugin.gallery.FakePortalApi
import gg.flyte.pluginportal.plugin.network.LiveTargetSource
import gg.flyte.pluginportal.plugin.network.ServerTargets
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.command.CommandSender
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.io.File
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Delayed
import java.util.concurrent.TimeUnit

/**
 * The fake API's thread reads this while TestServer is still starting the plugin, so it must not touch
 * TestServer (not even through a lambda, which compiles to a TestServer method) or it waits on class init.
 */
private object Catalog : () -> List<Plugin> {
    val plugins = CopyOnWriteArrayList<Plugin>()
    override fun invoke() = plugins.toList()
}

/** A worker task that waits at [barrier]; a class, not a lambda, for the same class-init reason as [Catalog]. */
private class Park(private val barrier: CyclicBarrier) : Runnable {
    override fun run() { runCatching { barrier.await(10, TimeUnit.SECONDS) } }
}

/** Records whether [executor] has a task ready to run; a class for the same reason as [Park]. */
private class QueueProbe(private val executor: java.util.concurrent.ScheduledThreadPoolExecutor) : Runnable {
    @Volatile var found = false
    override fun run() { found = executor.queue.any { (it as Delayed).getDelay(TimeUnit.MILLISECONDS) <= 0 } }
}

/**
 * One MockBukkit server with Plugin Portal enabled, shared by every Bukkit test class in this JVM.
 * Plugin Portal talks only to [api], an in-process stand-in for the hosted API.
 */
object TestServer {
    val fixtures: MutableList<Plugin> get() = Catalog.plugins
    val api = FakePortalApi(Catalog)
    val server: ServerMock
    val plugin: PluginPortal

    init {
        System.setProperty("bstats.relocatecheck", "false")
        System.setProperty("pluginportal.dev", "true")
        System.setProperty("pluginportal.apiUrl", api.url)
        server = MockBukkit.mock()
        plugin = MockBukkit.load(PluginPortal::class.java)
        awaitWorkers()
        drain(server.consoleSender)
    }

    /**
     * Returns once Plugin Portal's worker pool has no running or ready task. Commands answer from these
     * workers, so this replaces waiting for a reply. It parks every worker on a barrier; when all of them
     * reach it, every task queued before it has finished. It repeats while those tasks queued more work.
     */
    fun awaitWorkers() {
        val executor = PortalApplication.runtime.executor
        repeat(20) {
            val workers = executor.corePoolSize
            // The probe runs while every worker is still parked, so no worker can have taken new work yet.
            val queuedMore = QueueProbe(executor)
            val barrier = CyclicBarrier(workers + 1, queuedMore)
            repeat(workers) { executor.execute(Park(barrier)) }
            try {
                barrier.await(10, TimeUnit.SECONDS)
            } catch (timeout: java.util.concurrent.TimeoutException) {
                val busy = Thread.getAllStackTraces().filterKeys { it.name == "PluginPortal-worker" }
                    .map { (thread, stack) -> "${thread.name} ${thread.state}\n" + stack.take(25).joinToString("\n") { "    at $it" } }
                throw AssertionError("Plugin Portal workers stayed busy:\n" + busy.joinToString("\n\n"), timeout)
            }
            if (!queuedMore.found) return
        }
        error("Plugin Portal workers never went idle")
    }

    /** Puts every piece of global state a test can change back to a fresh, unlinked, keyless server. */
    fun reset() {
        awaitWorkers()
        System.setProperty("pluginportal.apiUrl", api.url)
        fixtures.clear()
        api.validKey = ""
        api.tamperDownloads = false
        api.searchDown = false
        SearchPlugins.clear()
        ServerTargets.targets = LiveTargetSource
        LocalPluginCache.removeIf { it.name != plugin.name }
        LocalPluginCache.save()
        PortalApplication.runtime.config.set("UpdateAll.Exclude", emptyList<String>())
        PortalApplication.runtime.saveConfig()
        Config.clearAuthenticationKey()
        PortalApplication.refreshEntitlement()
        listOf(installDirectory, updateDirectory).forEach { directory ->
            directory.listFiles { file -> file.extension == "jar" }?.forEach(File::delete)
        }
        api.requests.clear()
        drain(server.consoleSender)
    }

    val installDirectory: File get() = PortalApplication.runtime.installDirectory
    val updateDirectory: File get() = PortalApplication.runtime.updateDirectory

    private val plain = PlainTextComponentSerializer.plainText()

    fun drain(sender: CommandSender): List<Component> {
        val messages = mutableListOf<Component>()
        while (true) messages += next(sender) ?: break
        return messages
    }

    private fun next(sender: CommandSender): Component? = when (sender) {
        is PlayerMock -> sender.nextComponentMessage()
        else -> server.consoleSender.nextComponentMessage()
    }

    /** Runs [command] as the console and returns every chat component it sent once its work finished. */
    fun console(command: String): List<Component> {
        drain(server.consoleSender)
        server.dispatchCommand(server.consoleSender, command)
        awaitWorkers()
        return drain(server.consoleSender)
    }

    fun text(components: List<Component>): String = components.joinToString("\n", transform = plain::serialize)

    fun clicks(component: Component): List<String> =
        listOfNotNull(component.clickEvent()?.value()) + component.children().flatMap(::clicks)

    // ---- marketplace fixtures ----

    /**
     * Minecraft versions that leave this server out, as the API decides: its line falls between a newer and an older
     * listed line. A list only older than the server would count as "likely" and be picked.
     */
    val otherMinecraft = listOf("26.9", "1.8.8")

    fun version(
        plugin: String,
        number: String,
        channel: String = "release",
        types: List<ServerType> = currentServerTypePreference(),
        minecraft: List<String> = listOfNotNull(currentMinecraftVersion()),
        released: Long = 1_760_000_000_000,
    ) = Version(number, Date(released), channel, "${api.url}/files/$plugin/$number.jar", null, minecraft, types.toTypedArray(), null)

    /** A Modrinth-only catalog plugin; [versions] are newest first. */
    fun catalog(name: String, vararg versions: Version, id: String = name.lowercase()) = Plugin(
        id, name, 0,
        Platforms(ModrinthPlatformEntry("m-$id", MarketplacePlatform.MODRINTH, id, "fixture", null, null, 0, null, versions.toList(), 0, Date(0)), null, null, null),
        Date(0), Date(0),
    ).also { fixtures += it }
}
