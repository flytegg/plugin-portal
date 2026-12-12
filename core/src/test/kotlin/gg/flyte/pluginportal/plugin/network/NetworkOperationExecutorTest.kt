package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.runtime.PluginDescription
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import gg.flyte.pluginportal.common.runtime.ServerDescription
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.PluginActionResponse
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.logging.Logger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Drives the executor with operations as the relay delivers them. Inventory operations run injected
 * work, so these tests can observe what was persisted while the work ran; writes are refused before
 * any plugin action, which the result and the untouched journal show.
 */
class NetworkOperationExecutorTest {
    @TempDir lateinit var root: File
    private val self = "00000000-0000-4000-8000-000000000001"
    private val other = "00000000-0000-4000-8000-000000000002"
    private val results = mutableListOf<Pair<String, JsonObject>>()
    private var inventoryRuns = 0
    private var journalDuringRun: JsonObject? = null
    private lateinit var runtime: PortalRuntime
    private lateinit var store: NetworkStateStore

    private fun runtime() = object : PortalRuntime() {
        override val dataFolder = File(root, "plugins/pluginportal")
        override val platformLogger: Logger = Logger.getAnonymousLogger()
        override val description = PluginDescription("PluginPortal", "4")
        override val jarFile = File(root, "plugins/PluginPortal.jar")
        override val serverTypes = listOf(ServerType.PAPER)
        override val updateDirectory = File(root, "plugins/update")
        override val server = ServerDescription("Test", "1", "1", true, emptyList())
    }

    @BeforeEach fun setUp() {
        runtime = runtime()
        Config.init(runtime)
        store = NetworkStateStore(runtime.dataFolder)
    }

    @AfterEach fun tearDown() {
        LocalPluginCache.clear()
        runtime.close()
    }

    private fun executor(nodeId: String? = self, now: () -> Long = System::currentTimeMillis, runAction: ((String, JsonObject) -> PluginActionResponse)? = null) = NetworkOperationExecutor(
        runtime, store, { nodeId }, { false },
        inventory = {
            inventoryRuns++
            journalDuringRun = File(runtime.dataFolder, "network-operations.json").takeIf(File::exists)?.readText()?.let { JsonParser.parseString(it).asJsonObject }
            JsonObject().apply { addProperty("fixture", true) }
        },
        sendResult = { id, result -> results += id to result.deepCopy() },
        publishInventory = {},
        runAction = runAction ?: { _, _ -> error("No plugin action expected") },
        now = now,
    )

    private fun operation(
        id: String = "10000000-0000-4000-8000-000000000001",
        action: JsonObject = JsonObject().apply { addProperty("kind", "inventory") },
        targets: List<String> = listOf(self),
        expiresAt: Long = System.currentTimeMillis() + 60_000,
        source: String = "dashboard",
    ) = JsonObject().apply {
        addProperty("id", id)
        add("action", action)
        add("targets", JsonArray().apply { targets.forEach(::add) })
        addProperty("expiresAt", expiresAt)
        addProperty("source", source)
    }

    private fun install(id: String = "LuckPerms", platform: String = "MODRINTH") = JsonObject().apply {
        addProperty("kind", "install"); addProperty("platform", platform); addProperty("id", id)
    }

    private fun statuses() = results.map { it.second.get("status").asString }
    private fun journal() = store.readJournal()

    @Test
    fun `an operation not targeting this node does nothing`() {
        executor().execute(operation(targets = listOf(other)), self)
        executor(nodeId = other).execute(operation(), self) // relinked as another node since it was queued
        assertEquals(0, inventoryRuns)
        assertTrue(results.isEmpty())
        assertEquals(null, journal())
    }

    @Test
    fun `the executing reservation is on disk before the work runs`() {
        executor().execute(operation(), self)
        val reserved = journalDuringRun!!.getAsJsonObject("10000000-0000-4000-8000-000000000001")
        assertEquals("executing", reserved.getAsJsonObject("result").get("status").asString)
        assertEquals(listOf("executing", "succeeded"), statuses())
        assertEquals("succeeded", journal()!!.getAsJsonObject("10000000-0000-4000-8000-000000000001").getAsJsonObject("result").get("status").asString)
    }

