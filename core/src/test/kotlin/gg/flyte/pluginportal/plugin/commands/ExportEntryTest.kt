package gg.flyte.pluginportal.plugin.commands

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.GSON
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ExportEntryTest {
    @Test
    fun `a 3x export still imports, with no channel or hold`() {
        val entry = GSON.fromJson("""[{"platformId":"5qkQnnWO","platform":"MODRINTH"}]""", Array<ExportEntry>::class.java).single()
        assertEquals(MarketplacePlatform.MODRINTH, entry.platform)
        assertNull(entry.channel)
        assertNull(entry.excluded)
    }

    @Test
    fun `an export keeps the channel, hold and version`() {
        val local = LocalPlugin("e", "28140", "LuckPerms", "5.4.100", MarketplacePlatform.SPIGOTMC, "a", "b", 0, preferredChannel = "beta", excludedFromUpdates = true, projectId = "prj_x")
        val back = GSON.fromJson(GSON.toJson(listOf(ExportEntry.of(local))), Array<ExportEntry>::class.java).single()
        assertEquals(ExportEntry("28140", MarketplacePlatform.SPIGOTMC, "prj_x", "5.4.100", "beta", true), back)
    }
}
