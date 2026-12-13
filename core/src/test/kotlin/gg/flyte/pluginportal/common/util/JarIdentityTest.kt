package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.types.enums.ServerType
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.outputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class JarIdentityTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `reads paper plugin descriptor in preference to bukkit descriptor`() {
        val jarFile = tempDir.resolve("example.jar")
        JarOutputStream(jarFile.outputStream()).use { jar ->
            jar.writeDescriptor("plugin.yml", "name: BukkitName\nmain: bukkit.Main\nversion: 1.0\n")
            jar.writeDescriptor("paper-plugin.yml", "name: PaperName\nmain: paper.Main\nversion: 2.0\n")
        }

        assertEquals("PaperName", jarFile.toFile().getPluginYML(listOf(ServerType.PAPER))?.pluginIdentity)
        assertEquals("BukkitName", jarFile.toFile().getPluginYML(listOf(ServerType.SPIGOT))?.pluginIdentity)
    }

    @Test
    fun `reads Bukkit plugin descriptor when paper descriptor is absent`() {
        val jarFile = tempDir.resolve("example.jar")
        JarOutputStream(jarFile.outputStream()).use { jar ->
            jar.writeDescriptor("plugin.yml", "name: Example\nmain: example.Main\nversion: 1.2.3\n")
        }

        assertEquals("Example", jarFile.toFile().getPluginYML()?.pluginIdentity)
    }

    @Test fun `Velocity uses id before display name`() {
        val file = tempDir.resolve("proxy.jar").toFile()
        JarOutputStream(file.outputStream()).use {
            it.writeDescriptor("velocity-plugin.json", """{"id":"proxy","name":"Display","version":"2"}""")
        }
        assertEquals("proxy", file.getPluginYML(listOf(ServerType.VELOCITY))?.pluginIdentity)
    }

    @Test fun `a universal JAR is known by the descriptor the running server loads`() {
        val file = tempDir.resolve("universal.jar").toFile()
        JarOutputStream(file.outputStream()).use {
            it.writeDescriptor("plugin.yml", "name: Bridge\nmain: bukkit.Main\nversion: 1\n")
            it.writeDescriptor("velocity-plugin.json", """{"id":"proxy-a","name":"Bridge","version":"1"}""")
        }
        assertEquals("proxy-a", file.getPluginYML(listOf(ServerType.VELOCITY))?.pluginIdentity)
        assertEquals("Bridge", file.getPluginYML(listOf(ServerType.PAPER))?.pluginIdentity)
    }

    @Test fun `a JAR without the running server's descriptor is no plugin there`() {
        val bukkit = tempDir.resolve("bukkit.jar").toFile()
        JarOutputStream(bukkit.outputStream()).use { it.writeDescriptor("plugin.yml", "name: bridge\nmain: b.Main\nversion: 1\n") }
        val proxy = tempDir.resolve("proxy.jar").toFile()
        JarOutputStream(proxy.outputStream()).use { it.writeDescriptor("velocity-plugin.json", """{"id":"bridge","version":"1"}""") }
        assertEquals(null, bukkit.getPluginYML(listOf(ServerType.VELOCITY)))
        assertEquals(null, proxy.getPluginYML(listOf(ServerType.PAPER)))
    }

    private fun JarOutputStream.writeDescriptor(path: String, contents: String) {
        putNextEntry(JarEntry(path))
        write(contents.toByteArray())
        closeEntry()
    }
}