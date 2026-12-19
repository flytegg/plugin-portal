package gg.flyte.pluginportal.common.v4

import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.PluginModificationManager
import gg.flyte.pluginportal.common.managers.ServerTelemetryManager
import gg.flyte.pluginportal.common.types.InstallChoice
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.currentMinecraftVersion

/** What an install or update did. Local commands, the editor and network operations all show these. */
sealed interface ChangeResult {
    data class Done(val plugin: LocalPlugin, val answer: V4Resolve, val pick: V4Pick, val file: java.io.File) : ChangeResult
    /** The API picked nothing: its reason and skipped versions say why. */
    data class Refused(val answer: V4Resolve) : ChangeResult
    data class UpToDate(val answer: V4Resolve) : ChangeResult
    /** `--version` names the build that is already installed. */
    data class AlreadyOn(val pick: V4Pick) : ChangeResult
    data class Failed(val reason: String) : ChangeResult
}

/** Options the user can give install and update. The API applies them; the plugin only passes them on. */
data class ChangeOptions(
    val channel: String? = null,
    val version: String? = null,
    val ignoreServerType: Boolean = false,
    val ignoreMinecraftVersion: Boolean = false,
) {
    val server: V4Server get() = V4Server.current(ignoreServerType, ignoreMinecraftVersion)
}

object PluginChanges {
    /** Resolves and installs [target]; [from] keeps the download on one marketplace. */
    fun install(target: V4Target, from: MarketplacePlatform?, options: ChangeOptions, onInstalling: () -> Unit = {}): ChangeResult {
        val query = ResolveQuery(ref = target.projectId, channel = options.channel, version = options.version, from = from)
        val answer = when (val resolved = V4Api.resolve(query, options.server)) {
            is V4Answer.Ok -> resolved.value
            else -> return ChangeResult.Failed(resolved.failureMessage()).also {
                recordLookupFailed(ServerTelemetryManager.Change.INSTALL, resolved)
                logChangeFailed("Install of ${target.name} (${target.projectId})", "the catalog lookup failed: ${resolved.logText()}")
            }
        }
        val pick = answer.pick ?: return ChangeResult.Refused(answer)
            .also { ServerTelemetryManager.recordFailed(ServerTelemetryManager.Change.INSTALL, "no_compatible_version") }
        onInstalling()
        val outcome = V4Installer.install(
            target, pick,
            preferredChannel = if (options.version != null) pick.channel else options.channel,
            excludedFromUpdates = options.version != null,
        )
        return when (outcome) {
            is InstallOutcome.Installed -> ChangeResult.Done(outcome.plugin, answer, pick, outcome.file)
            is InstallOutcome.Failed -> ChangeResult.Failed(outcome.reason)
        }
    }

    /**
     * Asks the API for [local]'s update and installs it. With `--version` or [reinstall] the API is asked for
     * a version to install rather than an update, so it may name the running one.
     */
    fun update(local: LocalPlugin, options: ChangeOptions, reinstall: Boolean = false, onInstalling: () -> Unit = {}): ChangeResult {
        if (local.manualUpdateUnresolved) return ChangeResult.Failed(LocalPluginCache.heldReason(local))
        val channel = options.channel ?: local.preferredChannel
        val asUpdate = options.version == null && !reinstall
        val query = ResolveQuery(ref = local.ref, channel = channel, version = options.version, current = local.version.takeIf { asUpdate }, prefer = local.platform)
        val answer = when (val resolved = V4Api.resolve(query, options.server)) {
            is V4Answer.Ok -> resolved.value
            else -> return ChangeResult.Failed(
                if (resolved is V4Answer.Problem) "Could not find ${local.name} in the catalog: ${resolved.detail}" else resolved.failureMessage(),
            ).also {
                recordLookupFailed(ServerTelemetryManager.Change.UPDATE, resolved)
                logChangeFailed("Update of ${local.name} (${local.platform} ${local.platformId})", "the catalog lookup failed: ${resolved.logText()}")
            }
        }
        val pick = answer.pick
        if (pick == null && answer.reason != "up to date") {
            ServerTelemetryManager.recordFailed(ServerTelemetryManager.Change.UPDATE, "no_compatible_version")
            return ChangeResult.Refused(answer)
        }
        if (pick == null || (options.version != null && !reinstall && isInstalledFile(local, pick))) {
            return PluginModificationManager.exclusive {
                local.verifiedJarName { failure ->
                    ServerTelemetryManager.recordFailed(ServerTelemetryManager.Change.UPDATE, failure.code)
                    logChangeFailed("Update of ${local.name}", failure.reason)
                    return@exclusive ChangeResult.Failed(failure.reason)
                }
                if (pick == null) ChangeResult.UpToDate(answer) else ChangeResult.AlreadyOn(pick)
            }
        }
        onInstalling()

        val outcome = V4Installer.install(
            V4Target(answer.project.id, answer.project.name), pick, replacing = local,
            preferredChannel = if (options.version != null) pick.channel else channel,
            excludedFromUpdates = options.version != null || local.excludedFromUpdates,
        )
        return when (outcome) {
            is InstallOutcome.Installed -> ChangeResult.Done(outcome.plugin, answer, pick, outcome.file)
            is InstallOutcome.Failed -> ChangeResult.Failed(outcome.reason)
        }
    }

