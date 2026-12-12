package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.logging.logText
import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.util.GSON_COMPACT
import gg.flyte.pluginportal.common.util.currentServerTypePreference
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Succeeded and failed counts for one kind of change; failures by reason code. */
data class OutcomeCount(val succeeded: Int = 0, val failed: Map<String, Int> = emptyMap()) {
    val failedTotal: Int get() = failed.values.sum()
}

/**
 * Lifetime outcome totals for this server. They live in `telemetry.json` so a restart doesn't reset them:
 * 3.x kept them in memory and sent them at startup, before anything could happen, so they always read 0.
 */
data class Outcomes(
    val install: OutcomeCount = OutcomeCount(),
    val update: OutcomeCount = OutcomeCount(),
    val selfUpdate: OutcomeCount = OutcomeCount(),
) {
    fun succeeded(change: ServerTelemetryManager.Change) = set(change, get(change).copy(succeeded = get(change).succeeded + 1))

    fun failed(change: ServerTelemetryManager.Change, code: String): Outcomes {
        val counts = get(change)
        // Bounded: a code is short snake case, and new codes stop being added after MAX_REASONS.
        val key = code.takeIf { REASON.matches(it) && (it in counts.failed || counts.failed.size < MAX_REASONS) } ?: "other"
        return set(change, counts.copy(failed = counts.failed + (key to (counts.failed[key] ?: 0) + 1)))
    }

    fun get(change: ServerTelemetryManager.Change) = when (change) {
        ServerTelemetryManager.Change.INSTALL -> install
        ServerTelemetryManager.Change.UPDATE -> update
        ServerTelemetryManager.Change.SELF_UPDATE -> selfUpdate
    }

    private fun set(change: ServerTelemetryManager.Change, count: OutcomeCount) = when (change) {
        ServerTelemetryManager.Change.INSTALL -> copy(install = count)
        ServerTelemetryManager.Change.UPDATE -> copy(update = count)
        ServerTelemetryManager.Change.SELF_UPDATE -> copy(selfUpdate = count)
    }

    fun toJson(): Map<String, Any> = mapOf(
        "install" to install.toJson(), "update" to update.toJson(), "selfUpdate" to selfUpdate.toJson(),
    )

    private fun OutcomeCount.toJson() = mapOf("succeeded" to succeeded, "failed" to failed)

    companion object {
        private val REASON = Regex("^[a-z][a-z0-9_]{0,39}$")
        private const val MAX_REASONS = 31

        /** Reads what [toJson] wrote; anything unreadable starts again from zero. */
        fun parse(text: String): Outcomes = runCatching {
            val root = JsonParser.parseString(text).asJsonObject
            fun count(name: String): OutcomeCount {
                val o = root.getAsJsonObject(name) ?: return OutcomeCount()
                val failed = o.getAsJsonObject("failed")?.entrySet()?.associate { it.key to it.value.asInt }.orEmpty()
                return OutcomeCount(o.get("succeeded")?.asInt ?: 0, failed)
            }
            Outcomes(count("install"), count("update"), count("selfUpdate"))
        }.getOrDefault(Outcomes())
    }
}

/** What startup telemetry says about the server; [startupBody] turns it into the request body. */
data class StartupFacts(
    val serverId: String,
    val version: String,
    val serverVersion: String?,
    val minecraftVersion: String?,
    val platform: String?,
    val javaVersion: Int,
    val managedPluginCount: Int,
    val recognizedPluginCount: Int?,
    val unrecognizedPluginCount: Int?,
    val outcomes: Outcomes,
    val licenseKeyHash: String? = null,
    val licenseKeyMasked: String? = null,
)

/**
 * The `/versions/telemetry/startup` body. The 3.x counter fields stay for old dashboards and now carry the same
 * lifetime totals as [Outcomes]. Nulls are left out. No plugin names, versions or keys beyond the existing key hash.
 */
