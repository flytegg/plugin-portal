package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import gg.flyte.pluginportal.common.runtime.ListenAddress
import gg.flyte.pluginportal.common.runtime.ProxyBackend
import gg.flyte.pluginportal.plugin.PortalApplication

/** What target completion and resolution read: this node's link, the network state, and velocity.toml. */
interface TargetSource {
    val nodeId: String?
    val role: String?
    /** "pp" on a server, "ppv" on a proxy. */
    val commandName: String
    /** Current network state; waits for the API. */
    fun state(): JsonObject
    /** Recent network state, or null; never waits. */
    fun cachedState(): JsonObject?
    val backends: List<ProxyBackend>
    /** Sends [action] to [targets] and returns the new operation; waits for the API. */
    fun submit(targets: List<String>, action: JsonObject): JsonObject
}

object LiveTargetSource : TargetSource {
    override val nodeId get() = PortalApplication.network.nodeId
    override val role get() = PortalApplication.network.role
    override val commandName get() = PortalApplication.runtime.commandName
    override fun state() = PortalApplication.network.state()
    override fun cachedState() = PortalApplication.network.cachedState()
    override val backends get() = PortalApplication.runtime.backends
    override fun submit(targets: List<String>, action: JsonObject) = PortalApplication.network.submit(targets, action)
}

/**
 * Pairs velocity.toml entries with linked nodes by address, the same rule as the API's
 * `matchBackends` (packages/shared/src/network-backends.ts). Pairing never links or controls a server.
 */
internal object BackendMatch {
    private const val DEFAULT_PORT = 25565
    private val localHosts = setOf("", "127.0.0.1", "localhost", "::1", "0.0.0.0", "::")
    private val bracketed = Regex("""^\[([^\]]*)\](?::(\d+))?$""")

    /** Loopback, wildcard and empty hosts can stand for any address on the machine. */
    fun isLocalHost(host: String?) = host.orEmpty().trim().lowercase() in localHosts

    /** "host:port", "[::1]:port", or a bare host on 25565. */
    fun parse(address: String): ListenAddress? {
        val value = address.trim()
        var host = value
        var port: String? = null
        val match = bracketed.find(value)
        if (match != null) { host = match.groupValues[1]; port = match.groups[2]?.value }
        else if (value.startsWith("[")) return null
        else if (value.split(":").size == 2) value.split(":").let { host = it[0]; port = it[1] }
        val parsed = port?.let { if (Regex("""^\d{1,5}$""").matches(it)) it.toInt() else return null } ?: DEFAULT_PORT
        return if (parsed in 1..65535) ListenAddress(host, parsed) else null
    }

    /** Equal ports, and equal hosts (any case) or either host loopback, wildcard or empty. */
    fun matches(a: ListenAddress, b: ListenAddress): Boolean {
        if (a.port != b.port) return false
        if (isLocalHost(a.host) || isLocalHost(b.host)) return true
        return a.host.trim().equals(b.host.trim(), ignoreCase = true)
    }

    /**
     * Each backend with its node when the pairing is one-to-one: the backend matches exactly one node
     * and that node matches no other backend. Otherwise null.
     */
    fun match(backends: List<ProxyBackend>, nodes: List<JsonObject>): List<Pair<ProxyBackend, JsonObject?>> {
        val candidates = backends.map { backend ->
            val address = parse(backend.address)
            if (address == null) emptyList() else nodes.filter { node -> node.listen()?.let { matches(address, it) } == true }
        }
        val backendsPerNode = candidates.flatten().groupingBy { it }.eachCount()
        return backends.zip(candidates) { backend, matches ->
            backend to matches.singleOrNull()?.takeIf { backendsPerNode[it] == 1 }
        }
    }

    private fun JsonObject.listen(): ListenAddress? {
        val listen = getAsJsonObject("inventory")?.get("listen")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val port = listen.get("port")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: return null
        return ListenAddress(listen.get("host")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty(), port)
    }
}

/** Linked nodes plus this proxy's velocity.toml entries, for choosing `--server` targets. */
internal class NetworkTargets(state: JsonObject, selfId: String?, backends: List<ProxyBackend>) {
    val nodes: List<JsonObject> = state.getAsJsonArray("nodes")?.map { it.asJsonObject }?.filter { it.get("revoked")?.asBoolean != true }.orEmpty()
    private val matched = BackendMatch.match(backends, nodes.filter { it.id != selfId })

    /** velocity.toml names for linked nodes that the network knows by another name. */
    private val aliases: Map<String, JsonObject> = matched.mapNotNull { (backend, node) ->
        node?.takeIf { !it.name.equals(backend.name, ignoreCase = true) }?.let { backend.name.lowercase() to it }
    }.toMap()

    /** velocity.toml entries with no linked node; a name already linked is not repeated. */
    val unlinked: List<String> = matched.filter { it.second == null }.map { it.first.name }
        .filter { name -> nodes.none { it.name.equals(name, true) } }
        .distinctBy { it.lowercase() }

    fun completionNames(): List<String> = (nodes.flatMap { listOf(it.name, it.id) } + unlinked).distinct()

    fun select(names: List<String>): List<JsonObject> {
        val selected = names.map { name ->
            val matches = nodes.filter { it.id.equals(name, true) || it.name.equals(name, true) }
                .ifEmpty { listOfNotNull(aliases[name.lowercase()]) }
            if (matches.isEmpty() && unlinked.any { it.equals(name, true) }) throw UnlinkedBackendException(name)
            require(matches.isNotEmpty()) { "Server '$name' was not found. Use /pp servers." }
            require(matches.size == 1) { "More than one server is named '$name'. Use its UUID from /pp servers." }
            matches.single()
        }
        require(selected.map { it.id }.distinct().size == selected.size) { "A server was selected more than once." }
        return selected
    }

    private val JsonObject.id get() = get("id").asString
    private val JsonObject.name get() = get("name").asString
}

/** The proxy lists this server in velocity.toml, but the server never linked itself. */
class UnlinkedBackendException(val name: String) : IllegalArgumentException(
    "$name is in your Velocity config but isn't linked. Run /pp link in that server's console.")
