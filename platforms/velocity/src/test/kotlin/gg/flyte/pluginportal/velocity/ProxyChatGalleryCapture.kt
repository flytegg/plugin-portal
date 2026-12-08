package gg.flyte.pluginportal.velocity

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.velocitypowered.api.command.CommandManager
import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.plugin.PluginContainer
import com.velocitypowered.api.plugin.PluginDescription
import com.velocitypowered.api.plugin.PluginManager
import com.velocitypowered.api.proxy.ConsoleCommandSource
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.proxy.config.ProxyConfig
import com.velocitypowered.api.util.ProxyVersion
import gg.flyte.pluginportal.common.types.ModrinthPlatformEntry
import gg.flyte.pluginportal.common.types.Platforms
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.plugin.PortalApplication
import gg.flyte.pluginportal.plugin.gallery.FakePortalApi
import gg.flyte.pluginportal.plugin.gallery.GalleryNetwork
import gg.flyte.pluginportal.plugin.network.LiveTargetSource
import gg.flyte.pluginportal.plugin.network.NetworkClient
import gg.flyte.pluginportal.plugin.network.ServerTargets
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.util.Date
import java.util.Optional
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

/**
 * Starts Plugin Portal through [VelocityPortal] on a stubbed proxy, runs real `ppv` commands as a player and
 * as the console, and writes each chat component to build/chat-gallery/<scenario>.json for
 * scripts/render-chat.py. Run with `./gradlew :platforms:velocity:chatGallery`; the normal test task skips it.
 */
@Tag("chat-gallery")
class ProxyChatGalleryCapture {
    private val out = File(System.getProperty("chatGallery.out") ?: "build/chat-gallery")
    private val gson = GsonComponentSerializer.gson()
    private val index = JsonArray()
    private val released = Date(1_760_000_000_000)
    private val api: FakePortalApi = FakePortalApi(::fixtures)
    private var ppv: SimpleCommand? = null
    private val playerInbox = LinkedBlockingQueue<Component>()
    private val consoleInbox = LinkedBlockingQueue<Component>()
    private val logs = LinkedBlockingQueue<Component>()

    private inline fun <reified T> stub(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            answer(method.name, args ?: emptyArray())
        } as T

    private fun version(number: String, name: String, types: List<ServerType>) =
        Version(number, released, "release", "${api.url}/files/$name/$number.jar", null, emptyList(), types.toTypedArray(), null)

    private fun plugin(id: String, name: String, author: String, summary: String, downloads: Int, number: String, types: List<ServerType>) =
        Plugin(id, name, downloads, Platforms(ModrinthPlatformEntry("m-$id", MarketplacePlatform.MODRINTH, id, author, summary,
            "${api.url}/icons/$id.png", downloads, released, listOf(version(number, name, types)), downloads / 200, released), null, null, null),
            released, released)

    private fun fixtures(): List<Plugin> = listOf(
        plugin("luckperms", "LuckPerms", "Luck", "A permissions plugin for Minecraft servers.", 3_412_908, "5.4.150",
            listOf(ServerType.VELOCITY, ServerType.PAPER)),
        plugin("velocitab", "Velocitab", "William278", "A tab list plugin for Velocity proxies.", 95_310, "1.7.3", listOf(ServerType.VELOCITY)),
        plugin("viaversion", "ViaVersion", "ViaVersion", "Allow newer clients to join older servers.", 2_901_337, "5.2.1",
            listOf(ServerType.VELOCITY, ServerType.PAPER)),
        plugin("worldedit", "WorldEdit", "EngineHub", "In-game map editor.", 4_120_998, "7.3.9", listOf(ServerType.PAPER)),
    )

    // ---- a Velocity proxy, stubbed with java.lang.reflect.Proxy ----

