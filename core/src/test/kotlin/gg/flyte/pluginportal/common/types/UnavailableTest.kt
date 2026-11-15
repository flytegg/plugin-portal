package gg.flyte.pluginportal.common.types

import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.bukkitServerTypePreference
import java.time.Instant
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UnavailableTest {
    private val paper = bukkitServerTypePreference(ServerType.PAPER)
    private val spigot = bukkitServerTypePreference(ServerType.SPIGOT)
    private val folia = bukkitServerTypePreference(ServerType.FOLIA)
    private val velocity = listOf(ServerType.VELOCITY)

    @Test
    fun `a compatible beta is offered when the release channel only fits other minecraft versions`() {
        val beta = version("1.0.1", "2026-10-01T00:00:00Z", ServerType.PAPER, channel = "beta", mc = listOf("1.21.11"))
        val versions = listOf(beta, version("1.0.0", "2026-09-24T00:00:00Z", ServerType.PAPER, mc = listOf("26.2")))

        assertNull(versions.newestCompatibleVersion("release", paper, "1.21.11"))
        val reason = versions.whyUnavailable("release", paper, "1.21.11")

        assertEquals(Unavailable.Prerelease(beta), reason)
        assertEquals("/pp install \"Enchanted Timber\" --from modrinth --channel beta --byId", reason.choice!!.installCommand("Enchanted Timber", MarketplacePlatform.MODRINTH))
        assertEquals(
            "No stable build of Timber is compatible with Minecraft 1.21.11 on Paper. The beta build 1.0.1 is.",
            reason.describe("Timber", paper, "1.21.11"),
        )
        assertEquals(beta, versions.newestCompatibleVersion("beta", paper, "1.21.11"))
        assertEquals(beta, versions.newestCompatibleVersion(null, paper, "1.21.11"))
    }

    @Test
    fun `prerelease notice names the channel only for prereleases`() {
        assertEquals(
            "Installed Enchanted Timber 2.1.0-beta.3. This plugin has no stable release for your server, so this is a beta.",
            version("2.1.0-beta.3", "2026-10-01T00:00:00Z", ServerType.PAPER, channel = "beta").prereleaseNotice("Enchanted Timber"),
        )
        assertEquals(
            "Installed X 3.0-alpha. This plugin has no stable release for your server, so this is an alpha.",
            version("3.0-alpha", "2026-10-01T00:00:00Z", ServerType.PAPER, channel = "alpha").prereleaseNotice("X"),
        )
        assertNull(version("2.0", "2026-10-01T00:00:00Z", ServerType.PAPER).prereleaseNotice("X"))
        assertNull(version("2.0", "2026-10-01T00:00:00Z", ServerType.PAPER, channel = null).prereleaseNotice("X"))
    }

    @Test
    fun `a beta is offered before a newer alpha`() {
        val alpha = version("3.0-alpha", "2026-06-03T00:00:00Z", ServerType.PAPER, channel = "alpha")
        val beta = version("2.0-beta", "2026-06-02T00:00:00Z", ServerType.PAPER, channel = "beta")

        assertEquals(Unavailable.Prerelease(beta), listOf(alpha, beta).whyUnavailable(null, paper, null))
        assertEquals(Unavailable.Prerelease(alpha), listOf(alpha).whyUnavailable(null, paper, null))
    }

    @Test
    fun `builds without a channel count as stable`() {
        val unlabelled = version("2.12.3", "2026-07-11T00:00:00Z", ServerType.BUKKIT, channel = null)

        assertEquals(unlabelled, listOf(unlabelled).newestCompatibleVersion(null, paper))
    }

    @Test
    fun `paper only build on spigot needs the server type opt in`() {
        val paperOnly = version("5.0", "2026-06-01T00:00:00Z", ServerType.PAPER, mc = listOf("1.21.11"))
        val versions = listOf(paperOnly)

        assertNull(versions.newestCompatibleVersion(null, spigot, "1.21.11"))
        val reason = versions.whyUnavailable(null, spigot, "1.21.11")

        assertEquals(Unavailable.OtherServerType(paperOnly), reason)
        assertEquals(
            "Example has no Spigot build for Minecraft 1.21.11. Build 5.0 is for Paper, so it may not load on Spigot.",
            reason.describe("Example", spigot, "1.21.11"),
        )
        assertEquals("To install it anyway, run: ", reason.choice!!.lead)
        assertEquals("/pp install example --from hangar --byId --ignoreServerType", reason.choice!!.installCommand("example", MarketplacePlatform.HANGAR))
        assertEquals(paperOnly, versions.newestCompatibleVersion(null, spigot.withOtherServerTypes(), "1.21.11"))
    }

    @Test
    fun `server type opt in keeps the runtime order and never adds proxy or modded types`() {
        assertEquals(listOf(ServerType.SPIGOT, ServerType.BUKKIT), spigot.withOtherServerTypes().take(2))
        assertTrue(ServerType.PAPER in spigot.withOtherServerTypes())
        assertTrue(ServerType.PAPER in folia.withOtherServerTypes())
        assertFalse(spigot.withOtherServerTypes().any { it == ServerType.VELOCITY || it == ServerType.FABRIC })
        assertEquals(velocity, velocity.withOtherServerTypes())
    }

    @Test
    fun `a newer paper build on spigot does not beat an older spigot build`() {
        val versions = listOf(
            version("2.0-paper", "2026-06-02T00:00:00Z", ServerType.PAPER),
            version("1.0-spigot", "2026-06-01T00:00:00Z", ServerType.SPIGOT),
        )

        assertEquals("1.0-spigot", versions.newestCompatibleVersion(null, spigot)?.versionNumber)
    }

    @Test
    fun `paper build on folia is explained and needs the opt in`() {
        val paperOnly = version("5.0", "2026-06-01T00:00:00Z", ServerType.PAPER)

        val reason = listOf(paperOnly).whyUnavailable(null, folia, "1.21.11")

        assertEquals(Unavailable.OtherServerType(paperOnly), reason)
        assertTrue(reason.describe("Example", folia, "1.21.11").endsWith("so it may not load on Folia."))
    }

    @Test
    fun `only other minecraft versions lists supported versions and offers an exact override`() {
        val newest = version("2.0", "2026-06-02T00:00:00Z", ServerType.PAPER, mc = listOf("1.20.6", "1.20.4"))
        val versions = listOf(newest, version("1.0", "2026-06-01T00:00:00Z", ServerType.PAPER, mc = listOf("1.19.4")))

        val reason = versions.whyUnavailable(null, paper, "1.21.11")

        assertEquals(Unavailable.OtherMinecraftVersions(newest, listOf("1.19.4", "1.20.4", "1.20.6")), reason)
        assertEquals(
            "No build of Example is compatible with Minecraft 1.21.11 on Paper. Its Paper builds support Minecraft 1.19.4, 1.20.4, 1.20.6.",
            reason.describe("Example", paper, "1.21.11"),
        )
        assertEquals("/pp install abc --from modrinth --byId --version 2.0 --ignoreMinecraftVersion", reason.choice!!.installCommand("abc", MarketplacePlatform.MODRINTH))
        // The override is an exact install without the Minecraft check.
        assertEquals(newest, (versions.exactCompatibleVersion("2.0", null, paper, null) as ExactVersionSelection.Found).version)
    }

    @Test
    fun `long minecraft version lists keep the newest`() {
        val build = version("1.0", "2026-06-01T00:00:00Z", ServerType.PAPER,
            mc = listOf("1.8", "1.12.2", "1.16.5", "1.17.1", "1.18.2", "1.19", "1.20", "26.1"))

        val text = listOf(build).whyUnavailable(null, paper, "1.21.11").describe("Example", paper, "1.21.11")

        assertTrue(text.endsWith("support Minecraft 1.17.1, 1.18.2, 1.19, 1.20, 26.1 and 3 older versions."), text)
    }

    @Test
    fun `proxy messages do not mention a minecraft version`() {
        val paperOnly = version("5.0", "2026-06-01T00:00:00Z", ServerType.PAPER, ServerType.SPIGOT)

        val reason = listOf(paperOnly).whyUnavailable(null, velocity, null)

        assertEquals(Unavailable.NoServerBuild(listOf(ServerType.PAPER, ServerType.SPIGOT)), reason)
        assertNull(reason.choice)
        assertEquals("Example has no build for Velocity. Its builds are for Paper, Spigot.", reason.describe("Example", velocity, null))
    }

    @Test
    fun `proxy prerelease message names the proxy only`() {
        val beta = version("2.0", "2026-06-01T00:00:00Z", ServerType.VELOCITY, channel = "beta")

        val text = listOf(beta).whyUnavailable(null, velocity, null).describe("Example", velocity, null)

        assertEquals("No stable build of Example is compatible with Velocity. The beta build 2.0 is.", text)
    }

    @Test
    fun `requested channel without builds is named`() {
        val reason = listOf(version("1.0", "2026-06-01T00:00:00Z", ServerType.PAPER)).whyUnavailable("alpha", paper, null)

        assertEquals(Unavailable.EmptyChannel("alpha"), reason)
        assertNull(reason.choice)
    }

    @Test
    fun `exact version refusals ignore the stable default`() {
        val beta = version("2.0", "2026-06-01T00:00:00Z", ServerType.PAPER, channel = "beta", mc = listOf("1.20.6"))
        val versions = listOf(beta)

        assertEquals(Unavailable.VersionNotFound("9.9"), versions.whyUnavailable(null, paper, "1.21.11", "9.9"))
        val reason = versions.whyUnavailable(null, paper, "1.21.11", "2.0")
        assertIs<Unavailable.OtherMinecraftVersions>(reason)
        val requested = InstallChoice(versionNumber = "2.0")
        assertEquals("/pp install x --from modrinth --byId --version 2.0 --ignoreMinecraftVersion", (requested + reason.choice!!).installCommand("x", MarketplacePlatform.MODRINTH))
    }

    @Test
    fun `offered command keeps the options the user already chose`() {
        val requested = InstallChoice(channel = "beta", ignoreServerType = true)
        val offer = InstallChoice(versionNumber = "1.0 rc", ignoreMinecraftVersion = true)

        assertEquals(
            "/pp install \"My Plugin\" --from spigotmc --channel beta --byId --version \"1.0 rc\" --ignoreServerType --ignoreMinecraftVersion",
            (requested + offer).installCommand("My Plugin", MarketplacePlatform.SPIGOTMC),
        )
    }

    @Test
    fun `network hints name the dashboard choice or the console command`() {
        assertEquals("Choose the beta channel to install it.", InstallChoice(channel = "beta").networkHint("x", MarketplacePlatform.MODRINTH))
        assertEquals("To install it anyway, run pp install x --from modrinth --byId --ignoreServerType in that server's console.",
            InstallChoice(ignoreServerType = true).networkHint("x", MarketplacePlatform.MODRINTH))
        assertEquals("To install it anyway, choose version 2.0 and select Install anyway.",
            InstallChoice(versionNumber = "2.0", ignoreMinecraftVersion = true).networkHint("x", MarketplacePlatform.MODRINTH))
    }

    @Test
    fun `refusal reason comes from the full version list`() {
        val cached = version("3.0", "2026-06-03T00:00:00Z", ServerType.FABRIC)
        val beta = version("2.0", "2026-06-02T00:00:00Z", ServerType.PAPER, channel = "beta")
        val entry = ModrinthPlatformEntry("entry", MarketplacePlatform.MODRINTH, "id", "author", null, null, 0, null, listOf(cached), 0, Date())

        assertEquals(VersionSelection.Refused(Unavailable.Prerelease(beta)), entry.selectNewestCompatibleVersion("release", paper, null) { listOf(cached, beta) })
        assertEquals(VersionSelection.Found(beta), entry.selectNewestCompatibleVersion(null, paper, null) { listOf(cached, beta) })
        assertEquals(VersionSelection.Refused(Unavailable.NoServerBuild(listOf(ServerType.FABRIC))), entry.selectNewestCompatibleVersion(null, paper, null) { null })
    }

    private fun version(number: String, releasedAt: String, vararg types: ServerType, channel: String? = "release", mc: List<String>? = null) = Version(
        versionNumber = number,
        releasedAt = Date.from(Instant.parse(releasedAt)),
        releaseChannel = channel,
        downloadURL = "https://example.com/$number.jar",
        supportedVersions = null,
        mcVersions = mc,
        serverTypes = arrayOf(*types),
        sha256 = null,
    )
}
