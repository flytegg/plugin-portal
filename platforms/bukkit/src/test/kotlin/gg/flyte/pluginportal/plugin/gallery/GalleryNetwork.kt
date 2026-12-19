package gg.flyte.pluginportal.plugin.gallery

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import gg.flyte.pluginportal.plugin.network.ResultWatch
import gg.flyte.pluginportal.plugin.network.ServerTargets
import gg.flyte.pluginportal.plugin.network.TargetSource

/**
 * A proxy (controller) and three linked servers, with the inventories nodes report. A submitted operation
 * is answered at once, so its results arrive in chat, unless [answer] is false.
 */
class GalleryNetwork : TargetSource {
    private fun plugin(name: String, version: String, latest: String? = null, state: String = "running", id: String? = name.lowercase()) =
        """{"name":"$name","version":"$version","state":"$state"${latest?.let { ""","latestVersion":"$it"""" } ?: ""}${id?.let { ""","platform":"MODRINTH","id":"$it"""" } ?: ""}}"""
    private fun node(id: String, name: String, platform: String, writes: Boolean, online: Boolean, vararg plugins: String, restart: Boolean = false) =
        """{"id":"$id","name":"$name","platform":"$platform","role":"${if (platform == "velocity") "controller" else "node"}","online":$online,"revoked":false,
           "inventory":{"remoteControl":$writes,"restartRequired":$restart,"plugins":[${plugins.joinToString(",")}]}}"""
    val ids = mapOf("proxy" to "9a3f2d8e-5b7c-4c1e-8a04-6f1c2a9e4b7d", "lobby" to "6f1c2a9e-4b7d-4c1e-9a3f-2d8e5b7c1a04",
        "survival" to "2d8e5b7c-1a04-4f1c-8a9e-4b7d9a3f6c1e", "creative" to "4b7d9a3f-6c1e-4d8e-8b5c-7a1f2c3d4e5f")
    private val network = JsonParser.parseString("""{"nodes":[
        ${node(ids.getValue("proxy"), "proxy", "velocity", false, true,
            plugin("LuckPerms", "v5.5.71-velocity"), plugin("ViaVersion", "5.2.1"), plugin("PluginPortal", "4.0.0-beta.2", id = null))},
        ${node(ids.getValue("lobby"), "lobby", "bukkit", true, true,
            plugin("LuckPerms", "5.4.150", "5.5.0"), plugin("ViaVersion", "5.2.1"), plugin("PlaceholderAPI", "2.11.6"),
            plugin("EssentialsX", "2.21.0"), plugin("WorldEdit", "7.3.0", "7.3.9"), plugin("RegionSync", "1.0.0"), plugin("PluginPortal", "4.0.0-beta.2", id = null))},
        ${node(ids.getValue("survival"), "survival", "bukkit", true, true,
            plugin("LuckPerms", "5.4.150", "5.5.0"), plugin("ViaVersion", "5.0.0", "5.2.1"), plugin("PlaceholderAPI", "2.11.6"),
            plugin("EssentialsX", "2.20.1"), plugin("WorldEdit", "7.3.0", "7.3.9"), plugin("CoreProtect", "22.4"),
            plugin("Multiverse-Core", "5.0.1", state = "staged-install"), plugin("PluginPortal", "4.0.0-beta.2", id = null), restart = true)},
        ${node(ids.getValue("creative"), "creative", "bukkit", false, false,
            plugin("LuckPerms", "5.4.150", "5.5.0"), plugin("WorldEdit", "7.3.9"), plugin("PlotSquared", "7.4.0"), plugin("PluginPortal", "4.0.0-beta.1", id = null))}],
        "operations":[]}""").asJsonObject
    @Volatile var answer = true

    private fun online(id: String) = network.getAsJsonArray("nodes").map { it.asJsonObject }
        .first { it.get("id").asString == id }.get("online").asBoolean

    fun use() {
        ServerTargets.targets = this
        ResultWatch.delaysMillis = listOf(300L, 300L, 300L)
    }

    override val nodeId = ids.getValue("proxy")
    override val role = "controller"
    override val commandName = "ppv"
    override fun state() = synchronized(this) { network.deepCopy() }
    override fun cachedState() = state()
    override val backends = emptyList<gg.flyte.pluginportal.common.runtime.ProxyBackend>()
    override fun submit(targets: List<String>, action: JsonObject): JsonObject = synchronized(this) {
        val id = java.util.UUID.nameUUIDFromBytes(action.toString().toByteArray()).toString()
        fun results(final: Boolean) = JsonObject().apply { targets.forEach { target -> add(target, JsonObject().apply {
            val name = ids.entries.first { it.value == target }.key
            when {
                // The API skips offline targets at once instead of queueing work for them.
                !online(target) -> { addProperty("status", "skipped"); addProperty("message", "Server was offline") }
                !final -> addProperty("status", "pending")
                action.get("kind").asString == "inventory" -> addProperty("status", "succeeded")
                name == "survival" && action.get("id")?.asString == "luckperms" -> { addProperty("status", "failed"); addProperty("message", "Plugin is excluded from updates") }
                else -> { addProperty("status", "staged"); addProperty("message", "Files changed; restart this node to apply the change.") }
            }
        }) } }
        network.getAsJsonArray("operations").add(JsonObject().apply {
            addProperty("id", id); add("action", action); add("results", results(answer))
        })
        JsonObject().apply { addProperty("id", id); add("results", results(false)) }
    }
}
