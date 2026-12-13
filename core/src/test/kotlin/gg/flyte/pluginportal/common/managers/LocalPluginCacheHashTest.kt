package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.HashType
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir

class LocalPluginCacheHashTest {
    @TempDir
    lateinit var tempDir: Path

    @BeforeEach
    fun clearCacheBefore() = LocalPluginCache.clear()

    @AfterEach
    fun clearCacheAfter() = LocalPluginCache.clear()

    @Test
    fun `custom managed filenames are identified by content hash`() {
        val managedFile = tempDir.resolve("anything-custom.jar").toFile().apply { writeText("managed content") }
        val unmanagedFile = tempDir.resolve("[PP] Example (MODRINTH).jar").toFile().apply { writeText("unmanaged content") }
        val managedHash = HashType.SHA256.hash(managedFile)
        LocalPluginCache.add(
            LocalPlugin(
                entryId = "entry-id",
                platformId = "project-id",
                name = "Example",
                version = "1.0",
                platform = MarketplacePlatform.MODRINTH,
                sha256 = managedHash.uppercase(),
                sha512 = "sha512",
                installedAt = 1L,
            )
        )

        assertTrue(LocalPluginCache.hasPluginByHash(managedHash))
        assertFalse(LocalPluginCache.hasPluginByHash(HashType.SHA256.hash(unmanagedFile)))
    }
}