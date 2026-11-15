package gg.flyte.pluginportal.common.util

import com.sun.net.httpserver.HttpServer
import gg.flyte.pluginportal.common.types.enums.ServerType
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class JarDownloadTest {
    @TempDir lateinit var root: File

    @Test
    fun `a refused download names the host and status`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/plugin.jar") { exchange -> exchange.sendResponseHeaders(403, -1); exchange.close() }
        server.start()
        val previous = System.getProperty("pluginportal.dev")
        System.setProperty("pluginportal.dev", "true")
        try {
            val destination = File(root, "plugin.jar")
            val failure = assertFailsWith<IllegalArgumentException> {
                downloadJar(URL("http://127.0.0.1:${server.address.port}/plugin.jar?token=secret"), destination, listOf(ServerType.PAPER))
            }
            assertEquals("127.0.0.1 refused the download (HTTP 403). The marketplace does not allow this download.", failure.message)
            assertEquals(failure.message, downloadFailureReason(failure))
            assertFalse(destination.exists())
        } finally {
            if (previous == null) System.clearProperty("pluginportal.dev") else System.setProperty("pluginportal.dev", previous)
            server.stop(0)
        }
    }

    @Test
    fun `other statuses and network errors stay specific`() {
        assertEquals("cdn.example has no file at the download link (HTTP 404).", downloadStatusFailure("cdn.example", 404))
        assertEquals("cdn.example returned HTTP 502 for the download.", downloadStatusFailure("cdn.example", 502))
        assertEquals("Download failed: cannot resolve cdn.example.", downloadFailureReason(java.net.UnknownHostException("cdn.example")))
        assertEquals("Download failed: ConnectException.", downloadFailureReason(java.net.ConnectException("Connection refused")))
    }
}
