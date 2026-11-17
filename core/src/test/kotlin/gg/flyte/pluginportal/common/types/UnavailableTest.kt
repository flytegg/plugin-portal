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
        assertMentions(reason.describe("Timber", paper, "1.21.11"), "Timber", "1.21.11", "Paper", "beta", "1.0.1")
        assertEquals(beta, versions.newestCompatibleVersion("beta", paper, "1.21.11"))
        assertEquals(beta, versions.newestCompatibleVersion(null, paper, "1.21.11"))
    }

    @Test
    fun `prerelease notice names the channel only for prereleases`() {
        assertMentions(version("2.1.0-beta.3", "2026-10-01T00:00:00Z", ServerType.PAPER, channel = "beta").prereleaseNotice("Enchanted Timber"),
            "Enchanted Timber", "2.1.0-beta.3", "beta")
        assertMentions(version("3.0-alpha", "2026-10-01T00:00:00Z", ServerType.PAPER, channel = "alpha").prereleaseNotice("X"), "X", "3.0-alpha", "alpha")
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
        assertMentions(reason.describe("Example", spigot, "1.21.11"), "Example", "Spigot", "1.21.11", "5.0", "Paper")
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
        assertMentions(reason.describe("Example", folia, "1.21.11"), "Example", "5.0", "Paper", "Folia")
        assertEquals(InstallChoice(ignoreServerType = true), reason.choice)
    }

    @Test
    fun `only other minecraft versions lists supported versions and offers to skip the check`() {
        val newest = version("2.0", "2026-06-02T00:00:00Z", ServerType.PAPER, mc = listOf("1.20.6", "1.20.4"))
        val versions = listOf(newest, version("1.0", "2026-06-01T00:00:00Z", ServerType.PAPER, mc = listOf("1.19.4")))

        val reason = versions.whyUnavailable(null, paper, "1.21.11")

        assertEquals(Unavailable.OtherMinecraftVersions(newest, listOf("1.19.4", "1.20.4", "1.20.6")), reason)
        assertMentions(reason.describe("Example", paper, "1.21.11"), "Example", "1.21.11", "Paper", "1.19.4, 1.20.4, 1.20.6")
        // No --version: skipping the check picks the newest build for this server type.
        assertEquals("/pp install abc --from modrinth --byId --ignoreMinecraftVersion", reason.choice!!.installCommand("abc", MarketplacePlatform.MODRINTH))
        assertEquals(newest, versions.newestCompatibleVersion(null, paper, null))
        assertMentions(newest.minecraftMismatchWarning("Example", "1.21.11")!!, "Example", "2.0", "1.20.4, 1.20.6", "1.21.11")
        assertNull(version("3.0", "2026-06-03T00:00:00Z", ServerType.PAPER, mc = listOf("1.21.11")).minecraftMismatchWarning("Example", "1.21.11"))
    }

    @Test
    fun `long minecraft version lists keep the newest`() {
        val build = version("1.0", "2026-06-01T00:00:00Z", ServerType.PAPER,
            mc = listOf("1.8", "1.12.2", "1.16.5", "1.17.1", "1.18.2", "1.19", "1.20", "26.1"))

        val text = listOf(build).whyUnavailable(null, paper, "1.21.11").describe("Example", paper, "1.21.11")

        assertMentions(text, "1.17.1, 1.18.2, 1.19, 1.20, 26.1", "3")
        listOf("1.8", "1.12.2", "1.16.5").forEach { assertFalse(Regex("(?<![\\d.])${Regex.escape(it)}(?![\\d.])").containsMatchIn(text), "$it should be summarised: $text") }
    }

    @Test
    fun `proxy messages do not mention a minecraft version`() {
        val paperOnly = version("5.0", "2026-06-01T00:00:00Z", ServerType.PAPER, ServerType.SPIGOT)

        val reason = listOf(paperOnly).whyUnavailable(null, velocity, null)

        assertEquals(Unavailable.NoServerBuild(listOf(ServerType.PAPER, ServerType.SPIGOT)), reason)
        assertNull(reason.choice)
        val text = reason.describe("Example", velocity, null)
        assertMentions(text, "Example", "Velocity", "Paper", "Spigot")
        assertFalse("Minecraft" in text, text)
    }

    @Test
    fun `proxy prerelease message names the proxy only`() {
        val beta = version("2.0", "2026-06-01T00:00:00Z", ServerType.VELOCITY, channel = "beta")

        val text = listOf(beta).whyUnavailable(null, velocity, null).describe("Example", velocity, null)

        assertMentions(text, "Example", "Velocity", "beta", "2.0")
        assertFalse("Minecraft" in text, text)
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

        val missing = versions.whyUnavailable(null, paper, "1.21.11", "9.9")
        assertEquals(Unavailable.VersionNotFound("9.9", listOf("2.0")), missing)
        assertMentions(missing.describe("Example", paper, "1.21.11"), "9.9", "2.0")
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
        assertMentions(InstallChoice(channel = "beta").networkHint("x", MarketplacePlatform.MODRINTH), "beta")
        // Remote installs refuse --ignoreServerType, so that hint must send the user to the console with the full command.
        assertMentions(InstallChoice(ignoreServerType = true).networkHint("x", MarketplacePlatform.MODRINTH), "pp install x --from modrinth --byId --ignoreServerType", "console")
        // A proxy and the dashboard show the same text: it names the flag and the dashboard choice, not a console command.
        val minecraft = InstallChoice(ignoreMinecraftVersion = true).networkHint("x", MarketplacePlatform.MODRINTH)
        assertMentions(minecraft, "--ignoreMinecraftVersion", "Install anyway")
        assertFalse("pp install" in minecraft, minecraft)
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

    private fun assertMentions(text: String?, vararg facts: String) {
        requireNotNull(text) { "expected a message" }
        facts.forEach { assertTrue(it in text, "missing \"$it\" in: $text") }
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
