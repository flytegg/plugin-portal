package gg.flyte.pluginportal.plugin.gallery

import com.google.gson.JsonObject
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import gg.flyte.pluginportal.common.types.PlatformPlugin
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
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

/** Plugins whose served JAR is a Velocity plugin (velocity-plugin.json) instead of a Bukkit one. */
private val VELOCITY_PLUGINS = setOf("Velocitab")

class FakePortalApi(private val plugins: () -> List<Plugin>) : AutoCloseable {
    private val http = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val relay = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val url get() = "http://127.0.0.1:${http.address.port}"
    val relayUrl get() = "ws://127.0.0.1:${relay.localPort}/relay"

    @Volatile var validKey = ""
    @Volatile var networkState: JsonObject = JsonObject()
    @Volatile var identity: JsonObject? = null
    /** The last `POST /v4/identify` body, so tests can read what the plugin sent. */
    @Volatile var lastIdentify: com.google.gson.JsonObject? = null

    /** The last `POST /v4/updates` body, so tests can read what the plugin sent. */
    @Volatile var lastUpdates: JsonObject? = null
    /** Serves JARs that differ from the hashes /v4 answers with, as a compromised mirror would. */
    @Volatile var tamperDownloads = false
    /** Answers every search with HTTP 503, as the API does while it is down. */
    @Volatile var searchDown = false
    /** While set, the key check waits for it, as it did while a license vendor was down. */
    @Volatile var premiumHeld: java.util.concurrent.CountDownLatch? = null
    /** Every request path, in arrival order, so tests can prove a call did or did not happen. */
    val requests = java.util.concurrent.ConcurrentLinkedQueue<String>()
    val telemetry = java.util.concurrent.ConcurrentHashMap<String, JsonObject>()
    val authenticatedTelemetry = java.util.concurrent.ConcurrentLinkedQueue<String>()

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
            path == "/v4/search" && searchDown -> exchange.reply(503, """{"message":"down"}""")
            path == "/v4/search" -> {
                val q = query["q"].orEmpty()
                val matches = plugins().filter { it.name.contains(q, ignoreCase = true) && runsOn(it, query["server"]) }
                    .filter { plugin -> query["marketplace"] == null || plugin.platforms.asList().any { it.platform.v4 == query["marketplace"] } }
                    .take(query["limit"]?.toIntOrNull() ?: 20)
                exchange.json(list(path, matches.map(::fullProject)))
            }
            path.startsWith("/v4/projects/") && path.endsWith("/versions") -> {
                val plugin = find(java.net.URLDecoder.decode(path.removePrefix("/v4/projects/").removeSuffix("/versions"), Charsets.UTF_8))
                    ?: return exchange.reply(404, """{"code":"project_not_found","detail":"No plugin matches it.","status":404}""")
                val fit = pick(plugin, query["server"].orEmpty(), query["mc"], query["channel"], null, null, null, excluded(query["exclude"]))
                val skips = fit.skipped.associateBy { it["version"] }
                val versions = plugin.platforms.asList().filter { it.platform.v4 !in excluded(query["exclude"]) }
                    .flatMap { entry -> entry.versions.map { entry to it } }.sortedByDescending { it.second.releasedAt }
                    .distinctBy { it.second.versionNumber }
                exchange.json(list(path, versions.map { (entry, v) -> mapOf(
                    "id" to "ver_${v.versionNumber}", "version" to v.versionNumber, "channel" to v.releaseChannel, "publishedAt" to null,
                    "marketplaces" to listOf(entry.platform.v4), "mc" to "unknown",
                    "skip" to skips[v.versionNumber]?.let { mapOf("why" to it["why"], "override" to it["override"]) },
                ) }))
            }
            path.startsWith("/v4/projects/") -> {
                val plugin = find(java.net.URLDecoder.decode(path.removePrefix("/v4/projects/"), Charsets.UTF_8))
                    ?: return exchange.reply(404, """{"code":"project_not_found","detail":"No plugin matches it.","status":404}""")
                exchange.json(fullProject(plugin))
            }
            path == "/v4/resolve" -> {
                val plugin = find(query["ref"].orEmpty())
                    ?: return exchange.reply(404, """{"code":"project_not_found","detail":"No plugin matches ${query["ref"]}.","status":404}""")
                fun pickFrom(from: String?) = pick(plugin, query["server"].orEmpty(), query["mc"], query["channel"], query["version"], from, query["current"],
                    excluded(query["exclude"]), query["prefer"])
                val result = pickFrom(query["from"])
                // With from, when nothing there fits: the listing elsewhere that fits, as the API names it.
                @Suppress("UNCHECKED_CAST")
                val alternative = if (result.pick != null || query["from"] == null) null else pickFrom(null).pick?.let { other ->
                    mapOf("marketplace" to (other["download"] as Map<String, Any?>)["marketplace"], "version" to other["version"])
                }
                exchange.json(mapOf("project" to ref(plugin), "pick" to result.pick, "reason" to result.reason, "skipped" to result.skipped,
                    "alternative" to alternative, "dependencies" to result.pick?.let { dependencies(plugin.name) }.orEmpty()) +
                    (if (query["current"] != null) mapOf("update" to result.update) else emptyMap()))
            }
            path == "/v4/updates" -> {
                val request = com.google.gson.JsonParser.parseString(body).asJsonObject
                val server = request.get("server").asString
                val mc = request.get("mc")?.asString
                lastUpdates = request
                val exclude = request.getAsJsonArray("exclude")?.map { it.asString }.orEmpty()
                exchange.json(mapOf("plugins" to request.getAsJsonArray("plugins").map { it.asJsonObject }.map { installed ->
                    val current = installed.get("version").asString
                    val plugin = installed.get("ref")?.asString?.let(::find) ?: installed.get("sha256")?.asString?.let { identify(it, exclude)?.first }
                    if (plugin == null) mapOf("project" to null, "current" to current, "update" to null, "sameMajor" to false, "renumbered" to false, "reason" to "not recognised")
                    else {
                        val result = pick(plugin, server, mc, installed.get("channel")?.asString, null, null, current, exclude, installed.get("prefer")?.asString)
                        mapOf("project" to ref(plugin), "current" to current, "update" to result.pick,
                            "sameMajor" to (result.update?.get("sameMajor") ?: false), "renumbered" to false, "reason" to result.reason)
                    }
                }))
            }
            path == "/v4/identify" -> {
                val request = com.google.gson.JsonParser.parseString(body).asJsonObject
                lastIdentify = request
                val exclude = request.getAsJsonArray("exclude")?.map { it.asString }.orEmpty()
                val files = request.getAsJsonArray("files").map { it.asJsonObject }
                exchange.json(mapOf("files" to files.map { file ->
                    val found = file.get("sha256")?.asString?.let { identify(it, exclude) }
                    mapOf(
                        "project" to found?.let { ref(it.first) },
                        "listing" to found?.let { mapOf("marketplace" to it.second.platform.v4, "id" to it.second.platformId) },
                        "version" to found?.let { mapOf("id" to "ver_${it.third}", "number" to it.third) },
                    )
                }))
            }
            path.startsWith("/versions/telemetry/") -> {
                if ("Authorization" in exchange.requestHeaders || "x-api-key" in exchange.requestHeaders) authenticatedTelemetry += path
                telemetry[path.substringAfterLast('/')] = com.google.gson.JsonParser.parseString(body).asJsonObject
                exchange.reply(200, "{}")
            }
            path == "/versions/check-update" -> exchange.json(mapOf(
                "updateAvailable" to true,
                "current" to mapOf("version" to query["current"], "channel" to "stable"),
                "latest" to mapOf("version" to SELF_UPDATE_VERSION, "channel" to "stable", "downloadUrl" to "$url/missing.jar", "changelog" to null),
            ))
            path == "/premium/validate" -> {
                premiumHeld?.await()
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
                exchange.bytes("application/java-archive", pluginJar(name, if (tamperDownloads) "$version-tampered" else version))
            }
            else -> exchange.reply(404, "{}")
        }
    }

    // ---- /v4: the fake answers the way the API does, from [plugins], so the plugin's commands run unchanged ----

    private val MarketplacePlatform.v4 get() = if (this == MarketplacePlatform.SPIGOTMC) "spigot" else name.lowercase()

    /** The API's cursor list; the fake always answers in one page. */
    private fun list(url: String, data: List<Any?>) = mapOf("object" to "list", "url" to url, "data" to data, "hasMore" to false, "nextCursor" to null)

    /** The Project object search and `/v4/projects/{ref}` both return, with full listings. */
    private fun fullProject(plugin: Plugin) = project(plugin) + ("listings" to plugin.platforms.asList().map { entry -> mapOf(
        "marketplace" to entry.platform.v4, "id" to entry.platformId, "name" to plugin.name, "author" to entry.author,
        "url" to entry.webpageURL, "downloads" to entry.downloads, "status" to "downloadable",
        "summary" to entry.description, "icon" to entry.iconURL,
        "followers" to (entry as? gg.flyte.pluginportal.common.types.ModrinthPlatformEntry)?.followers,
        "updatedAt" to entry.lastModified?.toInstant()?.toString(),
    ) })

    private fun ref(plugin: Plugin) = mapOf("id" to "prj_${plugin.id}", "name" to plugin.name)
    private fun project(plugin: Plugin): Map<String, Any?> = ref(plugin) + mapOf(
        "summary" to plugin.sanitisedDescription, "author" to plugin.platforms.best?.author, "icon" to plugin.iconURL,
        "downloads" to plugin.totalDownloads, "servers" to serverTypes(plugin).ifEmpty { listOf("bukkit") },
    )

    /** The server types the fixture's builds declare, as the catalog's `projects.servers`. */
    private fun serverTypes(plugin: Plugin) =
        plugin.platforms.asList().flatMap { it.versions }.flatMap { v -> v.serverTypes.map { it.name.lowercase() } }.distinct().sorted()

    /**
     * Like the catalog search: with [server], only plugins with a build that server accepts. A fixture whose
     * builds declare no server type stands for a plugin with builds for every server.
     */
    private fun runsOn(plugin: Plugin, server: String?) =
        server == null || serverTypes(plugin).let { types -> types.isEmpty() || types.any { it in accepted(server) } }

    /** `prj_<id>`, `marketplace:id`, or a bare name. */
    private fun find(ref: String): Plugin? = plugins().firstOrNull { plugin ->
        ref == "prj_${plugin.id}" || ref.equals(plugin.name, true) ||
            plugin.platforms.asList().any { ref == "${it.platform.v4}:${it.platformId}" }
    }

    /**
     * The plugin, listing and version whose served JAR has [sha256]. Like the API, a listing on a marketplace not in
     * [exclude] wins, then the marketplace order modrinth, hangar, polymart, spigot.
     */
    private fun identify(sha256: String, exclude: List<String> = emptyList()): Triple<Plugin, PlatformPlugin, String>? = plugins().firstNotNullOfOrNull { plugin ->
        val order = listOf("modrinth", "hangar", "polymart", "spigot")
        plugin.platforms.asList()
            .flatMap { entry -> entry.versions.filter { hash("SHA-256", pluginJar(plugin.name, it.versionNumber)) == sha256 }.map { entry to it } }
            .minByOrNull { (entry, _) -> (if (entry.platform.v4 in exclude) order.size else 0) + order.indexOf(entry.platform.v4) }
            ?.let { (entry, version) -> Triple(plugin, entry, version.versionNumber) }
    }

    private fun excluded(value: String?): List<String> = value?.split(',')?.filter(String::isNotBlank).orEmpty()

    /** `depend:` of the served JAR, with the catalog project when one has that name. */
    private fun dependencies(name: String) = JAR_DEPENDENCIES[name].orEmpty().map { dependency ->
        mapOf("name" to dependency, "project" to plugins().firstOrNull { it.name == dependency }?.let(::ref))
    }

    private class Picked(val pick: Map<String, Any?>?, val reason: String, val skipped: List<Map<String, Any?>>, val update: Map<String, Any?>?)

    /** The server types whose builds [server] can load: the API's SERVER_ACCEPTS (apps/api/src/v4/pick.ts). */
    private fun accepted(server: String) = accepts[server.lowercase()] ?: listOf(server.lowercase())
    private val accepts = mapOf(
        "paper" to listOf("paper", "spigot", "bukkit"), "purpur" to listOf("purpur", "paper", "spigot", "bukkit"),
        "pufferfish" to listOf("pufferfish", "paper", "spigot", "bukkit"),
        "spigot" to listOf("spigot", "bukkit"), "bukkit" to listOf("bukkit"), "folia" to listOf("folia"), "velocity" to listOf("velocity"),
        "bungeecord" to listOf("bungeecord", "waterfall"), "waterfall" to listOf("waterfall", "bungeecord"),
    )

    /** A small stand-in for the API's picker: newest first, with the API's skip reasons and override flags. */
    private fun pick(
        plugin: Plugin, server: String, mc: String?, channel: String?, version: String?, from: String?, current: String?,
        exclude: List<String> = emptyList(), prefer: String? = null,
    ): Picked {
        // Newest first; the same version on several marketplaces goes to [prefer], as the API does.
        val entries: List<Pair<PlatformPlugin, Version>> = plugin.platforms.asList()
            .filter { (from == null || it.platform.v4 == from) && it.platform.v4 !in exclude }
            .flatMap { entry -> entry.versions.map { entry to it } }
            .sortedWith(compareByDescending<Pair<PlatformPlugin, Version>> { it.second.releasedAt }.thenBy { it.first.platform.v4 != prefer })
        val running = entries.firstOrNull { it.second.versionNumber == current }?.second
        val skipped = mutableListOf<Pair<Version, Map<String, Any?>>>()
        fun skip(v: Version, why: String, override: String? = null) {
            skipped += v to mapOf("id" to "ver_${v.versionNumber}", "version" to v.versionNumber, "why" to why, "override" to override,
                "prerelease" to !v.releaseChannel.equals("release", true))
        }
        val fits = entries.filter { (_, v) ->
            val types = v.serverTypes.map { it.name.lowercase() }
            when {
                version != null && v.versionNumber != version -> false
                types.isNotEmpty() && types.none { it in accepted(server) } -> false.also { skip(v, "built for ${types.joinToString("/")}, not $server") }
                !v.releaseChannel.equals("release", true) && channel != "beta" && version == null -> false.also { skip(v, v.releaseChannel ?: "prerelease", "--channel beta") }
                mc != null && !v.mcVersions.isNullOrEmpty() && mc !in v.mcVersions!! && !newerThanListed(mc, v.mcVersions!!) && version == null -> false.also { skip(v, "not listed for Minecraft $mc", "--force") }
                else -> true
            }
        }.filter { (_, v) -> current == null || (running?.let { v.releasedAt.after(it.releasedAt) } ?: (v.versionNumber != current)) }
        val chosen = fits.firstOrNull()
        // Like the API: on the stable channel, stable builds' reasons first.
        val newerSkips = skipped.filter { (v, _) ->
            (chosen == null || v.releasedAt.after(chosen.second.releasedAt)) && (running == null || v.releasedAt.after(running.releasedAt)) && v.versionNumber != current
        }.map { it.second }.sortedBy { channel != "beta" && it["prerelease"] == true }
        if (chosen == null) return Picked(null, if (current != null) "up to date" else "no version fits this server", newerSkips, null)

        val (entry, v) = chosen
        val jar = pluginJar(plugin.name, v.versionNumber)
        val source = mapOf("marketplace" to entry.platform.v4, "versionId" to "ver_${v.versionNumber}", "status" to "downloadable",
            "file" to mapOf("url" to v.downloadURL, "fileName" to "${plugin.name}.jar", "size" to null, "sha1" to null,
                "sha256" to hash("SHA-256", jar), "sha512" to hash("SHA-512", jar)))
        val stable = v.releaseChannel.equals("release", true)
        val pick = mapOf("id" to "ver_${v.versionNumber}", "version" to v.versionNumber, "channel" to if (stable) "stable" else v.releaseChannel,
            "publishedAt" to null, "mc" to when {
                mc != null && v.mcVersions.orEmpty().contains(mc) -> "listed"
                mc != null && newerThanListed(mc, v.mcVersions.orEmpty()) -> "likely"
                else -> "unknown"
            },
            "minecraftVersions" to v.mcVersions.orEmpty(), "servers" to v.serverTypes.map { it.name.lowercase() },
            "sources" to listOf(source), "download" to source)
        val update = current?.let { mapOf("sameMajor" to (it.substringBefore('.') == v.versionNumber.substringBefore('.')), "renumbered" to false) }
        val likely = if (pick["mc"] == "likely") ", lists Minecraft up to ${v.mcVersions!!.first()}, not $mc" else ""
        return Picked(pick, "newest ${pick["channel"]} build for $server$likely", newerSkips, update)
    }

    /** Like the API, a server newer than every version a build lists still gets it, as "likely". */
    private fun newerThanListed(mc: String, listed: List<String>): Boolean {
        val parts = { version: String -> version.split('.').map { it.toIntOrNull() ?: 0 } }
        val newer = { a: List<Int>, b: List<Int> -> (0 until maxOf(a.size, b.size)).map { a.getOrElse(it) { 0 } - b.getOrElse(it) { 0 } }.firstOrNull { it != 0 }?.let { it > 0 } ?: false }
        return listed.isNotEmpty() && listed.all { newer(parts(mc), parts(it)) }
    }

    private fun hash(algorithm: String, bytes: ByteArray) = MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }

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

    fun pluginJar(name: String, version: String): ByteArray = ByteArrayOutputStream().also { bytes ->
        JarOutputStream(bytes).use { jar ->
            if (name in VELOCITY_PLUGINS) {
                jar.putNextEntry(JarEntry("velocity-plugin.json").apply { time = 0 }) // same bytes on every request
                jar.write("""{"id":"${name.lowercase()}","name":"$name","version":"$version","main":"gallery.$name"}""".toByteArray())
                jar.closeEntry()
                return@use
            }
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
