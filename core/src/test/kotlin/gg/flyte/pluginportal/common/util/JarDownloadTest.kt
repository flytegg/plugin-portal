package gg.flyte.pluginportal.common.util

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import gg.flyte.pluginportal.common.types.enums.ServerType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JarDownloadTest {
    @TempDir lateinit var root: File
    private val servers = mutableListOf<HttpServer>()
    private val apiKeys = ConcurrentHashMap<String, String>()
    private var previousDev: String? = null

    @BeforeEach fun development() {
        previousDev = System.getProperty("pluginportal.dev")
        System.setProperty("pluginportal.dev", "true")
    }

    @AfterEach fun restore() {
        servers.forEach { it.stop(0) }
        if (previousDev == null) System.clearProperty("pluginportal.dev") else System.setProperty("pluginportal.dev", previousDev!!)
    }

    /** A loopback server; each handler records the x-api-key it saw under its path. */
    private fun serve(vararg routes: Pair<String, (HttpExchange) -> Unit>): String {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        routes.forEach { (path, handler) ->
            server.createContext(path) { exchange ->
                exchange.requestHeaders.getFirst("x-api-key")?.let { apiKeys[path] = it }
                exchange.use(handler)
            }
        }
        server.start()
        servers += server
        return "http://127.0.0.1:${server.address.port}"
    }

    private fun jarBytes(descriptor: String, content: String): ByteArray = ByteArrayOutputStream().also { bytes ->
        JarOutputStream(bytes).use { jar ->
            jar.putNextEntry(JarEntry(descriptor))
            jar.write(content.toByteArray())
            jar.closeEntry()
        }
    }.toByteArray()

    private val paperJar = jarBytes("plugin.yml", "name: Fixture\nversion: '2'\nmain: test.Plugin\n")
    private val velocityJar = jarBytes("velocity-plugin.json", """{"id":"fixture","name":"Fixture","version":"2"}""")

    private fun body(bytes: ByteArray): (HttpExchange) -> Unit = { it.sendResponseHeaders(200, bytes.size.toLong()); it.responseBody.write(bytes) }
    private fun status(code: Int): (HttpExchange) -> Unit = { it.sendResponseHeaders(code, -1) }
    private fun redirect(to: String): (HttpExchange) -> Unit = { it.responseHeaders.add("Location", to); it.sendResponseHeaders(302, -1) }

    private fun installed(): File = File(root, "Fixture.jar").apply { writeBytes(jarBytes("plugin.yml", "name: Fixture\nversion: '1'\nmain: test.Plugin\n")) }

    @Test
    fun `a refused download names the host and status but never the token`() {
        for (code in listOf(403, 404, 502)) {
            val base = serve("/plugin.jar" to status(code))
            val destination = File(root, "plugin-$code.jar")
            val failure = assertFailsWith<IllegalArgumentException> {
                downloadJar(URL("$base/plugin.jar?token=secret-token"), destination, listOf(ServerType.PAPER))
            }
            val reason = downloadFailureReason(failure)
            assertTrue("127.0.0.1" in reason && "HTTP $code" in reason, reason)
            assertFalse("secret-token" in reason, reason)
            assertFalse(destination.exists())
        }
    }

    @Test
    fun `network errors name the failure type, not the URL`() {
        val reason = downloadFailureReason(java.net.ConnectException("Connection refused: http://cdn.example/a.jar?token=secret"))
        assertTrue("ConnectException" in reason, reason)
        assertFalse("secret" in reason, reason)
        assertTrue("cdn.example" in downloadFailureReason(java.net.UnknownHostException("cdn.example")))
    }

    @Test
    fun `http needs the development flag and redirects must stay on http or https`() {
        val base = serve("/plugin.jar" to body(paperJar), "/away" to redirect("ftp://127.0.0.1/plugin.jar"))
        val destination = File(root, "plugin.jar")
        System.clearProperty("pluginportal.dev")
        assertEquals("Downloads require HTTPS", assertFailsWith<IllegalArgumentException> {
            downloadJar(URL("$base/plugin.jar"), destination, listOf(ServerType.PAPER))
        }.message)
        assertFalse(destination.exists())

        System.setProperty("pluginportal.dev", "true")
        assertEquals("Insecure download redirect", assertFailsWith<IllegalArgumentException> {
            downloadJar(URL("$base/away"), destination, listOf(ServerType.PAPER))
        }.message)
        assertFalse(destination.exists())
    }

    @Test
    fun `the api key goes only to the origin that was asked`() {
        val cdn = serve("/cdn.jar" to body(paperJar))
        val api = serve("/download" to redirect("$cdn/cdn.jar"))
        downloadJar(URL("$api/download"), File(root, "plugin.jar"), listOf(ServerType.PAPER), apiKey = "pp_fixture_key")
        assertEquals("pp_fixture_key", apiKeys["/download"])
        assertNull(apiKeys["/cdn.jar"], "the key leaked to a different origin")
    }

    @Test
    fun `a rejected download leaves the installed JAR byte for byte`() {
        val base = serve(
            "/paper.jar" to body(paperJar),
            "/velocity.jar" to body(velocityJar),
            "/huge.jar" to { it.sendResponseHeaders(200, 300L * 1024 * 1024) },
        )
        val destination = installed()
        val before = destination.readBytes()
        val wrongSha = "0".repeat(64)
        assertFailsWith<IllegalArgumentException> { downloadJar(URL("$base/paper.jar"), destination, listOf(ServerType.PAPER), expectedSha256 = wrongSha) }
        assertFailsWith<IllegalArgumentException> { downloadJar(URL("$base/velocity.jar"), destination, listOf(ServerType.PAPER)) }
        val huge = assertFailsWith<IllegalArgumentException> { downloadJar(URL("$base/huge.jar"), destination, listOf(ServerType.PAPER)) }
        assertTrue("256 MiB" in huge.message.orEmpty(), huge.message)
        assertContentEquals(before, destination.readBytes())
        assertEquals(listOf("Fixture.jar"), root.list()!!.sorted(), "temporary files were left behind")

        downloadJar(URL("$base/paper.jar"), destination, listOf(ServerType.PAPER), expectedSha256 = java.security.MessageDigest.getInstance("SHA-256").digest(paperJar).joinToString("") { "%02x".format(it) })
        assertContentEquals(paperJar, destination.readBytes())
    }

    @Test
    fun `a SHA-512 from the API must match before the JAR is staged`() {
        val base = serve("/paper.jar" to body(paperJar))
        val staged = File(root, "update.jar")
        fun sha512(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-512").digest(bytes).joinToString("") { "%02x".format(it) }

        val refused = assertFailsWith<IllegalArgumentException> {
            downloadJar(URL("$base/paper.jar"), staged, listOf(ServerType.PAPER), expectedSha512 = sha512(velocityJar))
        }
        assertEquals("Downloaded JAR checksum does not match", refused.message)
        assertFalse(staged.exists())
        assertEquals(emptyList(), root.list()!!.toList(), "temporary files were left behind")

        downloadJar(URL("$base/paper.jar"), staged, listOf(ServerType.PAPER), expectedSha512 = sha512(paperJar))
        assertContentEquals(paperJar, staged.readBytes())
    }

    @Test
    fun `without a hash the file must come from an allowed HTTPS host, checked after redirects`() {
        val cdn = serve("/cdn.jar" to body(paperJar))
        val api = serve("/download" to redirect("$cdn/cdn.jar"))
        val staged = File(root, "unhashed.jar")
        val refused = assertFailsWith<IllegalArgumentException> {
            downloadJar(URL("$api/download"), staged, listOf(ServerType.PAPER), unhashedHosts = setOf("cdn.modrinth.com"))
        }
        assertTrue("127.0.0.1 is not a known marketplace host" in refused.message.orEmpty(), refused.message)
        assertFalse(staged.exists())

        // With a hash the content is what counts, wherever it is served from.
        val sha256 = java.security.MessageDigest.getInstance("SHA-256").digest(paperJar).joinToString("") { "%02x".format(it) }
        downloadJar(URL("$api/download"), staged, listOf(ServerType.PAPER), expectedSha256 = sha256, unhashedHosts = setOf("cdn.modrinth.com"))
        assertContentEquals(paperJar, staged.readBytes())
    }

    @Test
    fun `the development API URL is ignored without the development flag`() {
        val previous = System.setProperty("pluginportal.apiUrl", "http://127.0.0.1:9")
        try {
            assertEquals("http://127.0.0.1:9", HttpInfo.getApiBaseUrl())
            System.clearProperty("pluginportal.dev")
            assertTrue(HttpInfo.getApiBaseUrl().startsWith("https://"), HttpInfo.getApiBaseUrl())
            assertTrue(HttpInfo.getSocketBaseUrl().startsWith("wss://"), HttpInfo.getSocketBaseUrl())
        } finally {
            if (previous == null) System.clearProperty("pluginportal.apiUrl") else System.setProperty("pluginportal.apiUrl", previous)
        }
    }
}