fun startupBody(facts: StartupFacts): Map<String, Any?> = mapOf(
    "serverId" to facts.serverId,
    "licenseKeyHash" to facts.licenseKeyHash,
    "licenseKeyMasked" to facts.licenseKeyMasked,
    "version" to facts.version,
    "pluginType" to "free",
    "serverVersion" to facts.serverVersion,
    "minecraftVersion" to facts.minecraftVersion,
    "managedPluginCount" to facts.managedPluginCount,
    "pluginPortalUpdateSuccessCount" to facts.outcomes.selfUpdate.succeeded,
    "pluginPortalUpdateFailureCount" to facts.outcomes.selfUpdate.failedTotal,
    "managedPluginUpdateFailureCount" to facts.outcomes.update.failedTotal,
    "platform" to facts.platform,
    "javaVersion" to facts.javaVersion,
    "recognizedPluginCount" to facts.recognizedPluginCount,
    "unrecognizedPluginCount" to facts.unrecognizedPluginCount,
    "outcomes" to facts.outcomes.toJson(),
).filterValues { it != null }

object ServerTelemetryManager {
    enum class Change { INSTALL, UPDATE, SELF_UPDATE }

    private const val SERVER_ID_PATH = "PluginPortalUpdates.ServerId"

    @Volatile private var loaded: Outcomes? = null

    /** The folder's plugin counts from the last scan this run (onboarding or recognizeAll), for startup telemetry. */
    @Volatile var pluginCounts: Pair<Int, Int>? = null

    fun serverId(): String {
        val config = PluginPortalBase.plugin.config
        val existing = config.getString(SERVER_ID_PATH)
        if (!existing.isNullOrBlank()) return existing

        val generated = UUID.randomUUID().toString()
        config.set(SERVER_ID_PATH, generated)
        PluginPortalBase.plugin.saveConfig()
        return generated
    }

    private fun stateFile(): File? = runCatching { File(PluginPortalBase.plugin.dataFolder, "telemetry.json") }.getOrNull()

    @Synchronized fun outcomes(): Outcomes = loaded ?: (stateFile()?.takeIf(File::isFile)?.let { Outcomes.parse(it.readText()) } ?: Outcomes()).also { loaded = it }

    @Synchronized private fun change(update: (Outcomes) -> Outcomes) {
        val next = update(outcomes())
        loaded = next
        // Counting never breaks the change it counts.
        runCatching { stateFile()?.writeText(GSON_COMPACT.toJson(next.toJson())) }
            .onFailure { PluginPortalBase.plugin.logger.warning("Saving telemetry.json failed: ${it.logText()}") }
    }

    fun recordSucceeded(change: Change) = change { it.succeeded(change) }
    fun recordFailed(change: Change, code: String) = change { it.failed(change, code) }

    private fun licenseKeyTelemetry(): Pair<String?, String?> {
        val key = Config.getApiKey()?.trim()
        if (key.isNullOrEmpty()) return null to null

        val hash = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return hash to maskLicenseKey(key)
    }

    private fun maskLicenseKey(key: String): String {
        if (key.length <= 8) return "****"
        return "${key.take(4)}...${key.takeLast(4)}"
    }

    private fun facts(): StartupFacts {
        val (licenseKeyHash, licenseKeyMasked) = licenseKeyTelemetry()
        val server = PluginPortalBase.plugin.server
        return StartupFacts(
            serverId = serverId(),
            version = PluginPortalBase.plugin.description.version,
            serverVersion = server.version,
            minecraftVersion = server.minecraftVersion,
            platform = currentServerTypePreference().firstOrNull()?.name?.lowercase(),
            javaVersion = Runtime.version().feature(),
            managedPluginCount = LocalPluginCache.size,
            recognizedPluginCount = pluginCounts?.first,
            unrecognizedPluginCount = pluginCounts?.second,
            outcomes = outcomes(),
            licenseKeyHash = licenseKeyHash,
            licenseKeyMasked = licenseKeyMasked,
        )
    }

    fun recordStartup() {
        if (!Config.isTelemetryEnabled()) return
        API.recordReleaseTelemetry("startup", startupBody(facts()))
    }

    fun recordUpdateQueued(targetVersion: String) {
        if (!Config.isTelemetryEnabled()) return
        val facts = facts()
        API.recordReleaseTelemetry("update-queued", startupBody(facts) - "version" +
            mapOf("currentVersion" to facts.version, "targetVersion" to targetVersion))
    }
}
