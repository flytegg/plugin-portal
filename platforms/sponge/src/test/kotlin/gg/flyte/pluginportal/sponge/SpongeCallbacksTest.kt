package gg.flyte.pluginportal.sponge

import org.junit.jupiter.api.io.TempDir
import org.spongepowered.api.Sponge
import org.spongepowered.api.event.lifecycle.*
import org.spongepowered.plugin.PluginContainer
import java.io.File
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.logging.Logger
import kotlin.test.*

/** Takes the place of the runtime loaded by name, so these tests run the real entry point without a server. */
class SpongePortal(container: PluginContainer, data: File, jar: File, hadPending: Boolean) : SpongeEntry {
    private val calls = container as Calls
    private val marker = File(data, "self-update/start-marker")

    init { record("construct") }

    override fun registerCommands(event: Any?) = record("register")
    override fun enable() = record("enable")
    override fun disable() { calls.events += "disable" }

    private fun record(event: String) {
        calls.events += "$event ${marker.readLines().last()}"
        if (calls.failAt == event) error(event)
    }
}

private class Calls(val failAt: String?) : PluginContainer {
    val events = mutableListOf<String>()
}

class SpongeCallbacksTest {
    @TempDir lateinit var root: Path

    private fun start(failAt: String? = null, kills: Boolean = false, backup: Boolean = false, wait: Boolean = false): List<String> {
        val data = root.resolve("config/pluginportal").toFile()
        val state = File(data, "self-update").apply { mkdirs() }
        val marker = File(state, "start-marker")
        if (kills) marker.writeText("4.0.1\n2")
        Sponge.directory = root
        val jar = root.resolve("mods/PluginPortal.jar").toFile()
        jar.parentFile.mkdirs()
        JarOutputStream(jar.outputStream()).use {
            it.putNextEntry(JarEntry("gg/flyte/pluginportal/sponge/SpongePluginPortal.class"))
        }
        if (backup) JarOutputStream(File(state, "previous.jar").outputStream()).use {
            it.putNextEntry(JarEntry("META-INF/sponge_plugins.json"))
            it.write("""{"plugins":[{"id":"pluginportal","version":"4.0.0"}]}""".toByteArray())
        }
        val calls = Calls(failAt)
        val logger = Logger.getLogger("PluginPortal")
        val handlers = logger.handlers.toSet()
        val useParent = logger.useParentHandlers
        val props = mapOf("pluginportal.dev" to "true", "pluginportal.apiUrl" to "http://127.0.0.1:1")
        val saved = props.mapValues { System.getProperty(it.key) }
        try {
            props.forEach { (key, value) -> System.setProperty(key, value) }
            val plugin = SpongePluginPortal(calls, data.toPath())
            plugin.construct(ConstructPluginEvent())
            plugin.registerCommands(null)
            if (!wait) plugin.started(null)
            if (failAt != null) assertEquals("4.0.1\n1", marker.readText())
            else if (!backup) assertFalse(marker.exists())
            return calls.events
        } finally {
            logger.handlers.filterNot { it in handlers }.forEach(logger::removeHandler)
            logger.useParentHandlers = useParent
            saved.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
        }
    }

    @Test fun `construction failure skips later callbacks`() =
        assertEquals(listOf("construct 1"), start("construct"))

    @Test fun `registration failure skips enable`() =
        assertEquals(listOf("construct 1", "register 1"), start("register"))

    @Test fun `enable failure stops the runtime`() =
        assertEquals(listOf("construct 1", "register 1", "enable 1", "disable"), start("enable"))

    @Test fun `waiting for the world leaves no failure marker`() =
        assertEquals(listOf("construct 1", "register 1"), start(wait = true))

    @Test fun `each successful callback clears its marker`() =
        assertEquals(listOf("construct 1", "register 1", "enable 1"), start())

    @Test fun `two kills without a replacement still allow a healthy retry`() =
        assertEquals(listOf("construct 3", "register 3", "enable 3"), start(kills = true))

    @Test fun `a restored backup prevents all three callbacks`() =
        assertEquals(emptyList(), start(kills = true, backup = true))
}
