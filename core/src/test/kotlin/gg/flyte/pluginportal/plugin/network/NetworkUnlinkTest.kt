package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import com.sun.net.httpserver.HttpServer
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.runtime.PluginDescription
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import gg.flyte.pluginportal.common.runtime.ServerDescription
import gg.flyte.pluginportal.common.types.enums.ServerType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import java.util.Collections
import java.util.logging.Logger
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `unlink` tells the API before it forgets the credential, and still unlinks locally when the API cannot be reached. */
class NetworkUnlinkTest {
    @TempDir lateinit var root: File
    private val credential = "ppn_" + "c".repeat(43)
    private val requests = Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
    private var unlinkStatus = 200
    private lateinit var server: HttpServer
    private lateinit var runtime: PortalRuntime
    private val properties = listOf("pluginportal.dev", "pluginportal.apiUrl").associateWith { System.getProperty(it) }

    @BeforeEach fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                requests += "${exchange.requestMethod} ${exchange.requestURI.path}" to exchange.requestHeaders.getFirst("Authorization")
                val (code, body) = if (exchange.requestURI.path == "/network/node/unlink") unlinkStatus to """{"ok":true}""" else 404 to "{}"
                exchange.sendResponseHeaders(code, body.length.toLong())
                exchange.responseBody.use { it.write(body.toByteArray()) }
            }
            start()
        }
        System.setProperty("pluginportal.dev", "true")
        System.setProperty("pluginportal.apiUrl", "http://127.0.0.1:${server.address.port}")
        runtime = object : PortalRuntime() {
            override val dataFolder = File(root, "plugins/pluginportal")
            override val platformLogger: Logger = Logger.getAnonymousLogger()
            override val description = PluginDescription("PluginPortal", "4")
            override val jarFile = File(root, "plugins/PluginPortal.jar")
            override val serverTypes = listOf(ServerType.PAPER)
            override val updateDirectory = File(root, "plugins/update")
            override val server = ServerDescription("Test", "1", "1", true, emptyList())
        }
        Config.init(runtime)
        NetworkStateStore(runtime.dataFolder).saveIdentity(JsonObject().apply {
            addProperty("networkId", "00000000-0000-4000-8000-000000000001")
            addProperty("nodeId", "00000000-0000-4000-8000-000000000002")
            addProperty("role", "node")
            addProperty("credential", credential)
        })
    }

    @AfterEach fun tearDown() {
        server.stop(0)
        runtime.close()
        properties.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
    }

    private var result: NetworkClient.Unlink? = null

    private fun leave(): NetworkClient = NetworkClient(runtime).also { client ->
        client.start()
        result = client.leave()
        client.close()
    }

    @Test fun `unlink disconnects the node on the API with its credential, then forgets it`() {
        val client = leave()
        assertTrue(requests.contains("POST /network/node/unlink" to "Bearer $credential"), requests.toString())
        assertNull(client.nodeId)
        assertNull(NetworkStateStore(runtime.dataFolder).readIdentity())
        assertEquals(NetworkClient.Unlink.DISCONNECTED, result)
    }

    @Test fun `an API that cannot disconnect the node still unlinks locally and warns about the dashboard`() {
        unlinkStatus = 404
        val client = leave()
        assertNull(client.nodeId)
        assertNull(NetworkStateStore(runtime.dataFolder).readIdentity())
        assertEquals(1, requests.count { it.first == "POST /network/node/unlink" })
        assertEquals(NetworkClient.Unlink.LOCAL_ONLY, result)
    }
}
