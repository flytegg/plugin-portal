package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.logging.logText
import gg.flyte.pluginportal.common.runtime.ListenAddress
import gg.flyte.pluginportal.common.runtime.LoggedScheduledExecutor
import gg.flyte.pluginportal.common.runtime.PluginInventory
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import gg.flyte.pluginportal.common.runtime.ProxyBackend
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.GSON
import gg.flyte.pluginportal.common.util.HttpInfo
import gg.flyte.pluginportal.common.util.PortalHttp
import gg.flyte.pluginportal.common.util.PortalHttp.postJson
import java.net.URI
import java.time.Duration
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** The API owns authorization. This client only receives operations for its own node. */
class NetworkClient(private val runtime: PortalRuntime) : AutoCloseable {
    private val transport = PortalHttp.newClient(Duration.ofSeconds(10), followRedirects = false)
    private val scheduler = LoggedScheduledExecutor(1, "PluginPortal-network-link") { runtime.logger }
        .apply { removeOnCancelPolicy = true }
    private val operations = java.util.concurrent.ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue(32),
        { Thread(it, "PluginPortal-network-operation").apply { isDaemon = true } })
    private val closed = AtomicBoolean(false)
    private val store = NetworkStateStore(runtime.dataFolder)
    private val clock = ServerClock({ runtime.logger.warning(it) })
    private val link = NetworkLink({ route, body -> request(route, body, authenticated = false) },
        { delay, task -> scheduler.schedule(task, delay, TimeUnit.MILLISECONDS) }, clock = clock::now, warn = runtime.logger::warning)
    private val executor = NetworkOperationExecutor(runtime, store, { nodeId }, { closed.get() },
        { inventory() }, { id, result -> sendResult(id, result) }, { publishInventory() }, now = clock::now)
    @Volatile private var identity: JsonObject? = null
    @Volatile private var socket: PortalHttp.TextSocket? = null
    @Volatile var status: String = "Not linked"
        private set
    @Volatile var lastError: String? = null
        private set
    val connectionState get() = when (status) {
        "Connected" -> "connected"
        "Connecting", "Linked; connecting" -> "connecting"
        else -> "offline"
    }
    private var retrySeconds = 2L
    /** The last connection problem logged; a retry that fails the same way stays quiet. */
    @Volatile private var loggedError: String? = null
    private val generation = AtomicLong(0)
    private data class CachedState(val nodeId: String, val receivedAt: Long, val value: JsonObject)
    @Volatile private var cachedState: CachedState? = null
    private val refreshingState = AtomicBoolean(false)
    @Volatile private var ready = false
    val isStopped get() = operations.isTerminated
    val nodeId get() = identity?.get("nodeId")?.asString
    val networkId get() = identity?.get("networkId")?.asString
    val networkName get() = identityLabel("networkName")
    val ownerName get() = identityLabel("ownerName") ?: identityLabel("ownerId")
    val identityName get() = identityLabel("name")
    private fun identityLabel(key: String) = identity?.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString?.filterNot(Char::isISOControl)?.take(120)?.takeIf { it.isNotBlank() }
    val role get() = identity?.get("role")?.asString
    private val platform get() = when {
        ServerType.VELOCITY in runtime.serverTypes -> "velocity"
        ServerType.SPONGE in runtime.serverTypes -> "sponge"
        else -> "bukkit"
    }

    fun start() {
        try {
            executor.load()
            identity = store.readIdentity()
            if (identity != null) scheduler.execute { connect() }
        } catch (failure: Exception) {
            status = "Network files could not be loaded; linking is disabled until they are repaired"
            lastError = status
            runtime.logger.warning("$status (${failure.logText()})")
            ready = false
            return
        }
        ready = true
    }

    /** A link request waiting for approval on the website, or null. */
    internal val pendingLink get() = link.current

    /**
     * Asks the API for a link code, or returns the one already waiting. Blocks on HTTP, so call it off the
     * server thread. [onOutcome] runs on the network thread once the website approves or denies, or the code expires.
     */
    @Synchronized internal fun startLink(name: String?, onOutcome: (NetworkLink.Outcome) -> Unit): NetworkLink.Pending {
        check(ready && !closed.get()) { "Network client is unavailable" }
        check(identity == null) { "Already linked. Run unlink first, then revoke the old server in the dashboard." }
        val body = jsonObject(
            "name" to (name?.filterNot(Char::isISOControl)?.trim()?.take(80)?.takeIf { it.isNotEmpty() } ?: defaultName()),
            "platform" to platform,
            // A proxy has no Minecraft version; it reports its own.
            "minecraftVersion" to runtime.server.minecraftVersion.ifBlank { runtime.server.version }.take(120).ifBlank { "unknown" },
            "pluginVersion" to runtime.description.version.take(120).ifBlank { "unknown" },
        )
        return link.start(body) { outcome ->
            val result = if (outcome is NetworkLink.Outcome.Approved) try { completeLink(outcome.identity); outcome }
                catch (failure: Exception) {
                    runtime.logger.warning("Saving the approved network link failed: ${failure.logText()}")
                    NetworkLink.Outcome.Failed("The link response was invalid")
                }
                else outcome
            onOutcome(result)
        }
    }

    fun cancelLink() = link.cancel()

    @Synchronized private fun completeLink(response: JsonObject) {
        check(ready && !closed.get() && identity == null) { "Network client is unavailable or already linked" }
        require(Regex("^ppn_[A-Za-z0-9_-]{43}$").matches(response.get("credential").asString))
        require(validId(response.get("nodeId").asString) && validId(response.get("networkId").asString))
        // Trust follows platform: only a proxy may be a controller.
        require(response.get("role").asString == if (platform == "velocity") "controller" else "node")
        val saved = JsonObject()
        for (key in listOf("networkId", "nodeId", "role", "credential", "name", "networkName", "ownerId", "ownerName"))
            response.get(key)?.takeIf { it.isJsonPrimitive }?.let { saved.add(key, it) }
        Config.setRemoteWrites(false)
        store.saveIdentity(saved)
        identity = saved
        lastError = null
        status = "Linked; connecting"
        scheduler.execute { connect() }
    }

    /** The server's folder name, such as "survival" for /srv/survival/plugins/PluginPortal. */
    private fun defaultName(): String = runtime.dataFolder.absoluteFile.parentFile?.parentFile?.name
        ?.filterNot(Char::isISOControl)?.trim()?.take(80)?.takeIf { it.isNotEmpty() && it != "." }
        ?: if (platform == "velocity") "proxy" else "server"

    /** Tells the API this node left, best effort, then removes the local link. Blocks on HTTP. */
    @Synchronized fun leave(): Unlink {
        generation.incrementAndGet()
        Config.setRemoteWrites(false)
        link.cancel()
        // Offline, or an older API without this route: the local unlink still happens.
        val result = when {
            identity == null -> Unlink.NOT_LINKED
            else -> runCatching { request("unlink", JsonObject()) }.fold({ Unlink.DISCONNECTED }) {
                runtime.logger.warning("Telling the network service about the unlink failed (${it.logText()}); unlinked locally only.")
                Unlink.LOCAL_ONLY
            }
        }
        identity = null
        socket?.close(1000, "Local disconnect")
        socket = null
        store.deleteIdentity()
        lastError = null
        status = "Not linked"
        return result
    }

    enum class Unlink { NOT_LINKED, DISCONNECTED, LOCAL_ONLY }

    fun state(): JsonObject {
        val id = nodeId
        val response = request("state")
        if (id != null && nodeId == id) cachedState = CachedState(id, System.nanoTime(), response.deepCopy())
        return response
    }

    /** The last network state for completion, up to 30 seconds old; never waits for the API. */
    fun cachedState(): JsonObject? {
        val id = nodeId ?: return null
        if (role != "controller" || closed.get()) return null
        val cached = cachedState?.takeIf { it.nodeId == id }
        val age = cached?.let { System.nanoTime() - it.receivedAt } ?: Long.MAX_VALUE
        // Bukkit completion is synchronous; refresh without blocking its server thread.
        if (age > TimeUnit.SECONDS.toNanos(10) && refreshingState.compareAndSet(false, true)) {
            runtime.executor.execute {
                try { state() } catch (_: Exception) { cachedState = null }
                finally { refreshingState.set(false) }
            }
        }
        return cached?.takeIf { age <= TimeUnit.SECONDS.toNanos(30) }?.value
    }
    fun submit(targets: List<String>, action: JsonObject): JsonObject {
        check(role == "controller") { "This node is not a controller" }
        require(targets.isNotEmpty() && targets.size <= 100 && targets.distinct().size == targets.size && targets.all(::validId)) { "Use 1 to 100 unique node IDs" }
        val input = JsonObject().apply {
            addProperty("id", UUID.randomUUID().toString())
            add("targets", GSON.toJsonTree(targets))
            add("action", action)
        }
        return request("operations", input)
    }

    private fun notLinked(): String {
        val self = if (platform == "velocity") "proxy" else "server"
        return "This $self isn't linked. Run /${runtime.commandName} link in its console."
    }

    private fun request(route: String, data: JsonObject? = null, authenticated: Boolean = true): JsonObject {
        val base = HttpInfo.getApiBaseUrl().trimEnd('/')
        val builder = PortalHttp.request("$base/network/node/$route", Duration.ofSeconds(30))
        if (authenticated) builder.header("Authorization", "Bearer ${identity?.get("credential")?.asString ?: error(notLinked())}")
        if (data != null || route == "connect") builder.postJson(data?.toString() ?: "{}")
        val response = try { PortalHttp.send(builder.build(), transport, maxBodyBytes = 2 * 1024 * 1024L) }
            catch (_: PortalHttp.ResponseTooLargeException) { error("Network response too large") }
        if (!response.isSuccessful) throw NetworkLink.RequestException(response.code, when (response.code) {
            401 -> "Server credential is invalid or revoked"
            403 -> "This action requires current account access, a controller role, and console write approval on each target"
            400 -> "The network service rejected the request; check the plugin version and target servers"
            429 -> "Network service rate or capacity limit reached"
            else -> "Network service request failed (${response.code}); try again later"
        })
        return JsonParser.parseString(response.body).asJsonObject.also { if (route in timedRoutes) clock.observe(it) }
    }

    private fun connect() {
        if (closed.get() || identity == null) return
        val current = generation.incrementAndGet()
        try {
            status = "Connecting"
            val session = request("connect")
            if (closed.get() || current != generation.get() || identity == null) return
            check(session.get("nodeId").asString == nodeId && session.get("networkId").asString == identity?.get("networkId")?.asString)
            val url = session.get("websocketUrl").asString
            require(isSafeRelayUrl(url)) { "Unsafe relay URL" }
            val expiresAt = session.get("expiresAt").asLong
            require(expiresAt > clock.now() && expiresAt <= clock.now() + 310_000)
            socket?.close(1000, "Session renewed")
            socket = PortalHttp.openWebSocket(url, mapOf("Authorization" to "Bearer ${session.get("ticket").asString}"), object : PortalHttp.TextListener {
                override fun onOpen(webSocket: PortalHttp.TextSocket) {
                    if (closed.get() || current != generation.get()) { webSocket.close(1000, "Superseded"); return }
                    retrySeconds = 2
                    lastError = null
                    status = "Connected"
                    if (loggedError != null) runtime.logger.info("Network connection restored.")
                    loggedError = null
                    publishInventory(webSocket)
                }
                override fun onMessage(webSocket: PortalHttp.TextSocket, text: String) {
                    if (current != generation.get() || closed.get()) return
                    if (text == "pong") return
                    if (text.toByteArray().size > 256 * 1024) { webSocket.close(1008, "Message too large"); return }
                    try {
                        val message = JsonParser.parseString(text).asJsonObject
                        require(message.get("v").asInt == 1)
                        when (message.get("type").asString) {
                            "ready" -> require(message.get("nodeId").asString == nodeId)
                            "operation" -> {
                                clock.observe(message)
                                val operation = message.getAsJsonObject("operation").deepCopy()
                                val expectedNodeId = nodeId ?: return
                                try { operations.execute { executor.execute(operation, expectedNodeId) } }
                                catch (_: java.util.concurrent.RejectedExecutionException) {
                                    operation.get("id")?.asString?.takeIf(::validId)?.let { sendResult(it, result("failed", "Node operation queue is full; submit a new operation later.")) }
                                }
                            }
                            else -> error("Invalid message")
                        }
                    } catch (failure: Exception) {
                        runtime.logger.warning("Dropped an invalid relay message: ${failure.logText()}")
                        webSocket.close(1008, "Invalid relay message")
                    }
                }
                override fun onClosed(webSocket: PortalHttp.TextSocket, code: Int, reason: String) =
                    reconnect(current, "Connection closed; retrying", "code $code${reason.takeIf { it.isNotBlank() }?.let { ", $it" } ?: ""}")
                override fun onFailure(webSocket: PortalHttp.TextSocket, error: Throwable) = reconnect(current, "Relay connection failed; retrying", error.logText())
            }, transport)
            scheduler.schedule({ if (current == generation.get()) connect() }, maxOf(1, expiresAt - clock.now() - 60_000), TimeUnit.MILLISECONDS)
            scheduler.schedule({ if (current == generation.get()) heartbeat(current) }, 30, TimeUnit.SECONDS)
        } catch (failure: Exception) {
            if (failure is NetworkLink.RequestException) reconnect(current, failure.message!!, "HTTP ${failure.status}")
            else reconnect(current, "Could not connect to the network service; retrying", failure.logText())
        }
    }
    private fun heartbeat(current: Long) {
        if (closed.get() || current != generation.get()) return
        socket?.send("ping")
        publishInventory()
        scheduler.schedule({ heartbeat(current) }, 30, TimeUnit.SECONDS)
    }
    private fun reconnect(current: Long, error: String, cause: String) {
        if (closed.get() || !generation.compareAndSet(current, current + 1)) return
        val line = "Network connection: $error ($cause)"
        if (line != loggedError) runtime.logger.warning(line)
        loggedError = line
        lastError = error
        status = "Disconnected; retrying"
        // Fence duplicate failure/close callbacks so each session schedules one retry.
        val retryGeneration = current + 1
        val delay = retrySeconds + java.util.concurrent.ThreadLocalRandom.current().nextLong(0, 3)
        retrySeconds = minOf(60, retrySeconds * 2)
        scheduler.schedule({ if (retryGeneration == generation.get()) connect() }, delay, TimeUnit.SECONDS)
    }

    private fun inventory() = inventory(runtime, platform, Config.allowsRemoteWrites(), System.currentTimeMillis(), runtime.inventory.snapshot())
    private fun publishInventory(target: PortalHttp.TextSocket? = socket) { target?.send(JsonObject().apply { addProperty("v", 1); addProperty("type", "inventory"); add("inventory", inventory()) }.toString()) }
    fun refreshInventory() = publishInventory()
    private fun sendResult(id: String, result: JsonObject) { socket?.send(JsonObject().apply { addProperty("v", 1); addProperty("type", "result"); addProperty("id", id); add("result", result) }.toString()) }
    private fun result(status: String, message: String? = null) = JsonObject().apply { addProperty("status", status); message?.let { addProperty("message", it.take(500)) } }
    private fun validId(value: String) = NetworkStateStore.validId(value)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        generation.incrementAndGet()
        status = "Offline"
        socket?.close(1000, "Node stopping")
        scheduler.shutdownNow()
        operations.shutdown()
        if (!operations.awaitTermination(15, TimeUnit.SECONDS)) operations.shutdownNow()
    }
    companion object {
        /** Routes whose responses may carry `serverTime`. */
        private val timedRoutes = setOf("link", "link/poll", "connect")

        fun jsonObject(vararg values: Pair<String, String>) = JsonObject().apply { values.forEach { (key, value) -> addProperty(key, value) } }

        /**
         * Adds `listen` and `backends` within the API's limits; one value over a limit rejects the
         * whole inventory, so entries that do not fit are left out.
         */
        /** The inventory frame body the API parses with InventorySchema. */
        internal fun inventory(runtime: PortalRuntime, platform: String, remoteControl: Boolean, observedAt: Long, snapshot: PluginInventory.Snapshot) = JsonObject().apply {
            addProperty("platform", platform)
            addProperty("pluginVersion", runtime.description.version.take(120))
            // A proxy has no Minecraft version; it reports its own, as the link request does.
            addProperty("minecraftVersion", runtime.server.minecraftVersion.ifBlank { runtime.server.version }.take(120))
            addProperty("remoteControl", remoteControl)
            addProperty("observedAt", observedAt)
            addProperty("restartRequired", snapshot.restartRequired)
            add("plugins", GSON.toJsonTree(snapshot.plugins.take(500).map { it.json() }))
            addAddresses(this, runtime.listen, runtime.backends)
        }

        internal fun addAddresses(inventory: JsonObject, listen: ListenAddress?, backends: List<ProxyBackend>) {
            if (listen != null && listen.port in 1..65535) inventory.add("listen", JsonObject().apply {
                listen.host.trim().takeIf { it.isNotEmpty() && it.length <= 120 }?.let { addProperty("host", it) }
                addProperty("port", listen.port)
            })
            val reported = backends.filter { it.name.length <= 80 && it.address.length <= 255 }.take(200)
            if (reported.isNotEmpty()) inventory.add("backends", GSON.toJsonTree(reported.map { jsonObject("name" to it.name, "address" to it.address) }))
        }

        /** Relays must use wss; plain ws is allowed only for local development hosts. */
        internal fun isSafeRelayUrl(url: String, development: Boolean = System.getProperty("pluginportal.dev", "false").toBoolean()): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            return uri.userInfo == null && uri.query == null && uri.fragment == null &&
                (uri.scheme == "wss" || (development && uri.scheme == "ws" && uri.host in setOf("localhost", "127.0.0.1", "host.docker.internal")))
        }
    }
}
