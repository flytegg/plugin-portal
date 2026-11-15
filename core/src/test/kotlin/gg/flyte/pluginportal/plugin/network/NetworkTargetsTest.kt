package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.runtime.ListenAddress
import gg.flyte.pluginportal.common.runtime.ProxyBackend
import org.junit.jupiter.api.Test
import kotlin.test.*

class NetworkTargetsTest {
    private val proxyId = "00000000-0000-4000-8000-000000000001"
    private val lobbyId = "00000000-0000-4000-8000-000000000002"
    private val smpId = "00000000-0000-4000-8000-000000000003"

    private fun node(id: String, name: String, listen: String? = null, revoked: Boolean = false) =
        """{"id":"$id","name":"$name","revoked":$revoked${listen?.let { ""","inventory":{"listen":$it}""" } ?: ""}}"""
    private fun state(vararg nodes: String) = JsonParser.parseString("""{"nodes":[${nodes.joinToString(",")}]}""").asJsonObject

    /** A proxy with lobby (port 25566, wildcard bind) and "Survival World" (10.0.0.5:25567) linked, and velocity.toml entries. */
    private val network = state(
        node(proxyId, "proxy", """{"host":"0.0.0.0","port":25577}"""),
        node(lobbyId, "lobby", """{"port":25566}"""),
        node(smpId, "Survival World", """{"host":"10.0.0.5","port":25567}"""),
    )
    private val velocityToml = listOf(
        ProxyBackend("lobby", "127.0.0.1:25566"),
        ProxyBackend("survival", "10.0.0.5:25567"),
        ProxyBackend("minigames", "127.0.0.1:25568"),
    )

    private class FakeSource(
        override val nodeId: String? = "00000000-0000-4000-8000-000000000001",
        override val role: String? = "controller",
        override val commandName: String = "ppv",
        private val state: JsonObject? = null,
        override val backends: List<ProxyBackend> = emptyList(),
    ) : TargetSource {
        override fun state() = state ?: error("not linked")
        override fun cachedState() = state
        override fun submit(targets: List<String>, action: JsonObject) = error("not sent in these tests")
    }
    private fun proxy(state: JsonObject = network, backends: List<ProxyBackend> = velocityToml) = FakeSource(state = state, backends = backends)

    @Test fun `matching follows the shared contract table`() {
        val table = JsonParser.parseString(javaClass.getResource("/contracts/backend-matching.json")!!.readText()).asJsonObject
        for (case in table.getAsJsonArray("parse").map { it.asJsonObject }) {
            val address = case.get("address").asString
            val expected = case.get("expected").takeUnless { it.isJsonNull }?.asJsonObject
            assertEquals(expected?.let { ListenAddress(it.get("host").asString, it.get("port").asInt) }, BackendMatch.parse(address), address)
        }
        for (case in table.getAsJsonArray("match").map { it.asJsonObject }) {
            // The API reads listen from each node's inventory.
            val nodes = case.getAsJsonArray("nodes").map { node ->
                JsonObject().apply {
                    add("id", node.asJsonObject.get("id"))
                    node.asJsonObject.get("listen")?.let { listen -> add("inventory", JsonObject().apply { add("listen", listen) }) }
                }
            }
            val backends = case.getAsJsonArray("backends").map { it.asJsonObject }
            val matched = BackendMatch.match(backends.map { ProxyBackend(it.get("name").asString, it.get("address").asString) }, nodes)
            assertEquals(backends.map { it.get("nodeId")?.asString }, matched.map { it.second?.get("id")?.asString }, case.get("case").asString)
        }
    }

    @Test fun `completion lists linked servers then unlinked velocity entries`() {
        val output = ServerTargets.suggestions("pp install LuckPerms --servers ", proxy())
        assertEquals(listOf("all", "proxy", proxyId, "lobby", lobbyId, "Survival World", smpId, "minigames"), output)
        // Same list for --server; the velocity name of a linked node is not repeated.
        assertEquals(output, ServerTargets.suggestions("pp list --server ", proxy()))
        assertFalse(output.contains("survival"))
    }

