package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.runtime.YamlConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class JarNamesTest {
    @Test
    fun `parse groups once in order and warn once per bad entry`() {
        val yaml = YamlConfiguration().apply { loadFromString("""
            JarNames:
              Format: "{source} {plugin-name}"
              RenameExisting: false
              Groups:
                First:
                  Format: "{plugin-name}-{version}"
                  Plugins: [' Example ', false]
                Second:
                  Format: "second {plugin-name}"
                  Plugins: [EXAMPLE, Other]
                Invalid: {}
        """.trimIndent()) }
        val warnings = mutableListOf<String>()
        val names = JarNames.parse(yaml.get("JarNames"), warnings::add)
        assertFalse(names.renameExisting)
        repeat(10) {
            assertEquals("{plugin-name}-{version}", names.template("example"))
            assertEquals("second {plugin-name}", names.template("OTHER"))
            assertEquals("{source} {plugin-name}", names.template("Unknown"))
        }
        assertEquals(3, warnings.distinct().size)
        assertEquals(3, warnings.size)
    }

    @Test
    fun `malformed settings keep the defaults`() {
        val warnings = mutableListOf<String>()
        val names = JarNames.parse(mapOf("Format" to " ", "RenameExisting" to "no", "Groups" to true), warnings::add)
        assertEquals("[PP] {plugin-name} ({source}).jar", names.template("Example"))
        assertEquals(false, names.renameExisting, "renaming existing files is off unless the owner turns it on")
        assertEquals(3, warnings.size)
    }
}