    @Test
    fun `a replayed id returns the stored result once and never reruns, and a different action under that id is ignored`() {
        val executor = executor()
        executor.execute(operation(), self)
        results.clear()
        executor.execute(operation(), self)
        assertEquals(1, inventoryRuns)
        assertEquals(listOf("succeeded"), statuses())
        results.clear()
        executor.execute(operation(source = "controller"), self)
        assertEquals(1, inventoryRuns)
        assertTrue(results.isEmpty())
    }

    @Test
    fun `expired and far-future operations are skipped without a reservation`() {
        val now = System.currentTimeMillis()
        executor().execute(operation(id = "10000000-0000-4000-8000-000000000001", expiresAt = now - 1), self)
        executor().execute(operation(id = "10000000-0000-4000-8000-000000000002", expiresAt = now + 3_600_000), self)
        assertEquals(0, inventoryRuns)
        assertEquals(listOf("skipped", "skipped"), statuses())
        assertEquals(null, journal())
    }

    @Test
    fun `with remote writes off a plugin change fails and nothing is reserved`() {
        Config.setRemoteWrites(false)
        executor().execute(operation(action = install()), self)
        assertEquals(listOf("failed"), statuses())
        assertEquals(null, journal())
        // Inventory reads still work, because they change nothing.
        executor().execute(operation(id = "10000000-0000-4000-8000-000000000002"), self)
        assertEquals(1, inventoryRuns)
    }

    @Test
    fun `unknown actions and unknown fields are rejected without a reservation`() {
        Config.setRemoteWrites(true)
        val shell = JsonObject().apply { addProperty("kind", "shell"); addProperty("platform", "MODRINTH"); addProperty("id", "x") }
        val url = install().apply { addProperty("url", "https://example.com/evil.jar") }
        executor().execute(operation(id = "10000000-0000-4000-8000-000000000001", action = shell), self)
        executor().execute(operation(id = "10000000-0000-4000-8000-000000000002", action = url), self)
        executor().execute(operation(id = "10000000-0000-4000-8000-000000000003", action = install(platform = "CURSEFORGE")), self)
        assertTrue(results.isEmpty(), results.toString())
        assertEquals(null, journal())
    }

    @Test
    fun `Plugin Portal itself cannot be managed remotely`() {
        Config.setRemoteWrites(true)
        LocalPluginCache.add(LocalPlugin("68813756d1528bfc8a6782f6", "5qkQnnWO", "PluginPortal", "4", MarketplacePlatform.MODRINTH, "", "", 0))
        executor().execute(operation(action = JsonObject().apply {
            addProperty("kind", "uninstall"); addProperty("platform", "MODRINTH"); addProperty("id", "5qkQnnWO")
        }), self)
        assertEquals(listOf("failed"), statuses())
        assertEquals(null, journal())
    }

    @Test
    fun `a staged change keeps the notes the action returned, so the dashboard and proxy see them`() {
        Config.setRemoteWrites(true)
        val notes = "Installed X 2.0-beta. This plugin has no stable release for your server, so this is a beta. X needs Vault. Search for Vault and install it."
        executor(runAction = { kind, _ -> assertEquals("install", kind); PluginActionResponse(true, notes) }).execute(operation(action = install()), self)
        assertEquals(listOf("executing", "staged"), statuses())
        assertEquals("Files changed; restart this node to apply the change. $notes", results.last().second.get("message").asString)
    }

    @Test
    fun `skipping the Minecraft check runs without an exact version, and only for installs and updates`() {
        Config.setRemoteWrites(true)
        val ran = mutableListOf<JsonObject>()
        val executor = executor(runAction = { _, action -> ran += action; PluginActionResponse(true) })
        executor.execute(operation(id = "10000000-0000-4000-8000-000000000001", action = install().apply { addProperty("ignoreMinecraftVersion", true) }), self)
        executor.execute(operation(id = "10000000-0000-4000-8000-000000000002", action = JsonObject().apply {
            addProperty("kind", "uninstall"); addProperty("platform", "MODRINTH"); addProperty("id", "LuckPerms"); addProperty("ignoreMinecraftVersion", true)
        }), self)
        assertEquals(listOf(true), ran.map { it.get("ignoreMinecraftVersion").asBoolean })
        assertEquals(listOf("executing", "staged"), statuses())
    }

