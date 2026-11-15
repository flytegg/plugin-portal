package gg.flyte.pluginportal.common.types

import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import java.time.Instant
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull

/** Dashboard and proxy installs return text, so the notes a console sees after an install must be in it. */
class ChangeNotesTest {
    private val core = VersionDependency("3wmN97b8", "Multiverse-Core", "multiverse-core")

    @Test
    fun `a default-channel beta with missing dependencies reports the beta, then the project to install or a search`() {
        val beta = version("5.0.0-beta.2", channel = "beta", dependencies = listOf(core))
        val notes = changeNotes("Multiverse-Portals", beta, defaultChannel = true, ignoredMinecraft = false, minecraftVersion = "1.21.11",
            missingDependencies = listOf("Multiverse-Core", "Vault"), marketplace = MarketplacePlatform.MODRINTH)!!
        val (prerelease, known, unknown) = listOf("5.0.0-beta.2", "Multiverse-Core", "Vault").map(notes::indexOf)
        assertTrue(prerelease in 0 until known && known < unknown, notes)
        // A person reads the result, so the dependency is named by its project name and marketplace, not its ID.
        assertTrue("Install Multiverse-Core from Modrinth" in notes, notes)
        assertFalse(core.platformId in notes, notes)
        assertTrue("Search for Vault" in notes, notes)
    }

    @Test
    fun `a chosen channel gets no prerelease notice, and a stable build with nothing missing has no notes`() {
        val beta = version("5.0.0-beta.2", channel = "beta")
        assertNull(changeNotes("X", beta, defaultChannel = false, ignoredMinecraft = false, minecraftVersion = "1.21.11", missingDependencies = emptyList(), marketplace = MarketplacePlatform.MODRINTH))
        assertNull(changeNotes("X", version("5.0.0"), defaultChannel = true, ignoredMinecraft = false, minecraftVersion = "1.21.11", missingDependencies = emptyList(), marketplace = MarketplacePlatform.MODRINTH))
    }

    @Test
    fun `skipping the Minecraft check warns when the build does not list this server's version`() {
        val old = version("4.0", mc = listOf("1.20.4"))
        assertEquals(
            "X 4.0 lists Minecraft 1.20.4, not 1.21.11. It may not load; check the console after a restart.",
            changeNotes("X", old, defaultChannel = false, ignoredMinecraft = true, minecraftVersion = "1.21.11", missingDependencies = emptyList(), marketplace = MarketplacePlatform.HANGAR),
        )
    }

    private fun version(number: String, channel: String? = "release", mc: List<String>? = null, dependencies: List<VersionDependency>? = null) = Version(
        versionNumber = number,
        releasedAt = Date.from(Instant.parse("2026-10-01T00:00:00Z")),
        releaseChannel = channel,
        downloadURL = "https://example.com/$number.jar",
        supportedVersions = null,
        mcVersions = mc,
        serverTypes = arrayOf(ServerType.PAPER),
        sha256 = null,
        dependencies = dependencies,
    )
}