    @Test fun `--servers continues after a comma without repeating chosen names`() {
        val output = ServerTargets.suggestions("pp install LuckPerms --servers lobby,", proxy())
        assertEquals(listOf("lobby,proxy", "lobby,$proxyId", "lobby,$lobbyId", "lobby,Survival World", "lobby,$smpId", "lobby,minigames"), output)
        assertFalse(ServerTargets.suggestions("pp install X --servers lobby,minigames,", proxy()).any { it.endsWith(",minigames") })
    }

    @Test fun `a server without velocity entries completes linked servers only`() {
        val output = ServerTargets.suggestions("pp list --server ", proxy(backends = emptyList()))
        assertEquals(listOf("all", "proxy", proxyId, "lobby", lobbyId, "Survival World", smpId), output)
    }

    @Test fun `unlinked or non-controller nodes complete a hint and refuse targets`() {
        val unlinked = FakeSource(nodeId = null, role = null)
        assertEquals(listOf("(link this proxy first: /ppv link)"), ServerTargets.suggestions("pp install X --servers ", unlinked))
        assertEquals(listOf("(link this server first: /pp link)"), ServerTargets.suggestions("pp install X --server ", FakeSource(nodeId = null, role = null, commandName = "pp")))
        val notLinked = assertFailsWith<IllegalStateException> { ServerTargets.resolve("lobby", unlinked) }
        assertEquals("This proxy isn't linked. Run /ppv link in this console.", notLinked.message)

        val server = FakeSource(role = "node", commandName = "pp", state = network)
        assertEquals(listOf("(only a linked proxy can target servers)"), ServerTargets.suggestions("pp list --server ", server))
        assertEquals("This server is linked as a server, not a controller. Run targeted commands on a linked proxy.",
            assertFailsWith<IllegalStateException> { ServerTargets.resolve("lobby", server) }.message)
    }

    @Test fun `resolve accepts a velocity name as an alias for its linked node`() {
        assertEquals(listOf(smpId), ServerTargets.resolve("survival", proxy()).map { it.get("id").asString })
        assertEquals(listOf(lobbyId, smpId), ServerTargets.resolve("lobby,SURVIVAL", proxy()).map { it.get("id").asString })
        assertEquals("A server was selected more than once.",
            assertFailsWith<IllegalArgumentException> { ServerTargets.resolve("Survival World,survival", proxy()) }.message)
        assertFailsWith<IllegalArgumentException> { ServerTargets.resolve("survival", proxy(backends = emptyList())) }
    }

    @Test fun `resolve refuses an unlinked velocity entry`() {
        val failure = assertFailsWith<UnlinkedBackendException> { ServerTargets.resolve("lobby,minigames", proxy()) }
        assertEquals("minigames is in your Velocity config but isn't linked. Run /pp link in that server's console.", failure.message)
        assertEquals("Server 'nowhere' was not found. Use /pp servers.",
            assertFailsWith<IllegalArgumentException> { ServerTargets.resolve("nowhere", proxy()) }.message)
    }

    @Test fun `all is typed on its own and selects every linked node that is not revoked`() {
        val state = state(node(proxyId, "proxy"), node(lobbyId, "lobby"), node(smpId, "survival", revoked = true))
        assertEquals(listOf(proxyId, lobbyId), ServerTargets.resolve("all", proxy(state)).map { it.get("id").asString })
        assertEquals(listOf(proxyId, lobbyId), ServerTargets.resolve(" ALL ", proxy(state)).map { it.get("id").asString })
        assertEquals("Use all on its own: --servers all.",
            assertFailsWith<IllegalArgumentException> { ServerTargets.resolve("lobby,all", proxy(state)) }.message)
        assertFailsWith<IllegalArgumentException> { ServerTargets.resolve("all", proxy(state(node(proxyId, "proxy", revoked = true)))) }
        // all completes only as the first value, never after a comma.
        assertTrue(ServerTargets.suggestions("pp install X --servers lobby,", proxy(state)).none { it.endsWith(",all") })
    }

    @Test fun `a revoked node is unlinked again`() {
        val state = state(node(proxyId, "proxy"), node(lobbyId, "lobby", """{"port":25566}""", revoked = true))
        val source = proxy(state, listOf(ProxyBackend("lobby", "127.0.0.1:25566")))
        assertEquals(listOf("all", "proxy", proxyId, "lobby"), ServerTargets.suggestions("pp list --server ", source))
        assertFailsWith<UnlinkedBackendException> { ServerTargets.resolve("lobby", source) }
    }
}
