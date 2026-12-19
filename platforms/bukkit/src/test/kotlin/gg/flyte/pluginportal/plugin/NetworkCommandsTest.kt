package gg.flyte.pluginportal.plugin

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.common.runtime.ProxyBackend
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.plugin.TestServer.clicks
import gg.flyte.pluginportal.plugin.TestServer.console
import gg.flyte.pluginportal.plugin.TestServer.server
import gg.flyte.pluginportal.plugin.TestServer.text
import gg.flyte.pluginportal.plugin.network.ResultWatch
import gg.flyte.pluginportal.plugin.network.ServerTargets
import gg.flyte.pluginportal.plugin.network.TargetSource
import net.kyori.adventure.audience.Audience
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

/** Proxy commands through the real command tree, against a fake network: a controller and three linked servers. */
class NetworkCommandsTest {
    private val proxy = "00000000-0000-4000-8000-000000000001"
    private val lobby = "00000000-0000-4000-8000-000000000002"
    private val survival = "00000000-0000-4000-8000-000000000003"
    private val creative = "00000000-0000-4000-8000-000000000004"

    private fun plugin(name: String, version: String, latest: String? = null, state: String = "running") =
        """{"name":"$name","version":"$version","state":"$state","platform":"MODRINTH","id":"${name.lowercase()}"${latest?.let { ""","latestVersion":"$it"""" } ?: ""}}"""
    private fun node(id: String, name: String, writes: Boolean, vararg plugins: String, restart: Boolean = false) =
        """{"id":"$id","name":"$name","platform":"bukkit","role":"node","online":true,"revoked":false,
           "inventory":{"remoteControl":$writes,"restartRequired":$restart,"plugins":[${plugins.joinToString(",")}]}}"""

    @Volatile private var state = JsonObject()
    private val submitted = mutableListOf<JsonObject>()

    private val network = object : TargetSource {
        override val nodeId = proxy
        override val role = "controller"
        override val commandName = "ppv"
        override fun state() = synchronized(this@NetworkCommandsTest) { state.deepCopy() }
        override fun cachedState() = state()
        override val backends = emptyList<ProxyBackend>()
        override fun submit(targets: List<String>, action: JsonObject): JsonObject = synchronized(this@NetworkCommandsTest) {
            val operation = JsonObject().apply {
                addProperty("id", UUID.randomUUID().toString())
                add("targets", JsonArray().apply { targets.forEach(::add) })
                add("action", action)
                add("results", JsonObject().apply { targets.forEach { add(it, JsonObject().apply { addProperty("status", "pending") }) } })
            }
            state.getAsJsonArray("operations").add(operation)
            submitted += operation
            operation.deepCopy()
        }
    }

    /** Sets one target's result, as the relay does when a node answers. */
    private fun answer(target: String, status: String) = synchronized(this) {
        state.getAsJsonArray("operations").last().asJsonObject.getAsJsonObject("results")
            .add(target, JsonObject().apply { addProperty("status", status) })
    }

    @BeforeEach fun link() {
        TestServer.reset()
        state = JsonParser.parseString("""{"nodes":[
            ${node(proxy, "proxy", false, plugin("PluginPortal", "4.0.0"))},
            ${node(lobby, "lobby", true, plugin("LuckPerms", "5.4.150", latest = "5.5.0"), plugin("ViaVersion", "5.2.1"))},
            ${node(survival, "survival", true, plugin("LuckPerms", "5.4.150"), plugin("ViaVersion", "5.0.0", state = "staged-update"), restart = true)},
            ${node(creative, "creative", false, plugin("LuckPerms", "5.4.150"))}],
            "operations":[]}""").asJsonObject
        ServerTargets.targets = network
        // Every result watch ends within its test, so none reaches another test's console.
        ResultWatch.delaysMillis = listOf(20L, 20L, 20L)
    }

    @AfterEach fun restore() {
        Thread.sleep(300)
        ResultWatch.delaysMillis = listOf(2_000L, 3_000L, 5_000L, 10_000L, 15_000L, 25_000L)
        TestServer.reset()
    }

    private fun targets(operation: JsonObject) = operation.getAsJsonArray("targets").map { it.asString }.toSet()

