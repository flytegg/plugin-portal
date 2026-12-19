package gg.flyte.pluginportal.plugin

import com.sun.net.httpserver.HttpServer
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.runtime.PluginDescription
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import gg.flyte.pluginportal.common.runtime.ServerDescription
import gg.flyte.pluginportal.common.types.enums.ServerType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EntitlementManagerTest {
    @TempDir lateinit var root: File
    private var status = 200
    private var body = """{"valid":true}"""
    private val requests = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var held: java.util.concurrent.CountDownLatch? = null
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/premium/validate") { exchange ->
            requests.incrementAndGet()
            held?.await(5, java.util.concurrent.TimeUnit.SECONDS)
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val properties = listOf("pluginportal.dev", "pluginportal.apiUrl").associateWith(System::getProperty)

    @AfterEach fun stop() {
        server.stop(0)
        properties.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
    }

    private val warnings = mutableListOf<String>()

    private fun manager(): EntitlementManager {
        System.setProperty("pluginportal.dev", "true")
        System.setProperty("pluginportal.apiUrl", "http://127.0.0.1:${server.address.port}")
        val runtime = object : PortalRuntime() {
            override val dataFolder = File(root, "plugins/PluginPortal")
            override val platformLogger = Logger.getAnonymousLogger().apply {
                useParentHandlers = false
                addHandler(object : Handler() {
                    override fun publish(record: LogRecord) { if (record.level == Level.WARNING) warnings += record.message }
                    override fun flush() {}
                    override fun close() {}
                })
            }
            override val description = PluginDescription("PluginPortal", "4")
            override val jarFile = File(root, "plugins/PluginPortal.jar")
            override val serverTypes = listOf(ServerType.PAPER)
            override val updateDirectory = File(root, "plugins/update")
            override val server = ServerDescription("Test", "1", "1", true, emptyList())
        }
        Config.init(runtime)
        Config.setApiKey("fixture-key")
        return EntitlementManager(runtime)
    }

    // 2026-12-19: the key check waited on a slow API on the server thread and Paper's watchdog dumped the server.
    @Test fun `a background check returns at once, sends one request at a time, and its answer arrives later`() {
        val entitlement = manager()
        held = java.util.concurrent.CountDownLatch(1)

        val started = System.nanoTime()
        entitlement.refreshInBackground()
        entitlement.refreshInBackground()
        assertTrue(System.nanoTime() - started < 1_000_000_000, "returned without waiting for the API")
        assertFalse(entitlement.hasPremiumAccess())
        assertEquals("Free (key not verified)", entitlement.planLabel())

        held!!.countDown()
        val deadline = System.currentTimeMillis() + 5_000
        while (!entitlement.hasPremiumAccess() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(entitlement.hasPremiumAccess())
        assertEquals(1, requests.get())
    }

    @Test fun `an API outage keeps premium locked without calling the key invalid, and the next check recovers`() {
        val entitlement = manager()
        for (code in listOf(500, 502, 503, 429)) {
            status = code
            body = """{"valid":false,"message":"Invalid or missing API key"}"""
            assertTrue(entitlement.refresh() is EntitlementState.ApiUnavailable, "HTTP $code")
            assertEquals("Free (key not verified)", entitlement.planLabel())
        }
        status = 200
        body = """{"valid":true}"""
        assertEquals(EntitlementState.Valid, entitlement.refresh())
    }

    @Test fun `a rejected key is reported as invalid`() {
        val entitlement = manager()
        status = 200
        body = """{"valid":false,"message":"Invalid or missing API key"}"""
        assertEquals(EntitlementState.Invalid("Invalid or missing API key"), entitlement.refresh())
        assertEquals("Free (key not valid)", entitlement.planLabel())
        // The API answered: the log names the key check command, not an HTTP failure, and never the key.
        val warning = warnings.single()
        assertTrue("/pp key" in warning, warning)
        assertFalse("HTTP" in warning || "fixture-key" in warning, warning)
        status = 401
        body = "{}"
        assertTrue(entitlement.refresh() is EntitlementState.Invalid)
    }

    @Test fun `an HTTP failure names its code and is not called an invalid key`() {
        val entitlement = manager()
        for ((code, answer) in listOf(503 to "{}", 404 to "{}", 200 to "<html>")) {
            status = code
            body = answer
            assertTrue(entitlement.refresh() is EntitlementState.ApiUnavailable, "HTTP $code")
        }
        assertEquals(3, warnings.size)
        assertTrue("HTTP 503" in warnings[0] && "HTTP 404" in warnings[1], warnings.toString())
        assertFalse("HTTP" in warnings[2], warnings[2])
    }
}
