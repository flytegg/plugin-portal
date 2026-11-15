package gg.flyte.pluginportal.plugin.gallery

import com.google.gson.JsonObject
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import gg.flyte.pluginportal.common.EntryIdMap
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.util.GSON
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.imageio.ImageIO
import kotlin.concurrent.thread

/**
 * A loopback stand-in for the Plugin Portal API, so gallery scenarios run the real command code
 * without leaving the machine. [plugins] is read on every request, so fixtures can depend on the
 * running server's type and Minecraft version.
 */
/** Required dependencies written into fake JARs, as the real plugins declare them in plugin.yml. */
private val JAR_DEPENDENCIES = mapOf(
    "Multiverse-Portals" to listOf("Multiverse-Core"),
    "Multiverse-Inventories" to listOf("Multiverse-Core"),
    "WorldGuard" to listOf("WorldEdit"),
)

class FakePortalApi(private val plugins: () -> List<Plugin>) : AutoCloseable {
    private val http = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val relay = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val url get() = "http://127.0.0.1:${http.address.port}"
    val relayUrl get() = "ws://127.0.0.1:${relay.localPort}/relay"

    @Volatile var validKey = ""
    @Volatile var networkState: JsonObject = JsonObject()
    @Volatile var identity: JsonObject? = null
    /** Every request path, in arrival order, so tests can prove a call did or did not happen. */
    val requests = java.util.concurrent.ConcurrentLinkedQueue<String>()

    init {
        http.createContext("/") { exchange ->
            try { route(exchange) } catch (failure: Exception) { exchange.reply(500, """{"message":"${failure.message}"}""") }
        }
        http.start()
        thread(isDaemon = true, name = "gallery-relay") { acceptRelays() }
    }

    private fun route(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        requests += path
        val query = exchange.requestURI.rawQuery.orEmpty().split('&').filter { it.contains('=') }
            .associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
        val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
        when {
            path == "/plugins" -> {
                val prefix = query["prefix"].orEmpty()
                val platform = query["platform"]
                val matches = plugins().filter { it.name.contains(prefix, ignoreCase = true) }
                    .filter { plugin -> platform == null || plugin.platforms.asList().any { it.platform.name.equals(platform, true) } }
                exchange.json(mapOf("plugins" to matches, "pagination" to page(matches.size)))
            }
            path == "/plugins/platformids" -> {
                val ids = GSON.fromJson(body, Array<PlatformId>::class.java)
                exchange.json(plugins().filter { plugin -> ids.any { it.matches(plugin) } })
            }
            path == "/plugins/ids" -> {
                val entries = GSON.fromJson(body, EntryIdMap::class.java)
                val wanted = entries.modrinth + entries.hangar + entries.spigotmc + entries.polymart
                exchange.json(wanted.associateWith { id -> plugins().firstOrNull { it.platforms.byEntryId(id) != null } })
            }
            path.startsWith("/versions/platform/") -> {
                val (platform, id) = path.removePrefix("/versions/platform/").split('/', limit = 2)
                val versions = plugins().firstNotNullOfOrNull { plugin ->
                    plugin.platforms.asList().firstOrNull { it.platform.name.equals(platform, true) && it.platformId == id }
                }?.versions ?: return exchange.reply(404, "{}")
                exchange.json(mapOf("versions" to versions, "pagination" to page(versions.size)))
            }
            path == "/versions/check-update" -> exchange.json(mapOf(
                "updateAvailable" to true,
                "current" to mapOf("version" to query["current"], "channel" to "stable"),
                "latest" to mapOf("version" to SELF_UPDATE_VERSION, "channel" to "stable", "downloadUrl" to "$url/missing.jar", "changelog" to null),
            ))
            path == "/premium/validate" -> {
                val valid = validKey.isNotEmpty() && exchange.requestHeaders.getFirst("x-api-key") == validKey
                exchange.json(mapOf("valid" to valid, "message" to if (valid) null else "This key is not valid for premium features."))
            }
            path == "/support/diagnostics/upload" -> exchange.json(mapOf("success" to true, "bundleId" to "sb_7f3a9c21", "expiresAt" to "2026-11-17T12:00:00Z"))
            path == "/network/node/state" -> exchange.json(networkState)
            path == "/network/node/connect" -> {
                val id = identity ?: return exchange.reply(401, "{}")
                exchange.json(mapOf(
                    "nodeId" to id.get("nodeId").asString, "networkId" to id.get("networkId").asString,
                    "websocketUrl" to relayUrl, "ticket" to "gallery-ticket", "expiresAt" to System.currentTimeMillis() + 300_000,
                ))
            }
            path.startsWith("/icons/") -> exchange.bytes("image/png", icon(path.removePrefix("/icons/").removeSuffix(".png")))
            path.startsWith("/files/") && path.endsWith(".jar") -> {
                val (name, version) = path.removePrefix("/files/").removeSuffix(".jar").split('/', limit = 2)
                exchange.bytes("application/java-archive", pluginJar(name, version))
            }
            else -> exchange.reply(404, "{}")
        }
    }

