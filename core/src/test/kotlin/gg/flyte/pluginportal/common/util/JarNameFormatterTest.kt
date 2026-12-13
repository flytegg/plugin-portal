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
    fun `default preserves punctuation and literal placeholder text wherever legal`() {
        val name = """A: | ? * " < > {source} {version}"""
        assertEquals("[PP] $name (MODRINTH).jar", JarNameFormatter.format(name, "MODRINTH", "1", windows = false))
        assertEquals("[PP] Hello (HANGAR).jar", JarNameFormatter.format("He/l\\lo", "HANGAR", "1"))
        assertEquals("Example-1.2.jar", JarNames("{plugin-name}-{version}").fileName("Example", MarketplacePlatform.ORE, "1.2"))
    }

    @Test
    fun `strip separators and controls everywhere and device names only on Windows`() {
        assertEquals("..badname.jar", JarNameFormatter.format("../bad:\nname", "MODRINTH", "1", "{plugin-name}", true))
        assertEquals("CON.jar", JarNameFormatter.format("CON", "MODRINTH", "1", "{plugin-name}", false))
        assertEquals("_CON.jar", JarNameFormatter.format("CON", "MODRINTH", "1", "{plugin-name}", true))
        assertEquals("plugin.jar", JarNameFormatter.format("", "MODRINTH", "1", "{plugin-name}"))
    }
}
