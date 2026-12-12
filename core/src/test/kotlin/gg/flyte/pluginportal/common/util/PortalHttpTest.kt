package gg.flyte.pluginportal.common.util

import com.sun.net.httpserver.HttpServer
import gg.flyte.pluginportal.common.util.PortalHttp.postJson
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.http.HttpTimeoutException
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PortalHttpTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"

    @AfterEach fun stop() = server.stop(0)

    private fun respond(path: String, code: Int, body: String, headers: Map<String, String> = emptyMap()) {
        server.createContext(path) { exchange ->
            headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }

    @Test fun `posts json and returns error statuses with their body`() {
        var received = ""
        var contentType: String? = null
        server.createContext("/echo") { exchange ->
            received = exchange.requestBody.readBytes().decodeToString()
            contentType = exchange.requestHeaders.getFirst("Content-Type")
            val bytes = """{"error":"nope"}""".toByteArray()
            exchange.sendResponseHeaders(429, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        val response = PortalHttp.send(PortalHttp.request("$base/echo").postJson("""{"a":1}""").build())
        assertEquals(429, response.code)
        assertEquals(false, response.isSuccessful)
        assertEquals("""{"error":"nope"}""", response.body)
        assertEquals("""{"a":1}""", received)
        assertEquals("application/json", contentType)
    }

    @Test fun `body limit allows the exact size and rejects one byte more`() {
        respond("/exact", 200, "x".repeat(1024))
        respond("/over", 200, "x".repeat(1025))
        assertEquals(1024, PortalHttp.send(PortalHttp.request("$base/exact").build(), maxBodyBytes = 1024).body.length)
        assertFailsWith<PortalHttp.ResponseTooLargeException> {
            PortalHttp.send(PortalHttp.request("$base/over").build(), maxBodyBytes = 1024)
        }
    }

    @Test fun `non-following client returns the redirect instead of following it`() {
        respond("/target", 200, "followed")
        respond("/redirect", 302, "", mapOf("Location" to "$base/target"))
        val direct = PortalHttp.newClient(followRedirects = false)
        assertEquals(302, PortalHttp.send(PortalHttp.request("$base/redirect").build(), direct).code)
        val followed = PortalHttp.send(PortalHttp.request("$base/redirect").build())
        assertEquals("followed", followed.body)
        assertEquals("$base/target", followed.uri.toString())
    }

    @Test fun `timeout covers a body that stalls after the headers`() {
        server.createContext("/stall") { exchange ->
            exchange.sendResponseHeaders(200, 100)
            exchange.responseBody.write("partial".toByteArray())
            exchange.responseBody.flush()
            Thread.sleep(5_000)
            exchange.close()
        }
        val started = System.nanoTime()
        assertFailsWith<HttpTimeoutException> {
            PortalHttp.send(PortalHttp.request("$base/stall", Duration.ofMillis(500)).build())
        }
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(3))
    }
}