    private fun page(total: Int) = mapOf("total" to total, "limit" to 500, "offset" to 0, "hasMore" to false)

    private fun HttpExchange.json(value: Any?) = reply(200, GSON.toJson(value))
    private fun HttpExchange.reply(code: Int, text: String) = bytes("application/json", text.toByteArray(), code)
    private fun HttpExchange.bytes(type: String, data: ByteArray, code: Int = 200) {
        responseHeaders.add("Content-Type", type)
        sendResponseHeaders(code, data.size.toLong())
        responseBody.use { it.write(data) }
    }

    /** A plain colour icon per plugin, so /pp view draws its pixel image without fetching a real one. */
    private fun icon(seed: String): ByteArray {
        val image = BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB)
        val hue = (seed.hashCode() and 0xFFFF) / 65535f
        for (x in 0 until 64) for (y in 0 until 64) {
            val inside = (x - 32) * (x - 32) + (y - 32) * (y - 32) < 26 * 26
            image.setRGB(x, y, if (inside) Color.HSBtoRGB(hue, 0.65f, 0.55f + y / 160f) else Color.HSBtoRGB(hue, 0.25f, 0.18f))
        }
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    private fun pluginJar(name: String, version: String): ByteArray = ByteArrayOutputStream().also { bytes ->
        JarOutputStream(bytes).use { jar ->
            jar.putNextEntry(JarEntry("plugin.yml").apply { time = 0 }) // same bytes on every request
            val depend = JAR_DEPENDENCIES[name]?.joinToString(prefix = "depend: [", postfix = "]\n").orEmpty()
            jar.write("name: $name\nversion: $version\nmain: gallery.$name\napi-version: '1.21'\n$depend".toByteArray())
            jar.closeEntry()
        }
    }.toByteArray()

    /** Accepts the WebSocket upgrade and then ignores frames, so a linked node reports Connected. */
    private fun acceptRelays() {
        while (!relay.isClosed) {
            val socket = runCatching { relay.accept() }.getOrNull() ?: return
            thread(isDaemon = true, name = "gallery-relay-client") {
                socket.use {
                    val input = it.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().takeIf { b -> b >= 0 }?.toChar() ?: return@thread)
                    val key = head.lines().firstOrNull { line -> line.startsWith("Sec-WebSocket-Key:", true) }
                        ?.substringAfter(':')?.trim() ?: return@thread
                    val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
                    it.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
                    it.getOutputStream().flush()
                    val buffer = ByteArray(8192)
                    while (input.read(buffer) >= 0) Unit
                }
            }
        }
    }

    override fun close() {
        http.stop(0)
        relay.close()
    }

    companion object {
        const val SELF_UPDATE_VERSION = "4.1.0"
    }
}
