package gg.flyte.pluginportal.common.types

import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.v4.V4InstalledPlugin
import gg.flyte.pluginportal.common.v4.v4Channel
import gg.flyte.pluginportal.common.v4.v4Name

/**
 * A plugin that is installed on the local server. 3.x wrote everything up to [excludedFromUpdates];
 * 4.0 adds the v4 project and version IDs. Whether it is up to date is the API's answer, never this class's.
 */
data class LocalPlugin(
    val entryId: String,
    val platformId: String,
    val name: String,
    val version: String,
    val platform: MarketplacePlatform,
    val sha256: String,
    val sha512: String,
    val installedAt: Long,
    var preferredChannel: String? = null,
    var excludedFromUpdates: Boolean = false,
    /** The v4 project (`prj_…`), once known. */
    val projectId: String? = null,
    /** The v4 version (`ver_…`) that was installed, once known. */
    val versionId: String? = null,
    val descriptorIdentity: String? = null,
    val manualUpdateUnresolved: Boolean = false,
    /** The file name Plugin Portal gave this JAR; null when an admin named it. Only these files are renamed. */
    val fileName: String? = null,
) {
    val platformWithId get() = PlatformId(platformId, platform)

    /** How the API finds this plugin: its project ID, or `marketplace:id` for entries 3.x wrote. */
    val ref: String get() = projectId ?: "${platform.v4Name}:$platformId"

    /** This plugin as `POST /v4/updates` takes it. */
    fun toInstalled(): V4InstalledPlugin = V4InstalledPlugin(
        ref = ref,
        sha256 = sha256.takeIf { it.length == 64 },
        sha512 = sha512.takeIf { it.length == 128 },
        version = version,
        channel = v4Channel(preferredChannel),
        prefer = platform.v4Name,
    )
}
