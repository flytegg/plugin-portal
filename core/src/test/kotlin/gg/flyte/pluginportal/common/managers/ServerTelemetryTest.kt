package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.managers.ServerTelemetryManager.Change
import gg.flyte.pluginportal.common.util.GSON_COMPACT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class ServerTelemetryTest {
    private fun facts(outcomes: Outcomes, counts: Pair<Int, Int>? = 7 to 4) = StartupFacts(
        serverId = "server", version = "4.0.0", serverVersion = "git-Paper-1", minecraftVersion = "1.21.11",
        platform = "paper", javaVersion = 21, managedPluginCount = 7,
        recognizedPluginCount = counts?.first, unrecognizedPluginCount = counts?.second, outcomes = outcomes,
    )

    @Test
    fun `counts survive a restart`() {
        // 3.x kept these in memory and reported them at the next start, after a restart had reset them.
        val before = Outcomes()
            .failed(Change.UPDATE, "download_failed")
            .failed(Change.UPDATE, "download_failed")
            .succeeded(Change.SELF_UPDATE)
        val reloaded = Outcomes.parse(GSON_COMPACT.toJson(before.toJson()))
        assertEquals(before, reloaded)
        assertEquals(2, reloaded.update.failed["download_failed"])
    }

    @Test
    fun `the 3x counters carry the lifetime totals`() {
        val outcomes = Outcomes()
            .succeeded(Change.SELF_UPDATE)
            .failed(Change.SELF_UPDATE, "download_failed")
            .failed(Change.UPDATE, "no_compatible_version")
            .failed(Change.UPDATE, "api_unreachable")
            .failed(Change.INSTALL, "download_failed")
        val body = startupBody(facts(outcomes))
        assertEquals(1, body["pluginPortalUpdateSuccessCount"])
        assertEquals(1, body["pluginPortalUpdateFailureCount"])
        assertEquals(2, body["managedPluginUpdateFailureCount"])
    }

    @Test
    fun `4_0 fields are sent and unknown counts are left out`() {
        val body = startupBody(facts(Outcomes(), counts = null))
        assertEquals("paper", body["platform"])
        assertEquals(21, body["javaVersion"])
        assertFalse("recognizedPluginCount" in body)
        assertFalse("licenseKeyHash" in body)
        assertFalse("installedPlugins" in body)
    }

    @Test
    fun `reason codes stay short codes`() {
        val outcomes = Outcomes().failed(Change.INSTALL, "Could not download Foo.jar")
        assertEquals(mapOf("other" to 1), outcomes.install.failed)
    }

    @Test
    fun `an unreadable file starts from zero`() {
        assertEquals(Outcomes(), Outcomes.parse("not json"))
    }
}
