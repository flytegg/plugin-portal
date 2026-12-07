package gg.flyte.pluginportal.common.v4

import java.net.URI

/** What to do with the version the API picked. */
sealed interface DownloadPlan {
    /** Download [url]; the file must match [sha512] or [sha256] when the answer has one. */
    data class Fetch(val url: String, val sha512: String?, val sha256: String?, val marketplace: String) : DownloadPlan
    /** The API has no direct download (paid, or only on the author's site): the user downloads it by hand. */
    data class Manual(val marketplace: String?) : DownloadPlan
    /** The answer names a file Plugin Portal will not fetch. */
    data class Refused(val reason: String) : DownloadPlan
}

/**
 * Hosts a file without any hash may come from, over HTTPS. Modrinth files have no hashes in the
 * catalog yet; these are the marketplaces' own download hosts, and the computed hashes are recorded.
 */
internal val UNHASHED_HOSTS = setOf("cdn.modrinth.com", "hangarcdn.papermc.io", "api.spiget.org", "github.com", "objects.githubusercontent.com")

private val SHA256 = Regex("[0-9a-fA-F]{64}")
private val SHA512 = Regex("[0-9a-fA-F]{128}")

/** Uses the answer as given: its download source, its hashes, and nothing the plugin picks itself. */
fun planDownload(pick: V4Pick): DownloadPlan {
    val source = pick.download ?: return DownloadPlan.Manual(pick.sources?.firstOrNull()?.marketplace)
    val file = source.file
    val url = file?.url
    if (source.status != "downloadable" || url.isNullOrBlank()) return DownloadPlan.Manual(source.marketplace)

    val sha512 = file.sha512?.takeIf { it.isNotBlank() }
    val sha256 = file.sha256?.takeIf { it.isNotBlank() }
    if ((sha512 != null && !SHA512.matches(sha512)) || (sha256 != null && !SHA256.matches(sha256))) {
        return DownloadPlan.Refused("The catalog lists a malformed checksum for this file.")
    }
    val uri = runCatching { URI(url) }.getOrNull() ?: return DownloadPlan.Refused("The catalog lists an invalid download link.")
    if (sha512 == null && sha256 == null && (uri.scheme != "https" || uri.host?.lowercase() !in UNHASHED_HOSTS)) {
        return DownloadPlan.Refused("The catalog has no checksum for this file and ${uri.host ?: "its host"} is not a known marketplace host.")
    }
    return DownloadPlan.Fetch(url, sha512, sha256, source.marketplace)
}

/** The plugin's own flag for an API override, or null when the plugin has none. */
fun overrideFlag(override: String?): String? = when (override?.trim()) {
    "--force" -> "--ignoreMinecraftVersion"
    "--channel beta" -> "--channel beta"
    else -> null
}

/** The first skipped version whose override the plugin can offer, with that flag. */
fun V4Resolve.offeredOverride(): Pair<V4Skip, String>? =
    skipped.orEmpty().firstNotNullOfOrNull { skip -> overrideFlag(skip.override)?.let { skip to it } }

/**
 * Why nothing was picked, in the API's words: its reason and the newest skipped versions.
 * [stays] names the installed version for an update.
 */
fun V4Resolve.refusal(stays: String? = null): String {
    val lead = when {
        stays != null -> "${project.name} $stays stays: ${reason}."
        else -> "No version of ${project.name} fits this server: ${reason}."
    }
    val skips = skipped.orEmpty().take(3).joinToString(" ") { "${it.version}: ${it.why}." }
    return if (skips.isEmpty()) lead else "$lead $skips"
}

/** What updateAll does with one installed plugin. */
sealed interface UpdateAllStep {
    /** The API marks the update as within the same major version: install it. */
    data class Install(val update: V4Pick) : UpdateAllStep
    /** An update exists but crosses a major version (or can't be compared): report it, never install it. */
    data class Report(val update: V4Pick, val why: String) : UpdateAllStep
    data class Skip(val why: String) : UpdateAllStep
    data object Current : UpdateAllStep
}

fun updateAllStep(answer: V4PluginUpdate): UpdateAllStep {
    if (answer.project == null) return UpdateAllStep.Skip(answer.reason)
    val update = answer.update ?: return if (answer.reason == "up to date") UpdateAllStep.Current else UpdateAllStep.Skip(answer.reason)
    if (answer.sameMajor) return UpdateAllStep.Install(update)
    val why = if (answer.renumbered) "the author restarted version numbers" else "a new major version"
    return UpdateAllStep.Report(update, why)
}
