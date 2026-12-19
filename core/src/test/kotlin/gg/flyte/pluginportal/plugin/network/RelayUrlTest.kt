package gg.flyte.pluginportal.plugin.network

import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RelayUrlTest {
    private fun safe(url: String, development: Boolean) = NetworkClient.isSafeRelayUrl(url, development)

    @Test fun `production accepts only wss`() {
        assertTrue(safe("wss://relay.pluginportal.link/network/node", false))
        assertFalse(safe("ws://localhost:3001/network/node", false))
        assertFalse(safe("https://relay.pluginportal.link/network/node", false))
    }

    @Test fun `development allows plain ws only for local hosts`() {
        assertTrue(safe("ws://localhost:3001/network/node", true))
        assertTrue(safe("ws://host.docker.internal:3001/network/node", true))
        assertFalse(safe("ws://relay.example.com/network/node", true))
    }

    @Test fun `credentials query and fragment are rejected`() {
        assertFalse(safe("wss://user@relay.pluginportal.link/network/node", false))
        assertFalse(safe("wss://relay.pluginportal.link/network/node?ticket=x", false))
        assertFalse(safe("wss://relay.pluginportal.link/network/node#x", false))
        assertFalse(safe("not a url", false))
    }
}
