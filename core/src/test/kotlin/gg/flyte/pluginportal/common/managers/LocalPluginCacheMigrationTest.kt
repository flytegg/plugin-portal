package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform.HANGAR
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform.MODRINTH
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform.SPIGOTMC
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LocalPluginCacheMigrationTest {
    @Test
    fun `plugins json written by 3_x loads and each entry is found again by marketplace ref`() {
        // Field for field what 3.8.x saved, including an entry from before entry IDs existed.
        val written = """
            [
              {
                "entryId": "68813756d1528bfc8a6782f6",
                "platformId": "28140",
                "name": "LuckPerms",
                "version": "5.4.100",
                "platform": "SPIGOTMC",
                "sha256": "a1",
                "sha512": "b1",
                "installedAt": 1779562612528,
                "preferredChannel": "release",
                "excludedFromUpdates": true
              },
              {
                "platformId": "ViaVersion",
                "name": "ViaVersion",
                "version": "5.9.2-SNAPSHOT+996",
                "platform": "HANGAR",
                "sha256": "a2",
                "sha512": "b2",
                "installedAt": 1779563017721
              }
            ]
        """.trimIndent()

        val (luckPerms, viaVersion) = readLocalPluginCache(written)

        assertEquals("spigot:28140", luckPerms.ref)
        assertEquals("68813756d1528bfc8a6782f6", luckPerms.entryId)
        assertEquals("release", luckPerms.preferredChannel)
        assertEquals(true, luckPerms.excludedFromUpdates)
        assertNull(luckPerms.projectId)
        assertEquals(SPIGOTMC, luckPerms.platform)

        assertEquals("hangar:ViaVersion", viaVersion.ref)
        assertEquals("legacy:hangar:ViaVersion", viaVersion.entryId)
        assertEquals(HANGAR, viaVersion.platform)
        assertFalse(viaVersion.excludedFromUpdates)
    }

    @Test
    fun `4_0 entries keep their v4 ids and are found by project id`() {
        val written = """
            [{"entryId":"prj_DzpiPpG2St7w","platformId":"Vebnzrzj","name":"LuckPerms","version":"5.5.71","platform":"MODRINTH",
              "sha256":"a","sha512":"b","installedAt":1,"projectId":"prj_DzpiPpG2St7w","versionId":"ver_AxaSzfD7F0ah"}]
        """.trimIndent()

        val plugin = readLocalPluginCache(written).single()

        assertEquals("prj_DzpiPpG2St7w", plugin.ref)
        assertEquals("ver_AxaSzfD7F0ah", plugin.versionId)
        assertEquals(MODRINTH, plugin.platform)
    }
    @Test
    fun `manual replacement metadata and unresolved state survive cache migration`() {
        val cache = """
            [{
              "entryId": "entry-id",
              "platformId": "project-id",
              "name": "Example",
              "version": "1.0",
              "platform": "MODRINTH",
              "sha256": "old-sha256",
              "sha512": "old-sha512",
              "installedAt": 1,
              "descriptorName": "ExamplePlugin",
              "descriptorMainClass": "example.Main",
              "descriptorVersion": "1.0.0",
              "manualUpdateUnresolved": true
            }]
        """.trimIndent()

        val result = readLocalPluginCache(cache)

        assertEquals("ExamplePlugin", result.single().descriptorName)
        assertEquals("example.Main", result.single().descriptorMainClass)
        assertEquals("1.0.0", result.single().descriptorVersion)
        assertEquals(true, result.single().manualUpdateUnresolved)
    }
}
