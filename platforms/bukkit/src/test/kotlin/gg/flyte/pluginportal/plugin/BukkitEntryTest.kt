package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.bootstrap.SelfUpdate
import org.bukkit.plugin.PluginDescriptionFile
import org.mockbukkit.mockbukkit.plugin.PluginManagerMock
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.*

/** Supply a real input JAR and a recovery marker before the normal load callback. */
open class RecoveringPlugin : PluginPortal() {
    var reads = 0
    override fun getFile(): File {
        check(++reads == 1) { "The runtime tried to open the failed JAR" }
        return File(dataFolder, "RecoveringPlugin.jar").apply { writeText("installed") }
    }

    override fun onLoad() {
        val state = File(dataFolder, "self-update").apply { mkdirs() }
        File(state, "start-marker").writeText("4.0.1\n2")
        JarOutputStream(File(state, "previous.jar").outputStream()).use {
            it.putNextEntry(JarEntry("plugin.yml"))
            it.write("name: PluginPortal\nversion: 4.0.0\n".toByteArray())
        }
        super.onLoad()
    }
}

class BukkitEntryTest {
    @Test fun `a staged rollback disables Bukkit before the runtime can open the failed JAR`() {
        val manager = PluginManagerMock(TestServer.server)
        val original = PluginPortal.instance
        val updater = SelfUpdate.installed()
        val staged = File(TestServer.updateDirectory, "RecoveringPlugin.jar")
        try {
            val type = RecoveringPlugin::class.java
            val description = PluginDescriptionFile("RecoveringPlugin", "4.0.1", type.name)
            val plugin = manager.loadPlugin(type, description, emptyArray()) as RecoveringPlugin
            manager.enablePlugin(plugin)
            assertContentEquals(File(plugin.dataFolder, "self-update/previous.jar").readBytes(), staged.readBytes())
            assertFalse(plugin.isEnabled)
            assertEquals(1, plugin.reads)
        } finally {
            staged.delete()
            manager.unload()
            PluginPortal.instance = original
            SelfUpdate::class.java.getDeclaredField("installed").apply { isAccessible = true }.set(null, updater)
        }
    }
}
