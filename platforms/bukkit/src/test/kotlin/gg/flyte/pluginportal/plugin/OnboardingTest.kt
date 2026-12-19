package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.ServerTelemetryManager
import gg.flyte.pluginportal.plugin.TestServer.api
import gg.flyte.pluginportal.plugin.TestServer.catalog
import gg.flyte.pluginportal.plugin.TestServer.console
import gg.flyte.pluginportal.plugin.TestServer.version
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.net.ServerSocket
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.logging.Handler
import java.util.logging.LogRecord

/** The first start against the fake API: recognize by hash, check updates, report, change nothing else. */
class OnboardingTest {
    @BeforeEach fun reset() {
        TestServer.reset()
        PortalApplication.runtime.config.set("Onboarding.Done", null)
        PortalApplication.runtime.saveConfig()
    }

    private fun logs(block: () -> Unit): List<String> {
        val lines = mutableListOf<String>()
        val capture = object : Handler() {
            override fun publish(record: LogRecord) { lines += record.message }
            override fun flush() {}
            override fun close() {}
        }
        TestServer.plugin.logger.addHandler(capture)
        try { block() } finally { TestServer.plugin.logger.removeHandler(capture) }
        return lines
    }

    /** A catalog JAR the owner put in the plugins folder by hand, plus one the catalog doesn't know. */
    private fun handInstalled(): Pair<File, File> {
        catalog("Fixture", version("Fixture", "1.0"))
        console("pp install Fixture")
        val jar = with(LocalPluginCache) { single { it.name == "Fixture" }.findFile()!! }
        LocalPluginCache.removeIf { it.name == "Fixture" }
        LocalPluginCache.save()
        val custom = File(TestServer.installDirectory, "Custom.jar")
        JarOutputStream(custom.outputStream()).use { out ->
            out.putNextEntry(JarEntry("plugin.yml"))
            out.write("name: Custom\nversion: 1\nmain: a.B\n".toByteArray())
        }
        TestServer.fixtures.removeIf { it.name == "Fixture" }
        catalog("Fixture", version("Fixture", "2.0", released = 2_000_000_000_000), version("Fixture", "1.0"))
        api.requests.clear()
        return jar to custom
    }

    private fun premium() {
        api.validKey = "pp_fixture_premium"
        gg.flyte.pluginportal.common.Config.setApiKey("pp_fixture_premium")
        assertTrue(PortalApplication.refreshEntitlement())
    }

    @Test
    fun `an upgrade with only tracked plugins reports one count`() {
        catalog("Fixture", version("Fixture", "1.0"))
        console("pp install Fixture")
        premium()
        val lines = logs { Onboarding.runAtStartup() }
        assertEquals(1, lines.count { "recogniz" in it }, lines.joinToString("\n"))
        assertEquals(1, Onboarding.summary?.tracked)
        assertEquals(0, Onboarding.summary?.unrecognized)
    }

    @Test
    fun `with Premium it tracks exact matches, reports counts and updates, and installs nothing`() {
        val (jar, custom) = handInstalled()
        premium()
        api.requests.clear()
        val lines = logs { Onboarding.runAtStartup() }

        assertEquals("1.0", LocalPluginCache.single { it.name == "Fixture" }.version)
        assertTrue(jar.isFile && custom.isFile, "onboarding renames and moves nothing")
        assertEquals(emptyList<String>(), api.requests.filter { it.startsWith("/files/") }, "onboarding downloads nothing")
        assertEquals(1, api.requests.count { it.startsWith("/v4/identify") })
        assertEquals(1, api.requests.count { it.startsWith("/v4/updates") })
        val summary = lines.joinToString("\n")
        assertTrue("1 of your 2" in summary, summary)
        assertTrue("1 tracked plugin has an update" in summary, summary)
        assertEquals(1 to 1, ServerTelemetryManager.pluginCounts, "telemetry counts tracked and unrecognized plugins")
        assertTrue(Onboarding.summary != null)

        val again = logs { Onboarding.runAtStartup() }
        assertFalse(again.any { "recognized" in it }, "it runs once per server")
    }

    // 2026-12-19: the startup key check moved off the server thread, and recognition skipped paying owners
    // whenever it read the answer before it came back.
    @Test
    fun `the first start waits for the startup key check and sends no second one`() {
        handInstalled()
        api.validKey = "pp_fixture_premium"
        gg.flyte.pluginportal.common.Config.setApiKey("pp_fixture_premium")
        val held = java.util.concurrent.CountDownLatch(1)
        api.premiumHeld = held
        try {
            PortalApplication.refreshEntitlementInBackground()
            val onboarding = Thread { Onboarding.runAtStartup() }.apply { start() }
            onboarding.join(300)
            assertTrue(onboarding.isAlive, "recognition waits for the key check's answer")
            held.countDown()
            onboarding.join(5_000)
        } finally {
            held.countDown()
            api.premiumHeld = null
        }

        assertEquals("1.0", LocalPluginCache.single { it.name == "Fixture" }.version)
        assertEquals(1, api.requests.count { it == "/premium/validate" })
    }

    @Test
    fun `with the API down it warns once and tries again next start`() {
        handInstalled()
        premium()
        System.setProperty("pluginportal.apiUrl", "http://127.0.0.1:${ServerSocket(0).use { it.localPort }}")
        val lines = logs { Onboarding.runAtStartup() }
        assertEquals(1, lines.count { "tries again on the next start" in it }, lines.joinToString("\n"))
        assertFalse(PortalApplication.runtime.config.getBoolean("Onboarding.Done", false))
        assertTrue(LocalPluginCache.none { it.name == "Fixture" })
    }

    @Test
    fun `without Premium it says nothing, tracks nothing and asks the catalog nothing`() {
        val (jar, custom) = handInstalled()
        val lines = logs { Onboarding.runAtStartup() }

        assertTrue(LocalPluginCache.none { it.name == "Fixture" }, "recognition is Premium: nothing is tracked")
        assertTrue(jar.isFile && custom.isFile, "nothing is renamed or moved")
        assertEquals(0, api.requests.count { it.startsWith("/v4/identify") })
        assertFalse(lines.any { "Premium" in it || "catalog" in it }, lines.joinToString("\n"))
        assertFalse(PortalApplication.runtime.config.getBoolean("Onboarding.Done", false), "it runs once a key is added")
    }
}
