package gg.flyte.pluginportal.common.v4

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The plugin acts on the API's answer as given: its file, its hashes, its reasons and its sameMajor flag. */
class V4AnswersTest {
    private val sha256 = "49cecb66fa1fd22a133039a490e9c1e5095a238e7cd66eb9d2a16fe6c897550d"
    private val sha512 = "ab".repeat(64)

    private fun source(marketplace: String, url: String?, sha256: String? = null, sha512: String? = null, status: String = "downloadable") =
        V4Source(marketplace, "ver_$marketplace", status, url?.let { V4File(it, "f.jar", null, null, sha256, sha512) })

    private fun pick(download: V4Source?, vararg sources: V4Source = listOfNotNull(download).toTypedArray(), channel: String = "stable") =
        V4Pick("ver_head", "5.5.71", channel, null, "listed", sources.toList(), download)

    @Test
    fun `the download is the answer's source, checked against its strongest hash`() {
        // Modrinth is listed first, but the API chose the Spiget file because it has a hash.
        val spigot = source("spigot", "https://api.spiget.org/v2/resources/28140/versions/648014/download", sha256 = sha256)
        val plan = planDownload(pick(spigot, source("modrinth", "https://cdn.modrinth.com/a.jar"), spigot))
        assertEquals(DownloadPlan.Fetch(spigot.file!!.url!!, null, sha256, "spigot"), plan)

        val both = planDownload(pick(source("hangar", "https://hangarcdn.papermc.io/a.jar", sha256 = sha256, sha512 = sha512)))
        assertEquals(DownloadPlan.Fetch("https://hangarcdn.papermc.io/a.jar", sha512, sha256, "hangar"), both)
    }

    @Test
    fun `a file without any hash downloads only over HTTPS from a marketplace host`() {
        for (url in listOf("https://cdn.modrinth.com/data/x/a.jar", "https://hangarcdn.papermc.io/a.jar", "https://api.spiget.org/v2/resources/1/download")) {
            assertIs<DownloadPlan.Fetch>(planDownload(pick(source("modrinth", url))), url)
        }
        // GitHub release assets carry a digest, so a GitHub file without one is not trusted.
        for (url in listOf("https://example.com/a.jar", "http://cdn.modrinth.com/a.jar", "https://cdn.modrinth.com.evil.test/a.jar",
            "https://github.com/o/r/releases/download/v1/a.jar")) {
            assertIs<DownloadPlan.Refused>(planDownload(pick(source("modrinth", url))), url)
        }
    }

    @Test
    fun `a malformed hash is refused rather than skipped`() {
        val plan = planDownload(pick(source("modrinth", "https://cdn.modrinth.com/a.jar", sha256 = "abc")))
        assertIs<DownloadPlan.Refused>(plan)
    }

    @Test
    fun `no download means a manual download from the listing the API named`() {
        assertEquals(DownloadPlan.Manual("polymart"), planDownload(pick(null, source("polymart", null, status = "premium"))))
        // A source can be listed yet not downloadable; the plugin never downloads it anyway.
        assertEquals(DownloadPlan.Manual("spigot"), planDownload(pick(source("spigot", "https://api.spiget.org/x", sha256 = sha256, status = "external"))))
    }

    @Test
    fun `updateAll installs only same-major updates and reports the rest`() {
        val update = pick(null)
        fun answer(update: V4Pick?, sameMajor: Boolean, renumbered: Boolean = false, reason: String = "newest stable build for paper", project: V4ProjectRef? = V4ProjectRef("prj_1", "LuckPerms")) =
            V4PluginUpdate(project, "5.4.100", update, sameMajor, renumbered, reason)

        assertEquals(UpdateAllStep.Install(update), updateAllStep(answer(update, sameMajor = true)))
        assertEquals(UpdateAllStep.Report(update, "a new major version"), updateAllStep(answer(update, sameMajor = false)))
        assertEquals(UpdateAllStep.Report(update, "the author restarted version numbers"), updateAllStep(answer(update, sameMajor = false, renumbered = true)))
        assertEquals(UpdateAllStep.Current, updateAllStep(answer(null, sameMajor = false, reason = "up to date")))
        assertEquals(UpdateAllStep.Skip("held in config"), updateAllStep(answer(null, sameMajor = false, reason = "held in config")))
        assertEquals(UpdateAllStep.Skip("not recognised"), updateAllStep(answer(null, sameMajor = false, reason = "not recognised", project = null)))
    }

