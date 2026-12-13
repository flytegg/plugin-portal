package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.HashType
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManualUpdateReconcilerTest {
    @TempDir lateinit var root: File
    private val plugin = LocalPlugin("entry", "listing", "Example", "1", MarketplacePlatform.MODRINTH,
        "old", "older", 1, projectId = "prj_1", versionId = "ver_1", descriptorIdentity = "unique-id")
    private val recovered = mutableListOf<LocalPlugin>()
    private val pending = mutableListOf<PendingManualUpdate>()
    private val deleted = mutableListOf<LocalPlugin>()

    private fun jar(path: String, id: String = "unique-id"): ManualUpdateJar {
        val file = root.resolve(path).apply { writeText("same bytes") }
        return ManualUpdateJar(file, HashType.SHA256.hash(file), id, "EXAMPLE", "2")
    }

    private fun reconcile(plugins: List<LocalPlugin>, vararg jars: ManualUpdateJar) =
        reconcileManualUpdates(plugins, jars.toList(), { p, j -> recovered += p.recoveredWith(j) }, pending::add, deleted::add)

    @Test fun `only a unique descriptor relinks the hashes and clears the catalog version`() {
        val replacement = jar("new.jar")
        reconcile(listOf(plugin), replacement, jar("other.jar", "other"))
        val linked = recovered.single()
        assertEquals("2", linked.version)
        assertEquals(plugin.projectId, linked.projectId)
        assertNull(linked.versionId)
        assertEquals(replacement.sha256, linked.toInstalled().sha256)
        assertEquals(HashType.SHA512.hash(replacement.file), linked.toInstalled().sha512)
        assertTrue(pending.isEmpty())
    }

    @Test fun `an unrelated jar does not retain a deleted plugin even with the same display name`() {
        reconcile(listOf(plugin), jar("other.jar", "other-id"))
        assertEquals(listOf(plugin), deleted)
        assertTrue(pending.isEmpty())
    }

    @Test fun `two files with the recorded identity need review even with identical bytes`() {
        reconcile(listOf(plugin), jar("first.jar"), jar("second.jar"))
        assertEquals(2, pending.single().candidates.size)
        assertTrue(recovered.isEmpty())
    }

    @Test fun `a jar shared by two listings needs review for both`() {
        reconcile(listOf(plugin, plugin.copy(platformId = "other")), jar("new.jar"))
        assertEquals(2, pending.size)
        assertTrue(recovered.isEmpty())
    }

    @Test fun `a case insensitive display name alone requires review and skips the API`() {
        reconcile(listOf(plugin.copy(descriptorIdentity = null)), jar("new.jar"))
        val flagged = pending.single().plugin
        assertTrue(flagged.manualUpdateUnresolved)
        assertEquals(emptyMap(), MarketplacePluginCache.checkUpdates(listOf(flagged)))
        assertTrue(recovered.isEmpty())
    }
}