    private fun proxyServer(): ProxyServer {
        val description = stub<PluginDescription> { name, _ ->
            when (name) {
                "getId" -> "pluginportal"; "getName" -> Optional.of("PluginPortal"); "getVersion" -> Optional.of("4.0.0-beta.2")
                "getAuthors" -> listOf("Flyte"); else -> Optional.empty<Any>()
            }
        }
        val container = stub<PluginContainer> { name, _ -> if (name == "getDescription") description else Optional.empty<Any>() }
        val plugins = stub<PluginManager> { name, _ ->
            when (name) { "getPlugin" -> Optional.of(container); "getPlugins" -> listOf(container); else -> null }
        }
        val commands = stub<CommandManager> { name, args ->
            when (name) {
                "metaBuilder" -> builder()
                "register" -> { ppv = args[1] as SimpleCommand; null }
                else -> null
            }
        }
        val config = stub<ProxyConfig> { name, _ -> if (name == "isOnlineMode") true else null }
        return stub { name, _ ->
            when (name) {
                "getCommandManager" -> commands
                "getPluginManager" -> plugins
                "getVersion" -> ProxyVersion("Velocity", "Velocity Contributors", "3.4.0-SNAPSHOT")
                "getConfiguration" -> config
                "getBoundAddress" -> InetSocketAddress("0.0.0.0", 25577)
                "getAllServers" -> emptyList<Any>()
                else -> null
            }
        }
    }

    private fun builder(): com.velocitypowered.api.command.CommandMeta.Builder {
        lateinit var self: com.velocitypowered.api.command.CommandMeta.Builder
        self = stub { name, _ -> if (name == "build") stub<com.velocitypowered.api.command.CommandMeta> { _, _ -> null } else self }
        return self
    }

    private val player: Player = stub { name, args ->
        when (name) {
            "sendMessage" -> { playerInbox += args[0] as Component; null }
            "hasPermission" -> true
            "getUsername" -> "Steve"
            "getUniqueId" -> UUID(1, 2)
            else -> null
        }
    }

    private val console: ConsoleCommandSource = stub { name, args ->
        when (name) { "sendMessage" -> { consoleInbox += args[0] as Component; null }; "hasPermission" -> true; else -> null }
    }

    private fun invocation(source: CommandSource, line: String) = stub<SimpleCommand.Invocation> { name, _ ->
        when (name) {
            "source" -> source
            "arguments" -> line.split(' ').filter(String::isNotEmpty).toTypedArray()
            "alias" -> "ppv"
            else -> null
        }
    }

    // ---- capture ----

    private fun collect(inbox: LinkedBlockingQueue<Component>, idleMillis: Long = 900, firstMillis: Long = 8_000): List<Component> {
        val messages = mutableListOf<Component>()
        while (true) messages += inbox.poll(if (messages.isEmpty()) firstMillis else idleMillis, TimeUnit.MILLISECONDS) ?: break
        return messages
    }

    private fun record(id: String, title: String, command: String, console: Boolean, messages: List<Component>) {
        File(out, "$id.json").writeText(JsonObject().apply {
            addProperty("id", id); addProperty("title", title); addProperty("command", command)
            addProperty("sender", if (console) "console" else "player")
            if (messages.isEmpty()) addProperty("note", "The command sent no chat message.")
            add("messages", JsonArray().also { array -> messages.forEach { array.add(JsonParser.parseString(gson.serialize(it))) } })
        }.toString())
        index.add(JsonObject().apply {
            addProperty("id", id); addProperty("title", title); addProperty("command", command)
            addProperty("sender", if (console) "console" else "player"); addProperty("messages", messages.size)
        })
        println("CHAT-GALLERY $id: ${messages.size} message(s)")
    }

    private fun run(id: String, title: String, line: String, console: Boolean = false, idleMillis: Long = 900) {
        val inbox = if (console) consoleInbox else playerInbox
        inbox.clear()
        ppv!!.execute(invocation(if (console) this.console else player, line))
        record(id, title, "/ppv $line", console, collect(inbox, idleMillis))
    }

    /** Log records as the proxy console prints them: `[PluginPortal] message`, warnings in yellow. */
    private val logHandler = object : Handler() {
        override fun publish(record: LogRecord) {
            val color = when {
                record.level.intValue() >= Level.SEVERE.intValue() -> net.kyori.adventure.text.format.NamedTextColor.RED
                record.level.intValue() >= Level.WARNING.intValue() -> net.kyori.adventure.text.format.NamedTextColor.YELLOW
                else -> null
            }
            logs += Component.text("[PluginPortal] ${record.message}", color)
        }
        override fun flush() = Unit
        override fun close() = Unit
    }