    @Test
    fun `a refusal shows the API's reason and skipped versions, and offers only overrides the plugin has a flag for`() {
        val answer = V4Resolve(V4ProjectRef("prj_1", "Legacy"), null, "no version fits this server", listOf(
            V4Skip("ver_3", "3.0", "flagged by the author", "--allow-flagged"),
            V4Skip("ver_2", "2.0", "not listed for Minecraft 1.21.4", "--force"),
            V4Skip("ver_1", "1.0", "built for folia, not paper", null),
        ), null)

        assertEquals(
            "No version of Legacy fits this server. 3.0: flagged by the author. 2.0: not listed for Minecraft 1.21.4. 1.0: built for folia, not paper.",
            answer.refusal(),
        )
        assertTrue(answer.refusal(stays = "1.0").startsWith("Legacy 1.0 stays: no version fits this server."))
        assertEquals("--ignoreMinecraftVersion", answer.offeredOverride()?.second)
        assertEquals("2.0", answer.offeredOverride()?.first?.version)
        assertTrue(answer.offeredChoice()!!.ignoreMinecraftVersion)

        assertEquals("beta", V4Resolve(answer.project, null, "up to date", listOf(V4Skip("v", "2.0-beta", "beta", "--channel beta")), null).offeredChoice()?.channel)
    }

    private val notSpigot = "built for folia/paper/velocity, not spigot"
    private val via = V4Resolve(V4ProjectRef("prj_via", "ViaVersion"), null, "no version fits this server", listOf(
        V4Skip("ver_3", "5.12.3", notSpigot, null),
        V4Skip("ver_2", "5.12.2", notSpigot, null),
        V4Skip("ver_1", "5.12.1", notSpigot, null),
        V4Skip("ver_0", "5.12.0", notSpigot, null),
        V4Skip("ver_s1", "5.12.4-SNAPSHOT+1147", notSpigot, null, prerelease = true),
        V4Skip("ver_s0", "5.12.4-SNAPSHOT+1146", "not listed for Minecraft 1.21.4", "--force", prerelease = true),
    ), null, alternative = V4Alternative("spigot", "5.12.2"))

    @Test
    fun `builds that share a version number are named once, before the three-version limit`() {
        val why = "needs Minecraft 26.1 or newer"
        // Five builds with three numbers, as a project with one build per server type lists them.
        val builds = listOf("1.5.120", "1.5.120", "1.5.120", "1.5.119", "1.5.118")
            .mapIndexed { index, number -> V4Skip("ver_$index", number, why, "--force") }
        val answer = V4Resolve(V4ProjectRef("prj_chunky", "Chunky"), null, "up to date", builds, null)

        assertEquals("1.5.120, 1.5.119, 1.5.118: $why.", answer.skippedText())
        assertEquals(listOf("1.5.120, 1.5.119, 1.5.118: $why."), answer.refusalParts().reasons)
        assertEquals("1.5.120: $why.", answer.copy(skipped = builds.take(3)).skippedText())
    }

    @Test
    fun `a refusal merges versions that share a reason, then names the marketplace that fits, without prereleases`() {
        assertEquals(listOf(
            "No version of ViaVersion fits this server.",
            "5.12.3, 5.12.2, 5.12.1: $notSpigot.",
            "SpigotMC has 5.12.2 for this server.",
        ), via.refusalParts().lines)
        assertEquals(via.refusalParts().lines.joinToString(" "), via.refusal())
        assertNull(V4Resolve(via.project, null, "up to date", listOf(V4Skip("v", "3.0", "flagged", "--allow-flagged")), null).offeredChoice())
    }

    @Test
    fun `without another marketplace, prerelease reasons follow, three lines at most`() {
        val alone = via.copy(alternative = null, skipped = via.skipped!! + V4Skip("ver_b", "5.13.0-beta", "beta", "--channel beta", prerelease = true))
        assertNull(alone.refusalParts().elsewhere)
        assertEquals(listOf(
            "5.12.3, 5.12.2, 5.12.1: $notSpigot.",
            "5.12.4-SNAPSHOT+1146: not listed for Minecraft 1.21.4.",
            "5.13.0-beta: beta.",
        ), alone.refusalParts().reasons)
        assertEquals(alone.refusalParts().reasons.joinToString(" "), alone.skippedText())
    }

    @Test
    fun `an exact version is already installed only when the answer's file is the installed file`() {
        val local = LocalPlugin("prj_1", "28140", "LuckPerms", "5.5.71", MarketplacePlatform.SPIGOTMC, sha256, sha512, 0, versionId = "ver_spigot")
        assertTrue(PluginChanges.isInstalledFile(local, pick(source("spigot", "https://api.spiget.org/x", sha256 = sha256.uppercase()))))
        assertFalse(PluginChanges.isInstalledFile(local, pick(source("spigot", "https://api.spiget.org/x", sha256 = "0".repeat(64)))))
        // No hash in the answer: the catalog version decides, never the version string.
        assertTrue(PluginChanges.isInstalledFile(local, pick(source("spigot", "https://api.spiget.org/x"))))
        assertFalse(PluginChanges.isInstalledFile(local.copy(versionId = null), pick(source("spigot", "https://api.spiget.org/x"))))
    }

