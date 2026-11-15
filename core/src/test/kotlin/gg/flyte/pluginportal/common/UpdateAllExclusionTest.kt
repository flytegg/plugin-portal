package gg.flyte.pluginportal.common

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class UpdateAllExclusionTest {
    @Test
    fun `configured names skip plugins regardless of case and padding`() {
        assertEquals(
            "listed in UpdateAll.Exclude",
            Config.updateAllExclusion(plugin("ViaVersion"), listOf("  viaversion ")),
        )
    }

    @Test
    fun `configured names must match the whole plugin name`() {
        assertNull(Config.updateAllExclusion(plugin("ViaVersionStatus"), listOf("ViaVersion")))
        assertNull(Config.updateAllExclusion(plugin("ViaVersion"), emptyList()))
    }

    @Test
    fun `a blacklisted record is reported as a command exclusion`() {
        assertEquals(
            "excluded with /pp blacklist",
            Config.updateAllExclusion(plugin("ViaVersion", blacklisted = true), listOf("ViaVersion")),
        )
    }

    private fun plugin(name: String, blacklisted: Boolean = false) = LocalPlugin(
        entryId = name, platformId = name, name = name, version = "1.0", platform = MarketplacePlatform.MODRINTH,
        sha256 = "", sha512 = "", installedAt = 0, excludedFromUpdates = blacklisted,
    )
}
