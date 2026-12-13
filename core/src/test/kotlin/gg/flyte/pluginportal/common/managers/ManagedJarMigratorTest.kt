package gg.flyte.pluginportal.common.managers

import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class ManagedJarMigratorTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `renames a recognized source while leaving unrelated files untouched`() {
        val source = tempDir.resolve("legacy.jar").toFile().apply { writeText("managed") }
        val unrelated = tempDir.resolve("external.jar").toFile().apply { writeText("external") }

        val result = migrateManagedJars(tempDir.toFile(), listOf(JarRenameRequest(source, "custom.jar")))

        assertEquals(1, result.renamed.size)
        assertFalse(source.exists())
        assertTrue(tempDir.resolve("custom.jar").toFile().exists())
        assertTrue(unrelated.exists())
    }

    @Test
    fun `never follows a symbolic link or moves a staged file`() {
        val installed = tempDir.resolve("installed.jar").apply { writeText("original") }
        val link = java.nio.file.Files.createSymbolicLink(tempDir.resolve("link.jar"), installed)
        val staged = tempDir.resolve("updates").toFile().apply { mkdir() }.resolve("staged.jar").apply { writeText("new") }
        val result = migrateManagedJars(tempDir.toFile(), listOf(
            JarRenameRequest(link.toFile(), "other.jar"),
            JarRenameRequest(staged, "moved.jar"),
            JarRenameRequest(installed.toFile(), "link.jar"),
        ))
        assertEquals(2, result.failures.size)
        assertEquals(1, result.conflicts.size)
        assertTrue(staged.exists())
        assertEquals("original", link.toFile().readText())
    }

    @Test
    fun `same destination is a no-op`() {
        val source = tempDir.resolve("custom.jar").toFile().apply { writeText("managed") }

        val result = migrateManagedJars(tempDir.toFile(), listOf(JarRenameRequest(source, "custom.jar")))

        assertEquals(listOf(source), result.unchanged)
        assertTrue(result.renamed.isEmpty())
    }

    @Test
    fun `existing destination is never overwritten`() {
        val source = tempDir.resolve("legacy.jar").toFile().apply { writeText("managed") }
        val target = tempDir.resolve("custom.jar").toFile().apply { writeText("unrelated") }

        val result = migrateManagedJars(tempDir.toFile(), listOf(JarRenameRequest(source, target.name)))

        assertTrue(source.exists())
        assertEquals("unrelated", target.readText())
        assertEquals(1, result.conflicts.size)
    }

    @Test
    fun `duplicate destinations are rejected before any source moves`() {
        val first = tempDir.resolve("first.jar").toFile().apply { writeText("first") }
        val second = tempDir.resolve("second.jar").toFile().apply { writeText("second") }

        val result = migrateManagedJars(
            tempDir.toFile(),
            listOf(JarRenameRequest(first, "custom.jar"), JarRenameRequest(second, "custom.jar")),
        )

        assertTrue(first.exists())
        assertTrue(second.exists())
        assertEquals(2, result.conflicts.size)
        assertTrue(result.renamed.isEmpty())
    }

    @Test
    fun `migration opt out leaves files unchanged`() {
        val optedOutSource = tempDir.resolve("opted-out.jar").toFile().apply { writeText("opted-out") }

        val optedOutResult = migrateManagedJars(
            tempDir.toFile(),
            listOf(JarRenameRequest(optedOutSource, "custom.jar")),
            renameExisting = false,
        )

        assertTrue(optedOutSource.exists())
        assertEquals(listOf(optedOutSource), optedOutResult.unchanged)
    }

    @Test
    fun `one source cannot be migrated to multiple destinations`() {
        val source = tempDir.resolve("legacy.jar").toFile().apply { writeText("managed") }

        val result = migrateManagedJars(
            tempDir.toFile(),
            listOf(JarRenameRequest(source, "first.jar"), JarRenameRequest(source, "second.jar")),
        )

        assertTrue(source.exists())
        assertEquals(2, result.conflicts.size)
        assertTrue(result.renamed.isEmpty())
    }

    @Test
    fun `missing source and unsafe destination are reported without moving files`() {
        val missing = tempDir.resolve("missing.jar").toFile()
        val source = tempDir.resolve("source.jar").toFile().apply { writeText("managed") }

        val result = migrateManagedJars(
            tempDir.toFile(),
            listOf(JarRenameRequest(missing, "new.jar"), JarRenameRequest(source, "../outside.jar")),
        )

        assertEquals(2, result.failures.size)
        assertTrue(source.exists())
        assertFalse(tempDir.parent.resolve("outside.jar").toFile().exists())
    }
}