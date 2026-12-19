package gg.flyte.pluginportal.common.v4

import gg.flyte.pluginportal.common.util.currentServerNoun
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
 * Hosts a file without any hash may come from, over HTTPS, checked on the first URL and again on the one that
 * serves the file after redirects. These are the marketplaces' own download hosts; the computed hashes are recorded.
 * GitHub is left out: its release assets carry a SHA-256 digest, so a GitHub file without a hash is not trusted.
 */
internal val UNHASHED_HOSTS = setOf("cdn.modrinth.com", "hangarcdn.papermc.io", "api.spiget.org", "cdn.spiget.org")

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

/**
 * The skipped version whose override the plugin can offer, with that flag. A build that fits on another channel
 * comes before one installed past a compatibility check; otherwise the first in the API's order.
 */
fun V4Resolve.offeredOverride(): Pair<V4Skip, String>? {
    val offers = skipped.orEmpty().mapNotNull { skip -> overrideFlag(skip.override)?.let { skip to it } }
    return offers.firstOrNull { it.second == "--channel beta" } ?: offers.firstOrNull()
}

/**
 * Why nothing was picked, one reason per line, most useful first: the [lead], the skipped builds' [reasons],
 * then [elsewhere] (another marketplace that has a version for this server).
 */
data class Refusal(val lead: String, val reasons: List<String>, val elsewhere: String?) {
    val lines: List<String> get() = listOf(lead) + reasons + listOfNotNull(elsewhere)
    /** One line, for the dashboard, network results and logs. */
    override fun toString() = lines.joinToString(" ")
}

/**
 * Why nothing was picked, in the API's words: its reason and the skipped versions, stable builds first as the API
 * orders them. When another marketplace fits, prerelease builds are left out: that marketplace is the next step.
 * [stays] names the installed version for an update.
 */
fun V4Resolve.refusalParts(stays: String? = null): Refusal {
    val lead = when {
        stays != null -> "${project.name} $stays stays: ${reason}."
        // The API's usual reason repeats the lead; say it once.
        reason == "no version fits this server" -> "No version of ${project.name} fits this ${currentServerNoun()}."
        else -> "No version of ${project.name} fits this ${currentServerNoun()}: ${reason}."
    }
    val elsewhere = alternative?.let { alt ->
        "${marketplaceOf(alt.marketplace)?.displayName ?: alt.marketplace} has ${alt.version} for this ${currentServerNoun()}."
    }
    return Refusal(lead, reasonLines(skipped.orEmpty().filter { alternative == null || !it.prerelease }), elsewhere)
}

fun V4Resolve.refusal(stays: String? = null): String = refusalParts(stays).toString()

/**
 * Three lines at most, in the API's order. Versions that share a reason share a line, the newest three:
 * "5.12.3, 5.12.2, 5.12.1: built for folia/paper/velocity, not spigot." Several builds of one version are named once.
 */
private fun reasonLines(skips: List<V4Skip>): List<String> = skips.groupBy { it.why }.entries.take(3)
    .map { (why, versions) -> "${versions.map { it.version }.distinct().take(3).joinToString(", ")}: $why." }

/**
 * The picked JAR's dependencies the catalog knows, matched by the name in `depend:`. A hint then installs the
 * exact project by its v4 ID.
 */
fun V4Resolve.knownDependencies(): List<gg.flyte.pluginportal.common.types.VersionDependency> = dependencies.orEmpty()
    .mapNotNull { dependency -> dependency.project?.let { gg.flyte.pluginportal.common.types.VersionDependency(it.id, it.name, slug = dependency.name) } }

/** The newest skipped versions and why, in the API's words. */
fun V4Resolve.skippedText(): String = reasonLines(skipped.orEmpty()).joinToString(" ")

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
