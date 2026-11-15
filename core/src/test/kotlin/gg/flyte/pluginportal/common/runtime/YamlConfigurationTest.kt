package gg.flyte.pluginportal.common.runtime

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YamlConfigurationTest {
    @TempDir lateinit var root: File

    /** The config.yml a 3.8.7 server writes, with a user's own note. */
    private val legacy = """
        DownloadPlatforms:
          # Platforms listed here will be ignored for plugin downloads.
          # Example:
          # Disabled:
          #   - SPIGOTMC
          Disabled:
          - HANGAR

        Telemetry:
          # Sends minimal Plugin Portal startup telemetry.
          Enabled: false # turned off by the owner

        DiscordWebhook:
          Url: ''
        Dashboard:
          AllowWrites: true
    """.trimIndent() + "\n"

    @Test fun `saving after an upgrade keeps comments and values and adds new keys`() {
        val file = File(root, "config.yml").apply { writeText(legacy) }
        val config = YamlConfiguration.loadConfiguration(file)
        config.set("RemoteControl.AllowWrites", false)
        config.set("Dashboard", null)
        config.save(file)

        val saved = file.readText()
        assertTrue("# Platforms listed here will be ignored for plugin downloads." in saved, saved)
        assertTrue("#   - SPIGOTMC" in saved, saved)
        assertTrue("# Sends minimal Plugin Portal startup telemetry." in saved, saved)
        assertTrue("# turned off by the owner" in saved, saved)
        assertFalse("Dashboard" in saved, saved)

        val reloaded = YamlConfiguration.loadConfiguration(file)
        assertEquals(listOf("HANGAR"), reloaded.getStringList("DownloadPlatforms.Disabled"))
        assertFalse(reloaded.getBoolean("Telemetry.Enabled", true))
        assertEquals("", reloaded.getString("DiscordWebhook.Url"))
        assertEquals(false, reloaded.get("RemoteControl.AllowWrites"))
    }
}
