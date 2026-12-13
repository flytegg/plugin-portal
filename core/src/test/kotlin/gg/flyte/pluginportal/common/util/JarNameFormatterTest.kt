package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import kotlin.test.Test
import kotlin.test.assertEquals

class JarNameFormatterTest {
    @Test
    fun `legacy format matches existing marketplace filename`() {
        assertEquals(
            "[PP] Example (MODRINTH).jar",
            JarNameFormatter.format("Example", "MODRINTH", "2.4.0")
        )
    }

    @Test
    fun `placeholders are case insensitive and jar suffix is added once`() {
        assertEquals(
            "[PP] QOL Example HANGAR 2.4.0.jar",
            JarNameFormatter.format("Example", "HANGAR", "2.4.0", "[PP] QOL {plugin-name} {Source} {VERSION}")
        )
        assertEquals("Example.jar", JarNameFormatter.format("Example", "HANGAR", "2", "{PLUGIN-NAME}.JAR"))
    }

    @Test
    fun `filename sanitization prevents paths and reserved names`() {
        assertEquals(".._bad_name.jar", JarNameFormatter.format("../bad:name", "MODRINTH", "1", "{plugin-name}"))
        assertEquals("_CON.jar", JarNameFormatter.format("CON", "MODRINTH", "1", "{plugin-name}"))
        assertEquals("plugin.jar", JarNameFormatter.format("", "MODRINTH", "1", "{plugin-name}"))
    }

    @Test
    fun `non paper runtimes retain legacy format`() {
        assertEquals(
            "[PP] Example (SPIGOTMC).jar",
            JarNameFormatter.format("Example", "SPIGOTMC", "2.4.0", "custom {version}", paperRuntime = false)
        )
    }

    @Test
    fun `managed updates use the Paper target name without depending on installed basename`() {
        assertEquals(
            "[PP] QOL Example MODRINTH 2.4.0.jar",
            JarNameFormatter.managedDownloadFileName(
                pluginName = "Example",
                source = "MODRINTH",
                version = "2.4.0",
                template = "[PP] QOL {plugin-name} {source} {version}",
                legacyFileName = "[PP] Example (MODRINTH).jar",
                paperRuntime = true,
            )
        )
        assertEquals(
            "[PP] Example (MODRINTH).jar",
            JarNameFormatter.managedDownloadFileName(
                pluginName = "Example",
                source = "MODRINTH",
                version = "2.4.0",
                template = "[PP] QOL {plugin-name} {source} {version}",
                legacyFileName = "[PP] Example (MODRINTH).jar",
                paperRuntime = false,
            )
        )
    }
}
