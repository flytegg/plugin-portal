package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.runtime.ListenAddress
import gg.flyte.pluginportal.common.runtime.ProxyBackend
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class NetworkInventoryTest {
    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    @Test fun `inventory reports listen and velocity backends within the API limits`() {
        val inventory = JsonObject()
        NetworkClient.addAddresses(inventory, ListenAddress("0.0.0.0", 25577), listOf(
            ProxyBackend("lobby", "127.0.0.1:25566"),
            ProxyBackend("v6", "[::1]:25567"),
            ProxyBackend("n".repeat(81), "127.0.0.1:1"),
            ProxyBackend("long", "h".repeat(256)),
        ))
        assertEquals(json("""{"listen":{"host":"0.0.0.0","port":25577},"backends":[{"name":"lobby","address":"127.0.0.1:25566"},{"name":"v6","address":"[::1]:25567"}]}"""), inventory)

        val bukkit = JsonObject().also { NetworkClient.addAddresses(it, ListenAddress("", 25565), emptyList()) }
        assertEquals(json("""{"listen":{"port":25565}}"""), bukkit)

        val many = JsonObject().also { json -> NetworkClient.addAddresses(json, null, (1..250).map { ProxyBackend("s$it", "127.0.0.1:${20000 + it}") }) }
        assertFalse(many.has("listen"))
        assertEquals(200, many.getAsJsonArray("backends").size())
    }
}
