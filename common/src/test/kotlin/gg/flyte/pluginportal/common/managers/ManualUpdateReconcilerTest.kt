package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.ModrinthPlatformEntry
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.JarPluginMetadata
import java.io.File
import java.time.Instant
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ManualUpdateReconcilerTest {
    @Test
    fun `recognized artifact hash authoritatively refreshes version and cache hash`() {
        val saved = plugin()
        val jar = jar("replacement-hash").copy(
            recognized = RecognizedJar(
                pluginName = "Example",
                version = "2.0",
                platforms = mapOf(
                    MarketplacePlatform.MODRINTH to RecognizedPlatformIdentity("project-id", "new-entry-id")
                ),
            )
        )

        val reconciliation = reconcileManualUpdates(listOf(saved), listOf(jar))
        val recovered = reconciliation.recovered.single().plugin.recoveredWith(jar)

        assertEquals("2.0", recovered.version)
        assertEquals("replacement-hash", recovered.sha256)
        assertEquals("new-entry-id", recovered.entryId)
        assertEquals(emptyList(), reconciliation.pending)
        assertEquals(emptyList(), reconciliation.unresolved)
    }

    @Test
    fun `unique previously saved descriptor match recovers manual replacement`() {
        val saved = plugin(descriptorName = "Example", descriptorMainClass = "example.Main")
        val jar = jar("replacement-hash", JarPluginMetadata("Example", "example.Main", "2.0"))

        val reconciliation = reconcileManualUpdates(listOf(saved), listOf(jar))
        val recovered = reconciliation.recovered.single().plugin.recoveredWith(jar)

        assertEquals("2.0", recovered.version)
        assertEquals("replacement-hash", recovered.sha256)
        assertEquals("Example", recovered.descriptorName)
        assertEquals(emptyList(), reconciliation.pending)
    }

    @Test
    fun `descriptor matches shared by multiple identities require confirmation`() {
        val saved = listOf(
            plugin(platformId = "first-id", descriptorName = "Example", descriptorMainClass = "example.Main"),
            plugin(platformId = "second-id", descriptorName = "Example", descriptorMainClass = "example.Main"),
        )
        val jar = jar("replacement-hash", JarPluginMetadata("Example", "example.Main", "2.0"))

        val reconciliation = reconcileManualUpdates(saved, listOf(jar))

        assertEquals(emptyList(), reconciliation.recovered)
        assertEquals(2, reconciliation.pending.size)
        assertEquals(listOf("replacement-hash"), reconciliation.pending.first().candidates.map { it.sha256 })
    }

    @Test
    fun `marketplace-name-only matches require administrator confirmation`() {
        val saved = plugin()
        val jar = jar("replacement-hash", JarPluginMetadata("Example", "example.Main", "2.0"))

        val reconciliation = reconcileManualUpdates(listOf(saved), listOf(jar))

        assertEquals(emptyList(), reconciliation.recovered)
        assertEquals(listOf(saved), reconciliation.pending.map { it.plugin })
        assertEquals(emptyList(), reconciliation.unresolved)
    }

    @Test
    fun `unrecognized unrelated jar leaves old identity unresolved`() {
        val saved = plugin(descriptorName = "Example", descriptorMainClass = "example.Main")
        val jar = jar("unrelated-hash", JarPluginMetadata("Other", "other.Main", "1.0"))

        val reconciliation = reconcileManualUpdates(listOf(saved), listOf(jar))

        assertEquals(emptyList(), reconciliation.recovered)
        assertEquals(emptyList(), reconciliation.pending)
        assertEquals(listOf(saved), reconciliation.unresolved)
    }

    @Test
    fun `recovered marketplace version continues to expose later update targets`() {
        val saved = plugin()
        val jar = jar("replacement-hash").copy(
            recognized = RecognizedJar(
                pluginName = "Example",
                version = "2.0",
                platforms = mapOf(
                    MarketplacePlatform.MODRINTH to RecognizedPlatformIdentity("project-id", "entry-id")
                ),
            )
        )
        val recovered = saved.recoveredWith(jar)
        val latest = Version(
            versionNumber = "3.0",
            releasedAt = Date.from(Instant.parse("2026-06-02T00:00:00Z")),
            releaseChannel = "release",
            downloadURL = null,
            supportedVersions = null,
            serverTypes = arrayOf(ServerType.PAPER),
            sha256 = "latest-hash",
        )
        val platform = ModrinthPlatformEntry(
            entryId = "entry-id",
            platform = MarketplacePlatform.MODRINTH,
            platformId = "project-id",
            author = "author",
            description = null,
            iconURL = null,
            downloads = 0,
            lastModified = null,
            versions = listOf(latest),
            followers = 0,
            lastSynced = Date.from(Instant.parse("2026-06-02T00:00:00Z")),
        )

        val target = recovered.targetUpdateVersion(platform, listOf(ServerType.PAPER), null) { listOf(latest) }
        val unresolvedTarget = recovered.copy(manualUpdateUnresolved = true)
            .targetUpdateVersion(platform, listOf(ServerType.PAPER), null) { listOf(latest) }

        assertEquals("3.0", target?.versionNumber)
        assertNull(unresolvedTarget)
    }

    private fun plugin(
        platformId: String = "project-id",
        descriptorName: String? = null,
        descriptorMainClass: String? = null,
    ) = LocalPlugin(
        entryId = "entry-id",
        platformId = platformId,
        name = "Example",
        version = "1.0",
        platform = MarketplacePlatform.MODRINTH,
        sha256 = "old-hash-$platformId",
        sha512 = "old-sha512-$platformId",
        installedAt = 1L,
        descriptorName = descriptorName,
        descriptorMainClass = descriptorMainClass,
    )

    private fun jar(hash: String, metadata: JarPluginMetadata? = null) = ManualUpdateJar(
        file = File("$hash.jar"),
        sha256 = hash,
        sha512 = "sha512-$hash",
        metadata = metadata,
    )
}