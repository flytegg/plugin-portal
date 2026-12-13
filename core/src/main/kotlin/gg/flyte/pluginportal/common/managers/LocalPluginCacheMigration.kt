package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.GSON

internal const val LEGACY_ENTRY_ID_PREFIX = "legacy:"

/**
 * plugins.json as any release wrote it. Gson leaves missing fields null, so everything 3.x or an older
 * release may have left out is nullable here and defaulted below.
 */
private data class StoredLocalPlugin(
    val entryId: String? = null,
    val platformId: String,
    val name: String,
    val version: String,
    val platform: MarketplacePlatform,
    val sha256: String,
    val sha512: String,
    val installedAt: Long,
    val preferredChannel: String? = null,
    val excludedFromUpdates: Boolean = false,
    val projectId: String? = null,
    val descriptorName: String? = null,
    val descriptorMainClass: String? = null,
    val descriptorVersion: String? = null,
    val manualUpdateUnresolved: Boolean = false,
    val versionId: String? = null,
)

/** Reads plugins.json without the network: a 3.x entry keeps its fields and is found again by its `marketplace:id` ref. */
internal fun readLocalPluginCache(text: String): List<LocalPlugin> =
    GSON.fromJson(text, Array<StoredLocalPlugin>::class.java).orEmpty().map { stored ->
        LocalPlugin(
            entryId = stored.entryId?.takeIf(String::isNotBlank)
                ?: "$LEGACY_ENTRY_ID_PREFIX${stored.platform.name.lowercase()}:${stored.platformId}",
            platformId = stored.platformId,
            name = stored.name,
            version = stored.version,
            platform = stored.platform,
            sha256 = stored.sha256,
            sha512 = stored.sha512,
            installedAt = stored.installedAt,
            preferredChannel = stored.preferredChannel,
            excludedFromUpdates = stored.excludedFromUpdates,
            projectId = stored.projectId?.takeIf(String::isNotBlank),
            descriptorName = stored.descriptorName,
            descriptorMainClass = stored.descriptorMainClass,
            descriptorVersion = stored.descriptorVersion,
            manualUpdateUnresolved = stored.manualUpdateUnresolved,
            versionId = stored.versionId?.takeIf(String::isNotBlank),
        )
    }
