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
    private val held = mutableListOf<DuplicateJars>()
    private val deleted = mutableListOf<LocalPlugin>()

    private fun jar(path: String, id: String = "unique-id"): ManualUpdateJar {
        val file = root.resolve(path).apply { writeText("same bytes") }
        return ManualUpdateJar(file, HashType.SHA256.hash(file), id, "EXAMPLE", "2")
    }

    private fun reconcile(plugins: List<LocalPlugin>, vararg jars: ManualUpdateJar) =
        reconcileManualUpdates(plugins, jars.toList(), { p, j -> recovered += p.recoveredWith(j) }, held::add, deleted::add)

    @Test fun `only a unique descriptor relinks the hashes and clears the catalog version`() {
        val replacement = jar("new.jar")
        reconcile(listOf(plugin), replacement, jar("other.jar", "other"))
        val linked = recovered.single()
        assertEquals("2", linked.version)
        assertEquals(plugin.projectId, linked.projectId)
        assertNull(linked.versionId)
        assertEquals(replacement.sha256, linked.toInstalled().sha256)
        assertEquals(HashType.SHA512.hash(replacement.file), linked.toInstalled().sha512)
        assertTrue(held.isEmpty())
    }

    @Test fun `an unrelated jar does not retain a deleted plugin even with the same display name`() {
        reconcile(listOf(plugin), jar("other.jar", "other-id"))
        assertEquals(listOf(plugin), deleted)
        assertTrue(held.isEmpty())
    }

    @Test fun `two files with the plugin's identity hold it out of update checks, even with identical bytes`() {
        reconcile(listOf(plugin), jar("first.jar"), jar("second.jar"))
        val duplicate = held.single()
        assertEquals(listOf("first.jar", "second.jar"), duplicate.files.map { it.file.name }.sorted())
        assertTrue(duplicate.plugin.manualUpdateUnresolved)
        assertEquals(emptyMap(), MarketplacePluginCache.checkUpdates(listOf(duplicate.plugin)))
        assertTrue(recovered.isEmpty())
    }

    @Test fun `a jar matching two entries for the same plugin goes to the newest and forgets the other`() {
        val older = plugin.copy(platformId = "older", installedAt = 1)
        val newer = plugin.copy(platformId = "newer", installedAt = 2)
        reconcile(listOf(older, newer), jar("new.jar"))
        assertEquals("newer", recovered.single().platformId)
        assertEquals(listOf(older), deleted)
    }

    @Test fun `a JAR with an entry's ID goes to it before a newer entry matched only by name`() {
        val bridge = plugin.copy(platformId = "bridge", name = "Example", descriptorIdentity = null, installedAt = 2)
        reconcile(listOf(plugin, bridge), jar("new.jar"))
        assertEquals(plugin.platformId, recovered.single().platformId)
        assertEquals(listOf(bridge), deleted)
    }

    @Test fun `a second JAR with the plugin's ID or bytes holds it, and its own JAR alone does not`() {
        val tracked = plugin.copy(sha256 = jar("tracked.jar").sha256)
        val own = jar("tracked.jar")
        assertNull(copiesBeside(tracked, listOf(own, jar("other.jar", "other-id").copy(sha256 = "other"))))
        val held = copiesBeside(tracked, listOf(own, jar("copy.jar").copy(sha256 = "copy")))!!
        assertEquals(listOf("copy.jar", "tracked.jar"), held.files.map { it.file.name }.sorted())
        assertTrue(held.plugin.manualUpdateUnresolved)
        assertEquals(2, copiesBeside(tracked.copy(descriptorIdentity = null), listOf(own, jar("same-bytes.jar")))?.files?.size)
    }

    @Test fun `a JAR that only the titles of two different projects match stays untracked`() {
        val bridge = plugin.copy(descriptorIdentity = null, name = "EXAMPLE")
        val other = bridge.copy(entryId = "other", platformId = "other", projectId = "prj_2", installedAt = 2)
        reconcile(listOf(bridge, other), jar("new.jar", "other-id"))
        assertTrue(recovered.isEmpty())
        assertEquals(setOf(bridge, other), deleted.toSet())
    }

    @Test fun `an entry saved before identities links by the plugin's name, ignoring case`() {
        reconcile(listOf(plugin.copy(descriptorIdentity = null)), jar("new.jar", "other-id"))
        assertEquals("other-id", recovered.single().descriptorIdentity)
        assertTrue(held.isEmpty())
    }
}
