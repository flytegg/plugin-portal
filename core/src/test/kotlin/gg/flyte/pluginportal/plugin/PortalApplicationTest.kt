package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.bootstrap.PortalEntry
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PortalApplicationTest {
    @Test fun `shutdown after enable fails before the runtime exists preserves only the startup error`() {
        val entry = object : PortalEntry {
            override fun enable() = error("start failed")
            override fun disable() = PortalApplication.stop()
        }
        val failure = assertFailsWith<IllegalStateException> { entry.enableWithCleanup() }
        assertTrue(failure.suppressed.isEmpty(), failure.suppressed.contentToString())
    }
}