    /** Console messages until one contains [expected], for results that arrive after the command finished. */
    private fun awaitConsole(expected: String): String {
        val seen = StringBuilder()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            TestServer.drain(server.consoleSender).forEach { seen.append(text(listOf(it))).append('\n') }
            if (expected in seen) return seen.toString()
            Thread.sleep(20)
        }
        return seen.toString()
    }

    @Test
    fun `--servers all updates every server that has the plugin and allows changes`() {
        val reply = text(console("pp update LuckPerms --servers all"))
        val operation = submitted.single()
        assertEquals(setOf(lobby, survival), targets(operation), reply)
        assertEquals("update", operation.getAsJsonObject("action").get("kind").asString)
        // creative has LuckPerms but its console has not allowed plugin changes; the proxy does not have it.
        assertTrue("creative" in reply, reply)
    }

    @Test
    fun `refresh --servers all reaches every linked server and all must be typed alone`() {
        console("pp refresh --servers all")
        assertEquals(setOf(proxy, lobby, survival, creative), targets(submitted.single()))
        val mixed = text(console("pp refresh --servers lobby,all"))
        assertTrue("all" in mixed, mixed)
        assertEquals(1, submitted.size, "a mixed selection must not send an operation")
    }

    @Test
    fun `the hidden --server flag and one name in --servers both still target one server`() {
        console("pp update LuckPerms --server lobby")
        console("pp update LuckPerms --servers lobby")
        assertEquals(listOf(setOf(lobby), setOf(lobby)), submitted.map(::targets))
    }

    @Test
    fun `a remote install finds a plugin by name that the server running the command cannot load`() {
        // A search for this server's type leaves Velocitab out; each target resolves its own build.
        TestServer.catalog("Velocitab", TestServer.version("Velocitab", "1.7.3", types = listOf(ServerType.VELOCITY)))
        val reply = text(console("pp install Velocitab --servers lobby"))
        assertEquals(listOf("velocitab"), submitted.map { it.getAsJsonObject("action").get("id").asString }, reply)
    }

    @Test
    fun `without a plugin of that exact name a remote install names what it found, not several matches`() {
        TestServer.catalog("Velocitab", TestServer.version("Velocitab", "1.7.3", types = listOf(ServerType.VELOCITY)))
        val reply = text(console("pp install Velocit --servers lobby"))
        assertTrue("Velocitab" in reply && "More than one" !in reply, reply)
        assertTrue(submitted.isEmpty(), reply)
    }

    @Test
    fun `two plugins with the same exact name are more than one match`() {
        TestServer.catalog("Chunky", TestServer.version("Chunky", "1.4.40"), id = "chunkyone")
        TestServer.catalog("Chunky", TestServer.version("Chunky", "1.4.10"), id = "chunkytwo")
        val reply = text(console("pp install Chunky --servers lobby"))
        assertTrue("More than one" in reply, reply)
        assertTrue(submitted.isEmpty(), reply)
    }

    @Test
    fun `name completion offers what the targets can load once the command targets them`() {
        TestServer.catalog("Velocitab", TestServer.version("Velocitab", "1.7.3", types = listOf(ServerType.VELOCITY)))
        val actor = PortalCommandActor(Audience.empty(), "CONSOLE", UUID(0, 0), true) { true }
        fun complete(input: String): List<String> {
            ServerTargets.complete(actor, input)
            TestServer.awaitWorkers() // the first call starts the search
            return ServerTargets.complete(actor, input)
        }
        assertEquals(listOf("Velocitab"), complete("pp install --servers lobby Veloc"))
        assertEquals(emptyList<String>(), complete("pp install Veloc"), "a local install offers only what this server can load")
    }

    @Test
    fun `a remote install takes a Plugin Portal project ID without --byId`() {
        TestServer.catalog("Chunky", TestServer.version("Chunky", "1.4.40"), id = "2VRe5PGysND9")
        val reply = text(console("pp install prj_2VRe5PGysND9 --servers lobby"))
        assertEquals("2VRe5PGysND9", submitted.single().getAsJsonObject("action").get("id").asString, reply)
    }

    @Test
    fun `a remote update carries --ignoreServerType`() {
        console("pp update LuckPerms --ignoreServerType --servers lobby")
        assertTrue(submitted.single().getAsJsonObject("action").get("ignoreServerType").asBoolean)
        console("pp update LuckPerms --servers lobby")
        assertFalse(submitted.last().getAsJsonObject("action").has("ignoreServerType"))
    }

    @Test
    fun `results arrive in chat once every target has answered`() {
        ResultWatch.delaysMillis = List(40) { 50L }
        console("pp update LuckPerms --servers lobby,survival")
        answer(lobby, "staged")
        Thread.sleep(200)
        assertFalse("staged" in awaitConsoleQuietly(), "nothing is sent while survival is still pending")
        answer(survival, "failed")
        val results = awaitConsole("failed")
        assertTrue("lobby" in results && "staged" in results && "survival" in results && "failed" in results, results)
    }

    private fun awaitConsoleQuietly() = TestServer.drain(server.consoleSender).joinToString("\n") { text(listOf(it)) }

    @Test
    fun `after the last wait the sender is told once where to find the results`() {
        console("pp refresh --servers lobby")
        val id = submitted.single().get("id").asString
        val waiting = awaitConsole("/pp history")
        assertTrue("lobby" in waiting && "/pp history $id" in waiting, waiting)
        Thread.sleep(200)
        assertFalse("history" in awaitConsoleQuietly(), "the waiting notice is sent once")
    }

    @Test
    fun `list over several servers shows one row per plugin with the update for the servers that have it`() {
        val table = text(console("pp list --servers all"))
        assertTrue("Plugins on 4 servers" in table, table)
        assertEquals(1, table.lines().count { it.startsWith("LuckPerms ") }, table)
        assertTrue(table.lines().first { it.startsWith("ViaVersion") }.let { "5.2.1" in it && "5.0.0 (restart)" in it }, table)

        val player = server.addPlayer().apply { isOp = true }
        server.dispatchCommand(player, "pp list --servers all")
        TestServer.awaitWorkers()
        val chat = generateSequence { player.nextComponentMessage() }.toList()
        val clicks = chat.flatMap(::clicks)
        assertTrue("/pp update LuckPerms --servers lobby" in clicks, clicks.toString())
        assertTrue("out of sync" in text(chat), text(chat))
    }

    @Test
    fun `servers marks the ones waiting for a restart`() {
        val lines = text(console("pp servers")).lines()
        val survivalLine = lines.indexOfFirst { it.startsWith("survival") }
        assertTrue("Restart needed" in lines[survivalLine], lines.toString())
        assertTrue("ViaVersion" in lines[survivalLine + 1], lines.toString())
        assertFalse(lines.first { it.startsWith("lobby") }.contains("Restart"), lines.toString())
    }
}
