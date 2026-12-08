package gg.flyte.pluginportal.common.util

import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.outputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class JarPluginMetadataReaderTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `reads paper plugin descriptor in preference to bukkit descriptor`() {
        val jarFile = tempDir.resolve("example.jar")
        JarOutputStream(jarFile.outputStream()).use { jar ->
            jar.writeDescriptor("plugin.yml", "name: BukkitName\nmain: bukkit.Main\nversion: 1.0\n")
            jar.writeDescriptor("paper-plugin.yml", "name: PaperName\nmain: paper.Main\nversion: 2.0\n")
        }

        assertEquals(
            JarPluginMetadata("PaperName", "paper.Main", "2.0"),
            JarPluginMetadataReader.read(jarFile.toFile()),
        )
    }

    @Test
    fun `reads Bukkit plugin descriptor when paper descriptor is absent`() {
        val jarFile = tempDir.resolve("example.jar")
        JarOutputStream(jarFile.outputStream()).use { jar ->
            jar.writeDescriptor("plugin.yml", "name: Example\nmain: example.Main\nversion: 1.2.3\n")
        }

        assertEquals(
            JarPluginMetadata("Example", "example.Main", "1.2.3"),
            JarPluginMetadataReader.read(jarFile.toFile()),
        )
    }

    private fun JarOutputStream.writeDescriptor(path: String, contents: String) {
        putNextEntry(JarEntry(path))
        write(contents.toByteArray())
        closeEntry()
    }
}