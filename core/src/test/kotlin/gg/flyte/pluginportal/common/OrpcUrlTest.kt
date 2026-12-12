package gg.flyte.pluginportal.common

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class OrpcUrlTest {
    @Test fun `keeps only the base origin and encodes path and query values`() {
        assertEquals(
            "https://v3.pluginportal.link/plugins/a%20b%3Fc?prefix=a%20b%26c%3Dd&limit=50",
            orpcUrl("https://v3.pluginportal.link/ignored", "/plugins/a b?c", linkedMapOf("prefix" to "a b&c=d", "limit" to "50"))
        )
    }

    @Test fun `keeps a development port and accepts endpoints without a leading slash`() {
        assertEquals("http://localhost:3001/plugins/ids?bukkitOnly=true", orpcUrl("http://localhost:3001", "plugins/ids", mapOf("bukkitOnly" to "true")))
    }
}
