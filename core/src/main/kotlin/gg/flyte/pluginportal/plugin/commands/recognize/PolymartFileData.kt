package gg.flyte.pluginportal.plugin.commands.recognize

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.v4.legacyEntryId

data class PolymartFileData(
    val id: String,
    val title: String,
    val version: String,
) {
    /** [projectId] is the v4 project the catalog lists this Polymart product under. */
    fun getNewLocalPlugin(projectId: String, sha256: String, sha512: String): LocalPlugin {
        return LocalPlugin(legacyEntryId(MarketplacePlatform.POLYMART, id), id, title, version, MarketplacePlatform.POLYMART, sha256, sha512,
            System.currentTimeMillis(), projectId = projectId)
    }
}