    @Test
    fun `dependencies the catalog knows become exact installs, matched by the depend name`() {
        val answer = V4Resolve(V4ProjectRef("prj_p", "Multiverse-Portals"), null, "x", emptyList(), null, listOf(
            V4Dependency("Multiverse-Core", V4ProjectRef("prj_core", "Multiverse-Core")),
            V4Dependency("Vault", null),
        ))
        val known = answer.knownDependencies()
        assertEquals(gg.flyte.pluginportal.common.util.DependencyHint("Multiverse-Core", "/pp install Multiverse-Core", "/pp install prj_core --byId", install = true),
            gg.flyte.pluginportal.common.util.dependencyHint("multiverse-core", known, null, "pp"))
        assertFalse(gg.flyte.pluginportal.common.util.dependencyHint("Vault", known, null, "pp").install)
    }

    @Test
    fun `version completion lists versions that fit first, each group newest first`() {
        fun v(number: String, skip: String? = null) = V4ListedVersion("ver_$number", number, "stable", null, listOf("modrinth"), "listed", skip?.let { V4VersionSkip(it, null) })
        assertEquals(listOf("2.1", "2.0", "3.0", "2.2-beta"),
            listOf(v("3.0", "not listed for Minecraft 1.21.4"), v("2.2-beta", "beta"), v("2.1"), v("2.0")).suggestions())
    }

    @Test
    fun `projects become chat entries per marketplace, with the project as their entry`() {
        val project = V4Project("prj_DzpiPpG2St7w", "LuckPerms", "Permissions", "lucko", null, 11990208, listOf("paper"), listings = listOf(
            V4Listing("spigot", "28140", "LuckPerms", "Luck", "https://www.spigotmc.org/resources/28140", 9075203, "downloadable",
                rating = V4Rating(1087, 4.7), updatedAt = "2026-08-06T19:38:34.000Z"),
            V4Listing("modrinth", "Vebnzrzj", "LuckPerms", "lucko", null, 3214416, "downloadable", summary = "Modrinth summary", followers = 1790),
            V4Listing("polymart", "3630", "LuckPerms", "x", null, 1, "premium", price = V4Price(4.99, "USD")),
            V4Listing("github", "LuckPerms/LuckPerms", "LuckPerms", "lucko", null, 0, "downloadable"),
        )).toPlugin()

        assertEquals("prj_DzpiPpG2St7w", project.id)
        assertEquals("28140", project.platform(MarketplacePlatform.SPIGOTMC)?.platformId)
        assertEquals("Luck", project.platform(MarketplacePlatform.SPIGOTMC)?.author)
        assertEquals("Vebnzrzj", project.platform(MarketplacePlatform.MODRINTH)?.platformId)
        assertEquals(listOf(MarketplacePlatform.MODRINTH, MarketplacePlatform.SPIGOTMC, MarketplacePlatform.POLYMART), project.platforms.available)

        // Each listing keeps its own stats for the view hover.
        val spigot = project.platforms.spigotmc!!
        assertEquals(gg.flyte.pluginportal.common.types.SpigotMCRating(1087, 4.7), spigot.rating)
        assertEquals(java.time.Instant.parse("2026-08-06T19:38:34Z"), spigot.lastModified?.toInstant())
        assertEquals("Permissions", spigot.description)
        assertEquals(1790, project.platforms.modrinth!!.followers)
        assertEquals("Modrinth summary", project.platforms.modrinth!!.description)
        assertEquals(gg.flyte.pluginportal.common.types.PolymartPremium(4.99, "USD"), project.platforms.polymart!!.premium)

        // Search and project lookups return this same object inside a cursor list.
        val list = assertIs<V4Answer.Ok<V4ProjectList>>(answerOf(200,
            """{"object":"list","url":"/v4/search","data":[{"id":"prj_1","name":"X","downloads":1,"listings":[{"marketplace":"hangar","id":"X","downloads":1,"status":"downloadable","stars":12}]}],"hasMore":true,"nextCursor":"2.abc"}""",
            V4ProjectList::class.java)).value
        assertTrue(list.hasMore)
        assertEquals("2.abc", list.nextCursor)
        assertEquals(12, list.data.single().toPlugin().platforms.hangar!!.stars)
    }
}
