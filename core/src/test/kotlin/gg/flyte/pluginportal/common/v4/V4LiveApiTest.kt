package gg.flyte.pluginportal.common.v4

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.HashType
import gg.flyte.pluginportal.common.util.downloadJar
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The client against a running API, such as the local dev stack:
 * `PLUGINPORTAL_LIVE_API=http://localhost:3001 ./gradlew :core:test --tests '*V4LiveApiTest*'`.
 * Skipped without that variable. The download step fetches a real JAR from a marketplace.
 */
class V4LiveApiTest {
    private val live: String? = System.getenv("PLUGINPORTAL_LIVE_API")
    private val paper = V4Server("paper", "1.21.4", 21)
    private val previous = V4Api.baseUrl
    private val previousExcluded = V4Api.excluded
    @TempDir lateinit var root: File

    @BeforeEach fun point() {
        assumeTrue(!live.isNullOrBlank(), "PLUGINPORTAL_LIVE_API is not set")
        V4Api.baseUrl = { live!! }
    }

    @AfterEach fun restore() { V4Api.baseUrl = previous; V4Api.excluded = previousExcluded }

    @Test
    fun `search, project, resolve, download with hash check, identify and updates all answer from v4`() {
        val search = assertIs<V4Answer.Ok<V4ProjectList>>(V4Api.search("luckperms", paper, limit = 5)).value
        val luckPerms = search.data.first()
        assertEquals("LuckPerms", luckPerms.name)
        assertTrue(luckPerms.id.startsWith("prj_"), luckPerms.id)
        assertTrue(luckPerms.listings.orEmpty().any { it.marketplace == "spigot" && it.rating != null }, luckPerms.toString())

        val project = assertIs<V4Answer.Ok<V4Project>>(V4Api.project("modrinth:Vebnzrzj")).value
        assertEquals(luckPerms.id, project.id)
        assertNotNull(project.toPlugin().platform(MarketplacePlatform.MODRINTH))
        assertIs<V4Answer.Problem>(V4Api.project("modrinth:no-such-project-zz"))

        val resolved = assertIs<V4Answer.Ok<V4Resolve>>(V4Api.resolve(ResolveQuery(project.id), paper)).value
        val pick = assertNotNull(resolved.pick, resolved.reason)
        println("resolve: ${pick.version} from ${pick.download?.marketplace}: ${resolved.reason}")
        val plan = assertIs<DownloadPlan.Fetch>(planDownload(pick))

        val jar = downloadJar(URL(plan.url), File(root, "LuckPerms.jar"), listOf(ServerType.PAPER), plan.sha256, expectedSha512 = plan.sha512)
        val hashes = JarHashes(HashType.SHA256.hash(jar), HashType.SHA512.hash(jar))

        val identified = assertNotNull(V4Identify.identify(listOf(hashes, JarHashes("0".repeat(64), "0".repeat(128)))))
        assertEquals(project.id, identified[hashes]?.project?.id)
        assertEquals(pick.version, identified[hashes]?.version)
        assertNull(identified[JarHashes("0".repeat(64), "0".repeat(128))])

        // A record 3.x wrote, an older major, the file just downloaded (by hash only) and an unknown plugin, in one request.
        val legacy = LocalPlugin("68813756d1528bfc8a6782f6", "28140", "LuckPerms", "5.4.100", MarketplacePlatform.SPIGOTMC, "", "", 0)
        val installed = listOf(
            legacy.toInstalled(),
            legacy.copy(version = "4.0.0").toInstalled(),
            V4InstalledPlugin(sha256 = hashes.sha256, sha512 = hashes.sha512, version = pick.version),
            V4InstalledPlugin(ref = "spigot:999999999", version = "1.0"),
        )
        val updates = assertIs<V4Answer.Ok<V4Updates>>(V4Api.updates(installed, paper)).value.plugins
        assertEquals(4, updates.size)
        assertIs<UpdateAllStep.Install>(updateAllStep(updates[0]), updates[0].toString())
        // An older major gets the newest build of its own major when one exists; a newer major is only reported.
        val olderMajor = updates[1]
        val offered = assertNotNull(olderMajor.update, olderMajor.toString())
        val step = updateAllStep(olderMajor)
        assertTrue(step is UpdateAllStep.Install || step is UpdateAllStep.Report, olderMajor.toString())
        assertEquals(offered.version.substringBefore('.') == "4", step is UpdateAllStep.Install, olderMajor.toString())
        assertEquals(UpdateAllStep.Current, updateAllStep(updates[2]), updates[2].toString())
        assertEquals(UpdateAllStep.Skip("not recognised"), updateAllStep(updates[3]))

        // Turned-off marketplaces never come back; the tracked one wins a tie.
        V4Api.excluded = { listOf(MarketplacePlatform.MODRINTH) }
        try {
            val excluded = assertIs<V4Answer.Ok<V4Resolve>>(V4Api.resolve(ResolveQuery(project.id), paper)).value
            assertTrue(excluded.pick?.sources.orEmpty().none { it.marketplace == "modrinth" }, excluded.toString())
            val listed = assertIs<V4Answer.Ok<V4VersionList>>(V4Api.versions(project.id, server = paper, limit = 5)).value.data
            assertTrue(listed.isNotEmpty() && listed.none { "modrinth" in it.marketplaces.orEmpty() }, listed.toString())
        } finally { V4Api.excluded = { emptyList() } }
        val preferred = assertIs<V4Answer.Ok<V4Resolve>>(V4Api.resolve(ResolveQuery(project.id, prefer = MarketplacePlatform.SPIGOTMC), paper)).value
        println("prefer spigot: ${preferred.pick?.download?.marketplace} ${preferred.pick?.version}; dependencies ${preferred.dependencies}")
        assertTrue(preferred.dependencies != null, "resolve returns dependencies")
        val versions = assertIs<V4Answer.Ok<V4VersionList>>(V4Api.versions(project.id, server = paper, limit = 10)).value
        println("versions: ${versions.data.suggestions().take(5)}")
        // The list shows versions as resolve's pick does.
        assertTrue(versions.data.any { it.version == pick.version && it.skip == null }, versions.toString())
        assertTrue(versions.hasMore && versions.nextCursor != null, "a cursor list")

        // Nothing newer than the running version: no pick, and the API says why.
        val current = assertIs<V4Answer.Ok<V4Resolve>>(V4Api.resolve(ResolveQuery(project.id, current = pick.version), paper)).value
        assertNull(current.pick)
        assertNull(current.update)
        assertEquals("up to date", current.reason)
    }
}
