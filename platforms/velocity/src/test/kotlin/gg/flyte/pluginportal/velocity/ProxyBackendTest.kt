package gg.flyte.pluginportal.velocity

import gg.flyte.pluginportal.common.runtime.ProxyBackend
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals

class ProxyBackendTest {
    @Test
    fun `velocity servers keep the address form the backend matcher parses`() {
        assertEquals(ProxyBackend("lobby", "127.0.0.1:25566"), proxyBackend("lobby", InetSocketAddress.createUnresolved("127.0.0.1", 25566)))
        assertEquals(ProxyBackend("survival", "survival.internal:25565"), proxyBackend("survival", InetSocketAddress.createUnresolved("survival.internal", 25565)))
        // Without brackets "::1:25567" cannot be split into host and port.
        assertEquals(ProxyBackend("v6", "[::1]:25567"), proxyBackend("v6", InetSocketAddress.createUnresolved("::1", 25567)))
    }
}