    /** Installs an update the API already offered, as updateAll does with `POST /v4/updates` answers. */
    fun installOffered(local: LocalPlugin, project: V4ProjectRef, pick: V4Pick): InstallOutcome =
        V4Installer.install(V4Target(project.id, project.name), pick, replacing = local)

    /** The API gave no answer, or a problem such as an unknown project. */
    private fun recordLookupFailed(kind: ServerTelemetryManager.Change, answer: V4Answer<*>) =
        ServerTelemetryManager.recordFailed(kind, when {
            answer !is V4Answer.Problem -> "api_unreachable"
            answer.status == 404 -> "not_found"
            else -> "api_problem"
        })

    /** The pick's file is the installed file: same hash, or the same catalog version when the answer has no hash. */
    internal fun isInstalledFile(local: LocalPlugin, pick: V4Pick): Boolean {
        val file = pick.download?.file
        file?.sha512?.let { return it.equals(local.sha512, ignoreCase = true) }
        file?.sha256?.let { return it.equals(local.sha256, ignoreCase = true) }
        return local.versionId != null && local.versionId == (pick.download?.versionId ?: pick.id)
    }
}

/** One console line per failed change, where it is decided; chat, the editor and the dashboard get the reason too. */
internal fun logChangeFailed(what: String, why: String) = PluginPortalBase.plugin.logger.warning("$what failed: $why")

/** The opt-in the plugin can offer for a refusal, as an install option. */
fun V4Resolve.offeredChoice(): InstallChoice? = when (offeredOverride()?.second) {
    "--ignoreMinecraftVersion" -> InstallChoice(ignoreMinecraftVersion = true)
    "--channel beta" -> InstallChoice(channel = "beta")
    else -> null
}

/** One line said after an install or update; a warning when the build may not load. */
data class ChangeNote(val text: String, val warning: Boolean = false)

/** After an install: the API's reason, then the Minecraft and prerelease warnings that apply. [mc] is this server's version. */
fun changeNotes(name: String, pick: V4Pick, answer: V4Resolve, options: ChangeOptions, mc: String? = currentMinecraftVersion()): List<ChangeNote> = listOfNotNull(
    ChangeNote("${pick.version}: ${answer.reason}."),
    if (options.ignoreMinecraftVersion) ChangeNote("$name ${pick.version} was installed without the Minecraft version check. It may not load; check the console after a restart.", warning = true)
    else if (mc != null && pick.skipsLine(mc)) ChangeNote("$name ${pick.version} may not load on Minecraft $mc. Check the console after a restart.", warning = true)
    else null,
    if (options.channel == null && options.version == null && pick.channel != "stable")
        ChangeNote("This plugin has no stable release for your server, so $name ${pick.version} is a ${pick.channel} build.") else null,
)

/**
 * The API picks a build for a server newer than everything it lists, since authors' lists lag, but a build that never
 * lists the server's line (EssentialsX 2.22.0 lists up to 26.1.2, the server runs 26.4) often fails (2026-12-19).
 */
internal fun V4Pick.skipsLine(mc: String): Boolean {
    val lists = minecraftVersions.orEmpty()
    val line = { version: String -> version.split('.').take(2).joinToString(".") }
    return this.mc == "likely" && lists.isNotEmpty() && lists.none { line(it) == line(mc) }
}

/** The notes as one line of text, for the dashboard and proxies. */
fun List<ChangeNote>.text(): String? = joinToString(" ") { it.text }.ifEmpty { null }