    private fun link() {
        val identity = JsonObject().apply {
            addProperty("credential", "ppn_" + "g".repeat(43))
            addProperty("nodeId", network.ids.getValue("proxy"))
            addProperty("networkId", "0b9e7d52-3c1a-4f6e-8d2b-7a5c9e1f3b68")
            addProperty("role", "controller")
            addProperty("networkName", "Skyline Network")
            addProperty("ownerName", "Steve")
        }
        api.identity = identity
        api.networkState = network.state()
        File(PortalApplication.runtime.dataFolder, "network-node.json").writeText(identity.toString())
        PortalApplication.network.close()
        val client = NetworkClient(PortalApplication.runtime).also { it.start() }
        PortalApplication::class.java.getDeclaredField("network").apply { isAccessible = true }.set(null, client)
        val deadline = System.currentTimeMillis() + 10_000
        while (client.status != "Connected" && System.currentTimeMillis() < deadline) Thread.sleep(100)
    }

    private val network = GalleryNetwork()

    @Test
    fun `capture proxy chat gallery`() {
        out.mkdirs()
        out.listFiles { file -> file.extension == "json" }?.forEach(File::delete)
        System.setProperty("pluginportal.dev", "true")
        System.setProperty("pluginportal.apiUrl", api.url)
        val logger = Logger.getLogger("PluginPortal").apply { addHandler(logHandler) }
        val data = File("plugins/pluginportal").apply { mkdirs() }
        // VelocityPortal.enable() without the bootstrap's JAR: tests run from a classes directory.
        val proxy = proxyServer()
        val jar = File("PluginPortal.jar").apply { java.util.jar.JarOutputStream(outputStream()).close() }
        try {
            PortalApplication.start(VelocityRuntime(proxy, data, jar))
            registerPpv(proxy.commandManager, Any())
            Thread.sleep(2_000) // startup checks answer from the fake API
            record("startup", "Proxy console at startup", "(proxy starts)", true, generateSequence { logs.poll() }.toList())

            run("help", "Help overview", "help")
            run("help-page-2", "Help page 2", "help 2")
            run("help-page-3", "Help page 3", "help 3")
            run("console-help", "Console: help overview", "help", console = true)
            run("list-empty", "List on a fresh proxy", "list")
            run("search", "Search", "search Velo")
            run("install", "Install on the proxy", "install Velocitab")
            run("install-wrong-platform", "Install refused: no build for Velocity", "install WorldEdit")
            run("install-not-found", "Install a plugin that does not exist", "install Zyxwvut")
            run("list", "List installed plugins", "list")
            run("console-list", "Console: installed plugins", "list", console = true)
            run("uninstall", "Uninstall from the proxy", "uninstall Velocitab")
            run("unknown-subcommand", "Unknown subcommand", "frobnicate")
            run("link-not-linked", "Link from a player when not linked", "link")
            run("servers-not-linked", "Servers when not linked", "servers")
            run("history-not-linked", "History when not linked", "history")
            run("control-player", "control from a player", "control enable")
            run("console-control", "Console: control status", "control", console = true)

            link()
            ServerTargets.targets = network
            network.use()
            run("link-status", "Link status when linked", "link")
            run("console-link-status", "Console: link status", "link", console = true)
            run("servers", "Linked servers", "servers")
            run("console-servers", "Console: linked servers", "servers", console = true)
            run("network-install", "Install on several servers: mixed results", "install LuckPerms --servers lobby,survival,creative")
            run("console-network-install", "Console: update on several servers", "update LuckPerms --servers lobby,survival,creative", console = true)
            run("network-target-unknown", "Target a server that does not exist", "install LuckPerms --servers skyblock")
            run("network-install-no-exact-name", "Install on servers: no plugin has that exact name", "install World --servers lobby")
            run("history", "Recent network operations", "history")
            network.answer = false
            run("refresh-waiting", "Refresh: results still waiting", "refresh --servers lobby", idleMillis = 3_000)
            run("network-list", "Network overview", "list --servers all")
        } finally {
            File(out, "index.json").writeText(JsonObject().apply { add("scenarios", index) }.toString())
            ServerTargets.targets = LiveTargetSource
            logger.removeHandler(logHandler)
            runCatching { PortalApplication.stop() }
            api.close()
            listOf("pluginportal.dev", "pluginportal.apiUrl").forEach(System::clearProperty)
        }
    }
}
