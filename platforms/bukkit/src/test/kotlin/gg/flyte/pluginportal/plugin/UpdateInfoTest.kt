package gg.flyte.pluginportal.plugin

import com.google.gson.Gson
import com.sun.net.httpserver.HttpServer
import gg.flyte.pluginportal.plugin.TestServer.console
import gg.flyte.pluginportal.plugin.TestServer.text
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdateInfoTest {
    @Test fun `info offers a new build only until it has failed twice here`() {
        TestServer.reset()
        // TestServer.reset also removes MockBukkit's copy of Plugin Portal.
        val runtime = PortalApplication.runtime
        java.util.jar.JarOutputStream(runtime.jarFile.outputStream()).close()
        gg.flyte.pluginportal.bootstrap.SelfUpdate.installed().boot()
        val state = File(runtime.dataFolder, "self-update")
        val failed = File(state, "failed-versions")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}"
        val manifest = """{"schema":1,"updated":"2026-12-08T00:00:00Z","releases":[{
            "version":"5.0.0","channel":"stable","url":"$url/jar","sha256":"${"a".repeat(64)}","size":1,"notes":"",
            "requires":{"java":17,"servers":[],"mc":"*"},"rollout":{"percent":100,"paused":false}
        }],"badVersions":[],"minSafeVersion":null}"""
        val key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val signature = Signature.getInstance("Ed25519").run {
            initSign(key.private)
            update(manifest.toByteArray())
            Base64.getEncoder().encodeToString(sign())
        }
        val body = Gson().toJson(mapOf("manifest" to manifest, "signatures" to listOf(mapOf("keyId" to "dev-local", "signature" to signature)))).toByteArray()
        server.createContext("/v4/self") {
            it.sendResponseHeaders(200, body.size.toLong())
            it.responseBody.use { stream -> stream.write(body) }
        }
        server.start()
        val keyBefore = System.setProperty("pluginportal.devKey", Base64.getEncoder().encodeToString(key.public.encoded))
        val apiBefore = System.setProperty("pluginportal.apiUrl", url)
        try {
            val offered = text(console("pp info"))
            assertTrue("5.0.0" in offered, offered)
            failed.writeText("5.0.0")
            val info = text(console("pp info"))
            assertFalse("5.0.0" in info, info)
        } finally {
            server.stop(0)
            failed.delete()
            File(state, "manifest-updated-dev").delete()
            System.setProperty("pluginportal.apiUrl", apiBefore)
            if (keyBefore == null) System.clearProperty("pluginportal.devKey") else System.setProperty("pluginportal.devKey", keyBefore)
        }
    }
}
