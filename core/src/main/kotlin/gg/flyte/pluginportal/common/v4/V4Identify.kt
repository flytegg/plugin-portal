package gg.flyte.pluginportal.common.v4

import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform

/** A JAR on disk, by its hashes. */
data class JarHashes(val sha256: String, val sha512: String)

/** What `identify` found for one JAR: the project, the listing the file belongs to, and that listing's version. */
data class Identified(val project: V4ProjectRef, val marketplace: MarketplacePlatform, val listingId: String, val versionId: String, val version: String)

object V4Identify {
    private val logger get() = PluginPortalBase.plugin.logger

    /** One `POST /v4/identify` for every JAR. Null when the API gave no answer; a JAR the catalog doesn't know maps to null. */
    fun identify(jars: List<JarHashes>): Map<JarHashes, Identified?>? {
        if (jars.isEmpty()) return emptyMap()
        val files = when (val answer = V4Api.identify(jars.map { mapOf("sha256" to it.sha256, "sha512" to it.sha512) })) {
            is V4Answer.Ok -> answer.value.files
            else -> return null.also { logger.warning("Recognizing ${jars.size} JARs failed: ${answer.logText()}") }
        }
        if (files.size != jars.size) {
            return null.also { logger.warning("Recognizing ${jars.size} JARs failed: the API answered for ${files.size} of them.") }
        }
        return jars.zip(files).associate { (jar, file) ->
            val project = file.project ?: return@associate jar to null
            val version = file.version ?: return@associate jar to null
            val listing = file.listing ?: return@associate jar to null
            val marketplace = marketplaceOf(listing.marketplace) ?: return@associate jar to null
            jar to Identified(project, marketplace, listing.id, version.id, version.number)
        }
    }
}

/**
 * The record for a JAR the API identified, on the listing the file belongs to, so its updates stay on the
 * marketplace it came from.
 */
fun Identified.toLocalPlugin(hashes: JarHashes, preferredChannel: String?): LocalPlugin {
    return LocalPlugin(
        entryId = legacyEntryId(marketplace, listingId),
        platformId = listingId,
        name = project.name,
        version = version,
        platform = marketplace,
        sha256 = hashes.sha256,
        sha512 = hashes.sha512,
        installedAt = System.currentTimeMillis(),
        preferredChannel = preferredChannel,
        projectId = project.id,
        versionId = versionId,
    )
}