    @Test
    fun `allowing other server types reaches the action only for updates`() {
        Config.setRemoteWrites(true)
        val ran = mutableListOf<Pair<String, JsonObject>>()
        val executor = executor(runAction = { kind, action -> ran += kind to action; PluginActionResponse(true) })
        executor.execute(operation(id = "10000000-0000-4000-8000-000000000001",
            action = install().apply { addProperty("kind", "update"); addProperty("ignoreServerType", true) }), self)
        executor.execute(operation(id = "10000000-0000-4000-8000-000000000002", action = install().apply { addProperty("ignoreServerType", true) }), self)
        executor.execute(operation(id = "10000000-0000-4000-8000-000000000003",
            action = install().apply { addProperty("kind", "update"); addProperty("ignoreServerType", "true") }), self)
        assertEquals(listOf("update" to true), ran.map { (kind, action) -> kind to action.get("ignoreServerType").asBoolean })
        assertEquals(listOf("executing", "staged"), statuses())
    }

    @Test
    fun `an operation still executing at restart loads as unknown`() {
        val id = "10000000-0000-4000-8000-000000000001"
        store.saveJournal(JsonObject().apply {
            add(id, JsonObject().apply {
                addProperty("action", "{\"kind\":\"inventory\"}:dashboard")
                addProperty("createdAt", System.currentTimeMillis())
                add("result", JsonObject().apply { addProperty("status", "executing") })
            })
        })
        val executor = executor()
        executor.load()
        assertEquals("unknown", journal()!!.getAsJsonObject(id).getAsJsonObject("result").get("status").asString)
        // The relay's retry gets the unknown outcome; the interrupted work is not run again.
        executor.execute(operation(id = id), self)
        assertEquals(0, inventoryRuns)
        assertEquals(listOf("unknown"), statuses())
    }

    @Test
    fun `a full journal drops day-old then oldest finished entries instead of failing the new operation`() {
        val now = System.currentTimeMillis()
        fun id(n: Int) = "20000000-0000-4000-8000-%012d".format(n)
        store.saveJournal(JsonObject().apply {
            for (n in 0 until 1000) add(id(n), JsonObject().apply {
                addProperty("action", "{\"kind\":\"inventory\"}:dashboard")
                // Entry 0 is two days old; the rest are recent, oldest first.
                addProperty("createdAt", if (n == 0) now - 2 * 86_400_000L else now - 60_000 + n)
                add("result", JsonObject().apply { addProperty("status", "succeeded") })
            })
        })
        val executor = executor()
        executor.load()
        executor.execute(operation(id = "10000000-0000-4000-8000-000000000001"), self)
        assertEquals(listOf("executing", "succeeded"), statuses())
        executor.execute(operation(id = "10000000-0000-4000-8000-000000000002"), self)
        val kept = journal()!!.keySet()
        assertEquals(1000, kept.size)
        assertTrue(id(0) !in kept && id(1) !in kept && id(2) in kept)
        assertTrue("10000000-0000-4000-8000-000000000001" in kept && "10000000-0000-4000-8000-000000000002" in kept)
    }

    @Test
    fun `a success that needs no restart is reported as succeeded, whatever its message says`() {
        Config.setRemoteWrites(true)
        val executor = executor(runAction = { _, _ -> PluginActionResponse(true, "Nothing to do", needsRestart = false) })
        executor.execute(operation(action = install().apply { addProperty("kind", "update") }), self)
        assertEquals(listOf("executing", "succeeded"), statuses())
        assertEquals("Nothing to do", results.last().second.get("message").asString)
    }

    @Test
    fun `operation expiry is judged by the API's clock, not this server's`() {
        val serverNow = System.currentTimeMillis() - 10 * 60_000 // This server's clock runs 10 minutes fast.
        executor(now = { serverNow }).execute(operation(id = "10000000-0000-4000-8000-000000000001", expiresAt = serverNow + 60_000), self)
        executor(now = { serverNow }).execute(operation(id = "10000000-0000-4000-8000-000000000002", expiresAt = serverNow - 1), self)
        assertEquals(1, inventoryRuns)
        assertEquals(listOf("executing", "succeeded", "skipped"), statuses())
    }
}
