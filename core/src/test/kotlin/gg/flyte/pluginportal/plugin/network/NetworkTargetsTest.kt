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
    private fun state(vararg nodes: String, pending: List<String> = emptyList()) = JsonParser.parseString(
        """{"nodes":[${nodes.joinToString(",")}],"enrollments":[${pending.joinToString(",") { """{"name":"$it"}""" }}]}""").asJsonObject

    /** A proxy with lobby (port 25566, wildcard bind) and "Survival World" (10.0.0.5:25567) linked, and velocity.toml entries. */
    private val network = state(
        node(proxyId, "proxy", """{"host":"0.0.0.0","port":25577}"""),
        node(lobbyId, "lobby", """{"port":25566}"""),
        node(smpId, "Survival World", """{"host":"10.0.0.5","port":25567}"""),
        pending = listOf("waiting"),
    )
    private val velocityToml = listOf(
        ProxyBackend("lobby", "127.0.0.1:25566"),
        ProxyBackend("survival", "10.0.0.5:25567"),
        ProxyBackend("minigames", "127.0.0.1:25568"),
        ProxyBackend("waiting", "127.0.0.1:25569"),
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
    }
    private fun proxy(state: JsonObject = network, backends: List<ProxyBackend> = velocityToml) = FakeSource(state = state, backends = backends)

    @Test fun `matching mirrors the API rule`() {
        fun parse(value: String) = BackendMatch.parse(value)
        assertEquals(ListenAddress("lobby.internal", 25565), parse("lobby.internal"))
        assertEquals(ListenAddress("::1", 25570), parse("[::1]:25570"))
        assertEquals(ListenAddress("::1", 25565), parse("::1"))
        assertNull(parse("host:"))
        assertNull(parse("host:70000"))
        assertNull(parse("[::1"))

        fun match(a: String, b: ListenAddress) = BackendMatch.matches(parse(a)!!, b)
        assertTrue(match("127.0.0.1:25566", ListenAddress("", 25566)), "loopback matches on port alone")
        assertTrue(match("10.0.0.5:25566", ListenAddress("0.0.0.0", 25566)), "wildcard matches on port alone")
        assertTrue(match("LOBBY:25566", ListenAddress("lobby", 25566)), "hosts compare without case")
        assertFalse(match("10.0.0.5:25566", ListenAddress("10.0.0.6", 25566)))
        assertFalse(match("127.0.0.1:25566", ListenAddress("", 25567)))

        val twoOnOnePort = listOf(
            JsonParser.parseString(node(lobbyId, "a", """{"port":25565}""")).asJsonObject,
            JsonParser.parseString(node(smpId, "b", """{"host":"0.0.0.0","port":25565}""")).asJsonObject,
        )
        assertNull(BackendMatch.match(listOf(ProxyBackend("x", "127.0.0.1:25565")), twoOnOnePort).single().second, "ambiguous is no match")
        assertNull(BackendMatch.match(listOf(ProxyBackend("x", "nonsense:port")), twoOnOnePort).single().second)
    }

    @Test fun `completion lists linked servers then unlinked velocity entries`() {
        val output = ServerTargets.suggestions("pp install LuckPerms --servers ", proxy())
        assertEquals(listOf("proxy", proxyId, "lobby", lobbyId, "Survival World", smpId, "minigames"), output)
        // Same list for --server; the velocity name of a linked node and a name waiting to link are not repeated.
        assertEquals(output, ServerTargets.suggestions("pp list --server ", proxy()))
        assertFalse(output.contains("survival") || output.contains("waiting"))
    }

    @Test fun `--servers continues after a comma without repeating chosen names`() {
        val output = ServerTargets.suggestions("pp install LuckPerms --servers lobby,", proxy())
        assertEquals(listOf("lobby,proxy", "lobby,$proxyId", "lobby,$lobbyId", "lobby,Survival World", "lobby,$smpId", "lobby,minigames"), output)
        assertFalse(ServerTargets.suggestions("pp install X --servers lobby,minigames,", proxy()).any { it.endsWith(",minigames") })
    }

    @Test fun `a server without velocity entries completes linked servers only`() {
        val output = ServerTargets.suggestions("pp list --server ", proxy(backends = emptyList()))
        assertEquals(listOf("proxy", proxyId, "lobby", lobbyId, "Survival World", smpId), output)
    }

    @Test fun `unlinked or non-controller nodes complete a hint and refuse targets`() {
        val unlinked = FakeSource(nodeId = null, role = null)
        assertEquals(listOf("(link this proxy first: /ppv link)"), ServerTargets.suggestions("pp install X --servers ", unlinked))
        assertEquals(listOf("(link this server first: /pp link)"), ServerTargets.suggestions("pp install X --server ", FakeSource(nodeId = null, role = null, commandName = "pp")))
        val notLinked = assertFailsWith<IllegalStateException> { ServerTargets.resolve("lobby", unlinked) }
        assertEquals("This proxy isn't linked. In the dashboard, choose Add server to get a code, then run /ppv link <code> in this console.", notLinked.message)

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
        assertEquals("minigames is in your Velocity config but isn't linked. Add it in the dashboard, then run the link command in that server's console.", failure.message)
        fun clicks(component: net.kyori.adventure.text.Component): List<String> =
            listOfNotNull(component.clickEvent()?.value()) + component.children().flatMap(::clicks)
        assertEquals(listOf("https://pluginportal.link/dashboard"), clicks(ServerTargets.unlinkedMessage(failure)))
        assertEquals("Server 'nowhere' was not found. Use /pp servers.",
            assertFailsWith<IllegalArgumentException> { ServerTargets.resolve("nowhere", proxy()) }.message)
        assertEquals("Server 'waiting' was not found. Use /pp servers.",
            assertFailsWith<IllegalArgumentException> { ServerTargets.resolve("waiting", proxy()) }.message)
    }

    @Test fun `a revoked node is unlinked again`() {
        val state = state(node(proxyId, "proxy"), node(lobbyId, "lobby", """{"port":25566}""", revoked = true))
        val source = proxy(state, listOf(ProxyBackend("lobby", "127.0.0.1:25566")))
        assertEquals(listOf("proxy", proxyId, "lobby"), ServerTargets.suggestions("pp list --server ", source))
        assertFailsWith<UnlinkedBackendException> { ServerTargets.resolve("lobby", source) }
    }
}
