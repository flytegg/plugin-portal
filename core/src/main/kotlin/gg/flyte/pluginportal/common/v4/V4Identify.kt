package gg.flyte.pluginportal.common.v4

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform

/** A JAR on disk, by its hashes. */
data class JarHashes(val sha256: String, val sha512: String)

/** What `identify` found for one JAR: the project and the exact catalog version. */
data class Identified(val project: V4Project, val versionId: String, val version: String)

object V4Identify {
    /** One `POST /v4/identify` for every JAR. Null when the API gave no answer; a JAR the catalog doesn't know maps to null. */
    fun identify(jars: List<JarHashes>): Map<JarHashes, Identified?>? {
        if (jars.isEmpty()) return emptyMap()
        val files = when (val answer = V4Api.identify(jars.map { mapOf("sha256" to it.sha256, "sha512" to it.sha512) })) {
            is V4Answer.Ok -> answer.value.files
            else -> return null
        }
        if (files.size != jars.size) return null
        val projects = mutableMapOf<String, V4Project?>()
        return jars.zip(files).associate { (jar, file) ->
            val ref = file.project ?: return@associate jar to null
            val version = file.version ?: return@associate jar to null
            val project = projects.getOrPut(ref.id) { V4Api.project(ref.id).orNull() } ?: return@associate jar to null
            jar to Identified(project, version.id, version.number)
        }
    }
}

/**
 * The record for a JAR the API identified. It tracks the project's most downloaded listing the plugin knows;
 * updates go by project ID, so the listing only names where the plugin came from.
 */
fun Identified.toLocalPlugin(hashes: JarHashes, preferredChannel: String?, marketplace: MarketplacePlatform? = null): LocalPlugin? {
    val listing = project.listings.orEmpty()
        .filter { marketplaceOf(it.marketplace) != null && (marketplace == null || marketplaceOf(it.marketplace) == marketplace) }
        .maxByOrNull { it.downloads }
        ?: return null
    return LocalPlugin(
        entryId = legacyEntryId(marketplaceOf(listing.marketplace)!!, listing.id),
        platformId = listing.id,
        name = project.name,
        version = version,
        platform = marketplaceOf(listing.marketplace)!!,
        sha256 = hashes.sha256,
        sha512 = hashes.sha512,
        installedAt = System.currentTimeMillis(),
        preferredChannel = preferredChannel,
        projectId = project.id,
        versionId = versionId,
    )
}
