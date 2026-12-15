package gg.flyte.pluginportal.bootstrap

import com.sun.net.httpserver.HttpServer
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.commands.UpgradeSubCommand
import gg.flyte.pluginportal.common.managers.ServerTelemetryManager
import gg.flyte.pluginportal.common.managers.PeriodicCheck
import gg.flyte.pluginportal.common.managers.PluginPortalSelfUpdateManager
import gg.flyte.pluginportal.common.runtime.StagedUpdates
import gg.flyte.pluginportal.common.types.enums.ServerType
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SelfUpdateTest {
    private companion object {
        const val BUKKIT_MAIN = "gg.flyte.pluginportal.plugin.PluginPortal"
        const val VELOCITY_MAIN = "gg.flyte.pluginportal.velocity.VelocityPluginPortal"
        const val SPONGE_MAIN = "gg.flyte.pluginportal.sponge.SpongePluginPortal"
    }

    private val release = ed25519()
    private val stranger = ed25519()
    private val second = ed25519()
    private lateinit var root: File
    private lateinit var server: HttpServer
    private val routes = mutableMapOf<String, (com.sun.net.httpserver.HttpExchange) -> Unit>()
    private val logs = mutableListOf<String>()
    private val logger = Logger.getAnonymousLogger().apply {
        useParentHandlers = false
        addHandler(object : Handler() {
            override fun publish(record: LogRecord) { logs += record.message }
            override fun flush() {}
            override fun close() {}
        })
    }

    @BeforeTest fun start() {
        System.setProperty("pluginportal.dev", "true")
        root = Files.createTempDirectory("pp-self-update").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val route = routes[exchange.requestURI.path]
            if (route == null) exchange.sendResponseHeaders(404, -1) else route(exchange)
            exchange.close()
        }
        server.start()
    }

    @AfterTest fun stop() {
        server.stop(0)
        root.deleteRecursively()
    }

    private val base get() = "http://127.0.0.1:${server.address.port}"

    // Signatures

    @Test fun `a manifest signed by a trusted key verifies`() {
        val text = manifest(listOf(entry("4.0.1", jar("new"))))
        assertTrue(SelfUpdate.verify(text, listOf(sign(text, "release", release.private)), trusted()))
    }

    @Test fun `one changed byte breaks the signature`() {
        val text = manifest(listOf(entry("4.0.1", jar("new"), percent = 100)))
        val signature = sign(text, "release", release.private)
        val tampered = text.replace("\"percent\": 100", "\"percent\": 99")
        assertFalse(SelfUpdate.verify(tampered, listOf(signature), trusted()))
    }

    @Test fun `a key the JAR doesn't trust is ignored`() {
        val text = manifest(listOf(entry("4.0.1", jar("new"))))
        assertFalse(SelfUpdate.verify(text, listOf(sign(text, "release", stranger.private)), trusted()))
        assertFalse(SelfUpdate.verify(text, listOf(sign(text, "attacker", stranger.private)), trusted()))
        assertFalse(SelfUpdate.verify(text, listOf(arrayOf("release", "not base64!")), trusted()))
    }

    @Test fun `the parser refuses anything renderManifest wouldn't write`() {
        val good = manifest(listOf(entry("4.0.1", jar("new"))))
        assertEquals("4.0.1", SelfUpdate.parseManifest(good).releases.single().version)
        listOf(
            good.replace("\"schema\": 1", "\"schema\": 2"),
            good.replace("\"size\": ", "\"size\": 1.5, \"x\": "),
            good + "x",
            good.replace("\"channel\": \"stable\"", "\"channel\": \"nightly\""),
            good.replace("{", "{\"schema\": 1, ", ),
            good.replace("\"updated\": \"2026-12-08T00:00:00.000Z\"", "\"updated\": \"yesterday\""),
            good.replace("\"updated\": \"2026-12-08T00:00:00.000Z\",", ""),
        ).forEach { bad -> runCatching { SelfUpdate.parseManifest(bad) }.onSuccess { error("accepted: $bad") } }
    }

    // Decisions

    private fun decide(
        m: SelfUpdate.Manifest, current: String = "4.0.0", channel: String = "stable", auto: Boolean = true,
        manual: Boolean = false, failed: Set<String> = emptySet(), platform: String = "paper",
    ) = SelfUpdate.decide(m, current, channel, auto, manual, "install-1", failed, platform, "1.21.4", 21, "pp")

    private fun parsed(vararg releases: String, bad: List<String> = emptyList(), minSafe: String? = null) =
        SelfUpdate.parseManifest(manifest(releases.toList(), bad, minSafe))

    @Test fun `a pulled version updates even with automatic updates off, and may move down`() {
        val m = parsed(entry("4.0.0", jar("a"), percent = 0), entry("4.0.1", jar("b")), bad = listOf("4.0.1"))
        val d = decide(m, current = "4.0.1", auto = false)
        assertEquals(SelfUpdate.Action.STAGE, d.action)
        assertTrue(d.forced)
        assertEquals("4.0.0", d.target.version)
    }

    @Test fun `below the minimum safe version updates even with automatic updates off`() {
        val m = parsed(entry("4.0.1", jar("a"), percent = 0), entry("4.0.2", jar("b"), percent = 0), minSafe = "4.0.1")
        val d = decide(m, current = "4.0.0", auto = false)
        assertEquals(SelfUpdate.Action.STAGE, d.action)
        assertTrue(d.forced)
        assertEquals("4.0.2", d.target.version)
    }

    @Test fun `a forced move takes the newest release this install is in the rollout for, else the newest good one`() {
        val pulled = parsed(entry("4.0.0", jar("a")), entry("4.0.1", jar("b")), entry("4.0.2", jar("c"), percent = 0), bad = listOf("4.0.1"))
        assertEquals("4.0.0", decide(pulled, current = "4.0.1").target.version)
        val belowMin = parsed(entry("4.0.1", jar("a")), entry("4.0.2", jar("b"), percent = 0), minSafe = "4.0.1")
        assertEquals("4.0.1", decide(belowMin, current = "4.0.0", auto = false).target.version)
        val bucket = SelfUpdate.bucket("install-1", "4.0.2")
        fun rollout(percent: Int) = parsed(entry("4.0.0", jar("a")), entry("4.0.1", jar("b")), entry("4.0.2", jar("c"), percent = percent), bad = listOf("4.0.1"))
        assertEquals("4.0.0", decide(rollout(bucket), current = "4.0.1").target.version)
        assertEquals("4.0.2", decide(rollout(bucket + 1), current = "4.0.1").target.version)
        // Nothing this install is in the rollout for: the newest good release.
        val none = parsed(entry("4.0.1", jar("b")), entry("4.0.2", jar("c"), percent = 0), bad = listOf("4.0.1"))
        assertEquals("4.0.2", decide(none, current = "4.0.1").target.version)
    }

    @Test fun `the owner's upgrade offers a version that failed to start here, and the startup check says why it skipped it`() {
        val m = parsed(entry("4.0.1", jar("a")))
        assertEquals("4.0.1", decide(m, manual = true, failed = setOf("4.0.1")).target.version)
        val automatic = decide(m, failed = setOf("4.0.1"))
        assertNull(automatic.target)
        assertTrue("4.0.1" in automatic.reason && "upgrade" in automatic.reason, automatic.reason)
    }

    @Test fun `stable installs never get beta, the beta channel gets both`() {
        val m = parsed(entry("4.1.0-beta.1", jar("b"), channel = "beta"), entry("4.0.1", jar("s")))
        assertEquals("4.0.1", decide(m).target.version)
        assertEquals("4.1.0-beta.1", decide(m, channel = "beta").target.version)
    }

    @Test fun `stable releases cross major versions`() {
        assertEquals("5.0.0", decide(parsed(entry("5.0.0", jar("five")))).target.version)
    }

    @Test fun `rollout percent decides by a stable bucket and 0 percent is never offered`() {
        val bucket = SelfUpdate.bucket("install-1", "4.0.1")
        assertEquals(bucket, SelfUpdate.bucket("install-1", "4.0.1"))
        assertNull(decide(parsed(entry("4.0.1", jar("a"), percent = bucket))).target)
        assertEquals("4.0.1", decide(parsed(entry("4.0.1", jar("a"), percent = bucket + 1))).target.version)
        // The owner's /pp upgrade skips the gradual rollout, but not a release at 0%.
        assertEquals("4.0.1", decide(parsed(entry("4.0.1", jar("a"), percent = 1)), manual = true).target.version)
        assertNull(decide(parsed(entry("4.0.1", jar("a"), percent = 0)), manual = true).target)
        val spread = (0 until 1000).count { SelfUpdate.bucket("install-$it", "4.0.1") < 25 }
        assertTrue(spread in 180..320, "25% rollout reached $spread of 1000")
    }

    @Test fun `the available line and manual upgrade prefer a working release over a newer retry`() {
        val host = host("4.0.0")
        File(host.dataFolder, "config.yml").apply { parentFile.mkdirs(); writeText("EnabledFeatures: {AUTOMATICALLY_UPDATE_PPP: false}") }
        File(host.dataFolder, "self-update/failed-versions").apply { parentFile.mkdirs(); writeText("4.0.2") }
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.2", jar("4.0.2")), entry("4.0.1", update))), update)
        val updater = SelfUpdate(host)
        assertEquals("4.0.1", updater.boot().target.version)
        val manual = updater.check("stable", true)
        assertEquals("4.0.1", manual.target.version)
        assertFalse(manual.retry)
        assertContentEquals(update, updater.stage(manual).readBytes())
    }

    @Test fun `a notification follows the gradual rollout while an owner's upgrade skips it`() {
        val percent = SelfUpdate.bucket("install-1", "4.0.2")
        val offers = parsed(entry("4.0.1", jar("a")), entry("4.0.2", jar("b"), percent = percent))
        assertEquals("4.0.2", decide(offers, manual = true).target.version)
        assertEquals("4.0.1", decide(offers, auto = false).target.version)
        assertEquals("4.0.1", decide(offers).target.version)
    }

    @Test fun `a successful recovery can announce the update skipped before enable`() {
        val host = host("4.0.0", true, "velocity")
        File(host.dataFolder, "config.yml").apply { parentFile.mkdirs(); writeText("EnabledFeatures: {AUTOMATICALLY_UPDATE_PPP: false}") }
        File(host.dataFolder, "self-update/start-marker").apply { parentFile.mkdirs(); writeText("4.0.0\n2") }
        serve(manifest(listOf(entry("4.0.1", jar("4.0.1")))), null)
        val updater = SelfUpdate(host).apply { boot(); enabling(); started() }
        assertFalse(logs.any { "4.0.1" in it })
        repeat(2) { updater.recheck() }
        assertEquals(1, logs.count { "4.0.1" in it && "/ppv upgrade --yes" in it })
    }

    @Test fun `automatic updates off only notifies`() {
        val d = decide(parsed(entry("4.0.1", jar("a"))), auto = false)
        assertEquals(SelfUpdate.Action.NOTIFY, d.action)
        assertTrue("/pp upgrade --yes" in d.reason)
    }

    @Test fun `paused, pulled, locally failed and unfit releases are skipped`() {
        val m = parsed(
            entry("4.0.4", jar("a"), paused = true),
            entry("4.0.3", jar("b")),
            entry("4.0.2", jar("c"), java = 25),
            entry("4.0.1", jar("d"), mc = ">=1.22"),
            bad = listOf("4.0.3"),
        )
        val d = decide(m, failed = setOf("4.0.0-x"))
        assertNull(d.target)
        assertTrue("needs" in d.reason, d.reason)
        assertNull(decide(parsed(entry("4.0.1", jar("a"))), failed = setOf("4.0.1")).target)
    }

    @Test fun `a Sponge server takes only a version's Sponge release, and no other server ever does`() {
        val m = parsed(
            entry("4.0.1", jar("main"), servers = listOf("paper", "folia", "spigot", "velocity")),
            entry("4.0.1", spongeJar("sponge"), servers = listOf("sponge"), path = "/PluginPortal-Sponge.jar"),
        )
        assertEquals("$base/PluginPortal-Sponge.jar", decide(m, platform = "sponge").target.url)
        listOf("paper", "folia", "spigot", "velocity").forEach { platform ->
            assertEquals("$base/PluginPortal.jar", decide(m, platform = platform).target?.url, platform)
        }
        // A main-JAR entry that wrongly lists sponge too never reaches Bukkit or Velocity either.
        assertNull(decide(parsed(entry("4.0.1", spongeJar("s"), servers = listOf("paper", "sponge"))), platform = "paper").target)
    }

    @Test fun `a release that names no servers is the main JAR, never Sponge's`() {
        val m = parsed(entry("4.0.1", jar("main"), servers = emptyList()))
        assertEquals("4.0.1", decide(m, platform = "paper").target.version)
        val sponge = decide(m, platform = "sponge")
        assertNull(sponge.target)
        assertTrue("doesn't run on sponge" in sponge.reason, sponge.reason)
    }

    @Test fun `versions compare numerically with prereleases below releases`() {
        assertTrue(SelfUpdate.compareVersions("4.0.0-beta.10", "4.0.0-beta.2") > 0)
        assertTrue(SelfUpdate.compareVersions("4.0.0", "4.0.0-rc.1") > 0)
        assertEquals(0, SelfUpdate.compareVersions("3.7.04", "3.7.4"))
    }

    // Download and staging

    @Test fun `boot downloads, checks and stages the signed release under the running JAR's name`() {
        val bytes = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", bytes))), bytes)
        val host = host("4.0.0")
        File(host.dataFolder, "self-update").mkdirs()
        File(host.dataFolder, "self-update/healthy").writeText("4.0.0")

        val decision = assertNotNull(SelfUpdate(host).boot())

        assertEquals("4.0.1", decision.target.version)
        assertContentEquals(bytes, File(host.stagingDir, "PluginPortal.jar").readBytes())
        assertContentEquals(host.jarFile.readBytes(), File(host.dataFolder, "self-update/previous.jar").readBytes())
        assertTrue(logs.any { "Staged Plugin Portal 4.0.1" in it }, logs.toString())
        assertNoPartials(host)
    }

    @Test fun `a fresh install keeps the JAR it was installed with as its rollback copy`() {
        val bytes = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", bytes))), bytes)
        val host = host("4.0.0") // never started here: no healthy version, no copy

        SelfUpdate(host).boot()

        assertContentEquals(host.jarFile.readBytes(), File(host.dataFolder, "self-update/previous.jar").readBytes())
        assertEquals("4.0.0", File(host.dataFolder, "self-update/previous.version").readText())
    }

    @Test fun `a version that never started cleanly keeps the earlier rollback copy`() {
        val bytes = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", bytes))), bytes)
        val host = host("4.0.0")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val earlier = jar("3.9.0")
        File(state, "previous.jar").writeBytes(earlier)
        File(state, "previous.version").writeText("3.9.0")

        SelfUpdate(host).boot()

        assertContentEquals(bytes, File(host.stagingDir, "PluginPortal.jar").readBytes())
        assertContentEquals(earlier, File(state, "previous.jar").readBytes())
        assertEquals("3.9.0", File(state, "previous.version").readText())
    }

    @Test fun `a hash mismatch is refused and nothing is staged`() {
        val bytes = jar("new")
        val other = bytes.copyOf().also { it[it.size - 1] = (it.last() + 1).toByte() }
        serve(manifest(listOf(entry("4.0.1", bytes))), other)
        val host = host("4.0.0")

        val updater = SelfUpdate(host)
        updater.boot()

        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists())
        assertTrue("SHA-256 mismatch" in updater.lastError(), updater.lastError())
        assertEquals(1, logs.count { "SHA-256 mismatch" in it }, logs.toString())
        assertNoPartials(host)
    }

    @Test fun `a download that is the other platform's JAR is never staged`() {
        val main = jar("main")
        serve(manifest(listOf(entry("4.0.1", main, servers = listOf("sponge")))), main)
        val sponge = host("4.0.0", platform = "sponge")
        val onSponge = SelfUpdate(sponge).also { it.boot() }
        assertFalse(File(sponge.stagingDir, "PluginPortal.jar").exists())
        assertTrue("not the Plugin Portal JAR for sponge" in onSponge.lastError(), onSponge.lastError())

        val spongeBytes = spongeJar("sponge")
        serve(manifest(listOf(entry("4.0.1", spongeBytes))), spongeBytes)
        val paper = host("4.0.0")
        val onPaper = SelfUpdate(paper).also { it.boot() }
        assertFalse(File(paper.stagingDir, "PluginPortal.jar").exists())
        assertTrue("not the Plugin Portal JAR for paper" in onPaper.lastError(), onPaper.lastError())
        assertNoPartials(paper)
    }

    /** Boots [platform] on Java 17 against a manifest whose 4.0.1 is [bytes]; returns the logged reason when nothing was staged. */
    private fun refused(bytes: ByteArray, platform: String = "paper", minecraft: String = "1.21.4"): String {
        serve(manifest(listOf(entry("4.0.1", bytes, servers = if (platform == "sponge") listOf("sponge") else listOf("paper", "folia", "velocity")))), bytes)
        val host = host("4.0.0", platform = platform, applyOwnPending = platform == "velocity" || platform == "sponge", minecraft = minecraft)
            .apply { java = 17 }
        val updater = SelfUpdate(host).also { it.boot() }
        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists(), "staged on $platform")
        assertNoPartials(host)
        return assertNotNull(updater.lastError())
    }

    @Test fun `a JAR whose main class or bootstrap needs a newer Java is never staged`() {
        assertTrue("needs Java 21" in refused(jar("4.0.1", java = 21)))
        assertTrue("needs Java 21" in refused(jar("4.0.1", bootstrapJava = 21), platform = "velocity"))
        assertTrue("needs Java 25" in refused(spongeJar("4.0.1", java = 25), platform = "sponge"))
    }

    @Test fun `a JAR whose descriptor names another version is never staged`() {
        assertTrue("4.0.0" in refused(jar("4.0.0")))
        assertTrue("4.0.0" in refused(jar("4.0.1", velocity = """{"id":"pluginportal","version":"4.0.0","main":"$VELOCITY_MAIN"}"""), platform = "velocity"))
        assertTrue("4.0.0" in refused(spongeJar("4.0.0"), platform = "sponge"))
    }

    @Test fun `a JAR that names another plugin or main class is never staged`() {
        assertTrue("name" in refused(jar("4.0.1", name = "PluginPortal2")))
        assertTrue("main" in refused(jar("4.0.1", main = "gg.flyte.pluginportal.plugin.Other")))
        assertTrue("main" in refused(jar("4.0.1", velocity = """{"id":"pluginportal","version":"4.0.1","main":"x.Y"}"""), platform = "velocity"))
        assertTrue("id" in refused(jar("4.0.1", velocity = """{"id":"other","version":"4.0.1","main":"$VELOCITY_MAIN"}"""), platform = "velocity"))
        assertTrue("entrypoint" in refused(spongeJar("4.0.1", entrypoint = "x.Y"), platform = "sponge"))
        assertTrue("velocity-plugin.json" in refused(jar("4.0.1", velocity = "not json"), platform = "velocity"))
    }

    @Test fun `a JAR the Bukkit loader would refuse is never staged`() {
        assertTrue("1.22" in refused(jar("4.0.1", extraYaml = "api-version: '1.22'\n")))
        assertTrue("folia-supported" in refused(jar("4.0.1", extraYaml = "api-version: 1.13\n"), platform = "folia"))
        // The same JAR is fine where those don't apply.
        serve(manifest(listOf(entry("4.0.1", jar("4.0.1", extraYaml = "api-version: 1.13\n"), servers = emptyList()))), jar("4.0.1", extraYaml = "api-version: 1.13\n"))
        val paper = host("4.0.0").apply { java = 17 }
        SelfUpdate(paper).boot()
        assertTrue(File(paper.stagingDir, "PluginPortal.jar").isFile)
    }

    @Test fun `a Sponge server downloads, checks and stages the Sponge JAR`() {
        val bytes = spongeJar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", jar("main")), entry("4.0.1", bytes, servers = listOf("sponge"), path = "/PluginPortal-Sponge.jar"))), null)
        routes["/PluginPortal-Sponge.jar"] = { it.respond(bytes) }
        val host = host("4.0.0", platform = "sponge", applyOwnPending = true)

        assertEquals("$base/PluginPortal-Sponge.jar", assertNotNull(SelfUpdate(host).boot()).target.url)

        assertContentEquals(bytes, File(host.stagingDir, "PluginPortal.jar").readBytes())
    }

    @Test fun `a partial download is never staged`() {
        val bytes = jar("new")
        serve(manifest(listOf(entry("4.0.1", bytes))), null)
        routes["/PluginPortal.jar"] = { exchange ->
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.write(bytes, 0, bytes.size / 2)
        }
        val host = host("4.0.0")

        val updater = SelfUpdate(host)
        updater.boot()

        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists())
        assertTrue("stopped at" in updater.lastError(), updater.lastError())
        assertNoPartials(host)
    }

    @Test fun `a manifest no trusted key signed is ignored`() {
        val bytes = jar("evil")
        val text = manifest(listOf(entry("9.9.9", bytes)))
        serve(text, bytes, signature = sign(text, "release", stranger.private))
        val host = host("4.0.0")

        val updater = SelfUpdate(host)
        assertNull(updater.boot())

        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists())
        assertTrue("not signed by a key this JAR trusts" in updater.lastError(), updater.lastError())
    }

    @Test fun `the API being down never throws and leaves the plugin running`() {
        val host = host("4.0.0").apply { apiBase = "http://127.0.0.1:1" }
        val updater = SelfUpdate(host)
        assertNull(updater.boot())
        assertTrue("checks again on the next start" in updater.lastError(), updater.lastError())
    }

    // Periodic check

    @Test fun `the periodic check stages a newer release once, and never replaces a newer staged one`() {
        val host = host("4.0.0")
        File(host.dataFolder, "self-update").mkdirs()
        File(host.dataFolder, "self-update/healthy").writeText("4.0.0")
        // An install outside 4.0.3's 1% rollout, so only the owner's upgrade takes 4.0.3.
        val id = (0..1000).map { "install-$it" }.first { SelfUpdate.bucket(it, "4.0.3") >= 1 }
        File(host.dataFolder, "self-update/install-id").writeText(id)
        var downloads = 0
        fun publish(updated: String, vararg versions: Pair<String, Int>) {
            val jars = versions.associate { (v, _) -> v to jar(v) }
            serve(manifest(versions.map { (v, percent) -> entry(v, jars.getValue(v), percent = percent, path = "/$v.jar") }, updated = updated), null)
            jars.forEach { (v, bytes) -> routes["/$v.jar"] = { downloads++; it.respond(bytes) } }
        }
        publish("2026-12-08T00:00:00.000Z", "4.0.1" to 100)
        val updater = SelfUpdate(host)
        updater.boot()
        assertNull(updater.recheck(), "4.0.1 is already staged")
        assertEquals(1, downloads)

        publish("2026-12-09T00:00:00.000Z", "4.0.1" to 100, "4.0.2" to 100)
        val staged = assertNotNull(updater.recheck())
        assertEquals("4.0.2", staged.target.version)
        assertNotNull(staged.staged)
        assertNull(updater.recheck())
        assertEquals(2, downloads)
        assertContentEquals(jar("4.0.2"), File(host.stagingDir, "PluginPortal.jar").readBytes())

        // The owner's upgrade staged 4.0.3, still at 1%: the periodic check never puts 4.0.2 back.
        publish("2026-12-10T00:00:00.000Z", "4.0.2" to 100, "4.0.3" to 1)
        updater.stage(updater.check("stable", true))
        assertNull(updater.recheck())
        assertContentEquals(jar("4.0.3"), File(host.stagingDir, "PluginPortal.jar").readBytes())
    }

    @Test fun `with automatic updates off the periodic check names each new version once`() {
        val host = host("4.0.0")
        File(host.dataFolder, "config.yml").apply { parentFile.mkdirs() }.writeText("EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: false\n")
        serve(manifest(listOf(entry("4.0.1", jar("4.0.1")))), null)
        val updater = SelfUpdate(host)
        assertEquals(SelfUpdate.Action.NOTIFY, updater.boot().action)
        assertNull(updater.recheck(), "startup already named 4.0.1")

        serve(manifest(listOf(entry("4.0.1", jar("4.0.1")), entry("4.0.2", jar("4.0.2"))), updated = "2026-12-09T00:00:00.000Z"), null)
        val next = assertNotNull(updater.recheck())
        assertEquals(SelfUpdate.Action.NOTIFY to "4.0.2", next.action to next.target.version)
        assertNull(updater.recheck())
        assertEquals(1, logs.count { "4.0.2 is available" in it }, logs.toString())
        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists())
    }

    @Test fun `the periodic check moves a pulled version even with automatic updates off`() {
        val host = host("4.0.1")
        File(host.dataFolder, "config.yml").apply { parentFile.mkdirs() }.writeText("EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: off\n")
        val good = jar("4.0.0")
        serve(manifest(listOf(entry("4.0.0", good), entry("4.0.1", jar("4.0.1")))), good)
        val updater = SelfUpdate(host)
        assertEquals(SelfUpdate.Action.NONE, updater.boot().action)

        serve(manifest(listOf(entry("4.0.0", good), entry("4.0.1", jar("4.0.1"))), bad = listOf("4.0.1"), updated = "2026-12-09T00:00:00.000Z"), good)
        val moved = assertNotNull(updater.recheck())
        assertTrue(moved.forced)
        assertContentEquals(good, File(host.stagingDir, "PluginPortal.jar").readBytes())
    }

    @Test fun `the periodic check takes back a staged release that was pulled since`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val updater = SelfUpdate(host)
        updater.boot()
        assertTrue(File(host.stagingDir, "PluginPortal.jar").isFile)

        serve(manifest(listOf(entry("4.0.1", update)), bad = listOf("4.0.1"), updated = "2026-12-09T00:00:00.000Z"), update)
        updater.recheck()

        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists(), "the pulled 4.0.1 would load at the next restart")
        assertTrue(logs.any { "4.0.1 was pulled" in it }, logs.toString())
    }

    @Test fun `the periodic check never throws when the API is down`() {
        val host = host("4.0.0").apply { apiBase = "http://127.0.0.1:1" }
        val updater = SelfUpdate(host)
        assertNull(updater.recheck())
        assertNotNull(updater.lastError())
    }

    // Install ID

    @Test fun `a fresh install gets a random install ID once and keeps it`() {
        val host = host("4.0.0")

        val id = SelfUpdate(host).installId()

        assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[0-9a-f]{4}-[0-9a-f]{12}").matches(id), id)
        assertEquals(id, SelfUpdate(host).installId())
        assertEquals(id, File(host.dataFolder, "self-update/install-id").readText())
    }

    @Test fun `an install with a ServerId keeps it as its install ID`() {
        val host = host("4.0.0")
        val config = File(host.dataFolder, "config.yml").apply { parentFile.mkdirs() }
        config.writeText("PluginPortalUpdates:\n  ServerId: 'existing-id'\n")

        assertEquals("existing-id", SelfUpdate(host).installId())
        config.writeText("PluginPortalUpdates:\n  ServerId: 'changed-later'\n")
        assertEquals("existing-id", SelfUpdate(host).installId())
    }

    // Automatic updates setting

    @Test fun `automatic updates read off the way YAML writes false`() {
        val host = host("4.0.0")
        val config = File(host.dataFolder, "config.yml").apply { parentFile.mkdirs() }
        fun auto(yaml: String) = config.writeText(yaml).let { SelfUpdate(host).autoUpdate() }
        listOf(
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: false\n",
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: \"false\"\n",
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: 'False'\n",
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: \"false # not a comment\"\n",
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: false\t# off\n",
            "EnabledFeatures: {INSTALL: true, AUTOMATICALLY_UPDATE_PPP: false}\n",
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: unexpected\n",
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP:\n",
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: no\n",
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: OFF\n",
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: false # updates off\n",
            "﻿EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: false\n",
            "EnabledFeatures: # features\n  AUTOMATICALLY_UPDATE_PPP: false\n",
            "EnabledFeatures:\n  \"AUTOMATICALLY_UPDATE_PPP\": false\n",
            "EnabledFeatures:\r\n  AUTOMATICALLY_UPDATE_PPP : false\r\n",
            "Other:\n  AUTOMATICALLY_UPDATE_PPP: true\nEnabledFeatures:\n  INSTALL: true\n  AUTOMATICALLY_UPDATE_PPP: false\n",
        ).forEach { yaml -> assertFalse(auto(yaml), yaml) }
        listOf(
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: true\n",
            "EnabledFeatures: {AUTOMATICALLY_UPDATE_PPP: on}\n",
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: true\t# on\n",
            "EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: yes\n",
            "EnabledFeatures:\n  INSTALL: false\n",
            "Other:\n  AUTOMATICALLY_UPDATE_PPP: false\n",
        ).forEach { yaml -> assertTrue(auto(yaml), yaml) }
    }

    // Replayed manifests

    @Test fun `a signed manifest older than one this install accepted is refused`() {
        val bytes = jar("new")
        val host = host("4.0.0").apply { stagingDir.mkdirs() }
        serve(manifest(listOf(entry("4.0.1", bytes, percent = 0)), updated = "2026-12-08T12:00:00.000Z"), bytes)
        SelfUpdate(host).check("stable", false)

        // An old manifest from before a pull, still validly signed, offering what was pulled since.
        serve(manifest(listOf(entry("4.0.1", bytes)), updated = "2026-12-08T11:59:59.999Z"), bytes)
        val refused = runCatching { SelfUpdate(host).check("stable", false) }.exceptionOrNull()
        assertTrue(refused is SecurityException && "older than one this server already accepted" in refused.message!!, refused.toString())
        assertNull(SelfUpdate(host).boot())

        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists())
        assertEquals(1, logs.count { "older than one this server already accepted" in it }, logs.toString())
        assertEquals("2026-12-08T12:00:00Z", File(host.dataFolder, "self-update/manifest-updated-dev").readText())
    }

    @Test fun `the same manifest signed again is accepted, and a newer one moves the accepted time forward`() {
        val bytes = jar("new")
        val host = host("4.0.0").apply { keys = mapOf("release" to release.public, "second" to second.public) }
        val text = manifest(listOf(entry("4.0.1", bytes)), updated = "2026-12-08T12:00:00.000Z")
        serve(text, bytes)
        SelfUpdate(host).check("stable", false)

        serve(text, bytes, signature = sign(text, "second", second.private))
        assertEquals("4.0.1", SelfUpdate(host).check("stable", false).target.version)

        serve(manifest(listOf(entry("4.0.2", bytes)), updated = "2026-12-09T00:00:00.000Z"), bytes)
        assertEquals("4.0.2", SelfUpdate(host).check("stable", false).target.version)
        assertEquals("2026-12-09T00:00:00Z", File(host.dataFolder, "self-update/manifest-updated-dev").readText())
    }

    // Start marker and rollback

    @Test fun `the second failed start stages the JAR that last started at once`() {
        val host = host("4.0.1").apply { keys = emptyMap() }
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val previous = jar("4.0.0")
        File(state, "previous.jar").writeBytes(previous)
        File(state, "previous.version").writeText("4.0.0")

        SelfUpdate(host).apply { boot(); enabling(); failed() }
        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists())
        SelfUpdate(host).apply { boot(); enabling(); failed() }

        // The next start runs 4.0.0: 4.0.1 never gets a third start.
        assertContentEquals(previous, File(host.stagingDir, "PluginPortal.jar").readBytes())
        assertEquals("4.0.1", File(state, "failed-versions").readText().trim())
        assertTrue(logs.any { "failed to start twice in a row. Restored 4.0.0" in it }, logs.toString())
    }

    @Test fun `failed starts count only in a row`() {
        val host = host("4.0.1").apply { keys = emptyMap() }
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        File(state, "previous.jar").writeBytes(jar("4.0.0"))
        File(state, "previous.version").writeText("4.0.0")

        SelfUpdate(host).apply { boot(); enabling(); failed() }
        SelfUpdate(host).apply { boot(); enabling(); started() }
        SelfUpdate(host).apply { boot(); enabling(); failed() }

        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists())
        assertFalse(File(state, "failed-versions").exists())
    }

    @Test fun `two starts that killed the server while enabling restore the JAR that last started`() {
        val host = host("4.0.1").apply { keys = emptyMap() }
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val previous = jar("4.0.0")
        File(state, "previous.jar").writeBytes(previous)
        File(state, "previous.version").writeText("4.0.0")

        SelfUpdate(host).apply { boot(); enabling() } // the server dies while enabling
        SelfUpdate(host).apply { boot(); enabling() } // and again
        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists())
        val recovery = SelfUpdate(host).apply { boot() }
        assertFalse(recovery.enabling(), "a twice-failed version must not enable again")

        assertContentEquals(previous, File(host.stagingDir, "PluginPortal.jar").readBytes())
        assertEquals("4.0.1", File(state, "failed-versions").readText().trim())
        assertTrue(logs.any { "failed to start twice in a row. Restored 4.0.0" in it }, logs.toString())
    }

    @Test fun `a server stopped before Plugin Portal enables is not a failed start`() {
        val host = host("4.0.1").apply { keys = emptyMap() }
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        File(state, "previous.jar").writeBytes(jar("4.0.0"))
        File(state, "previous.version").writeText("4.0.0")

        repeat(3) { SelfUpdate(host).boot() } // killed while the world loads, three times

        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists())
        assertFalse(File(state, "failed-versions").exists())
    }

    @Test fun `a clean start clears the marker`() {
        val host = host("4.0.1").apply { keys = emptyMap() }
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        File(state, "previous.jar").writeBytes(jar("4.0.0"))
        File(state, "previous.version").writeText("4.0.0")

        repeat(3) { SelfUpdate(host).apply { boot(); enabling(); started() } }

        assertFalse(File(state, "start-marker").exists())
        assertEquals("4.0.1", File(state, "healthy").readText())
        assertFalse(File(host.stagingDir, "PluginPortal.jar").exists())
    }

    @Test fun `confirming an already staged update does not count another success`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val updater = SelfUpdate(host).apply { boot() }
        val before = ServerTelemetryManager.outcomes().selfUpdate
        val audience = Messages()
        UpgradeSubCommand().performUpgrade(audience, updater, updater.check("stable", true))
        assertEquals(before, ServerTelemetryManager.outcomes().selfUpdate)
        audience.next()
        assertTrue("restart" in audience.text())
    }

    @Test fun `adopting an existing update does not announce or count another download`() {
        val host = host("4.0.0", true, "velocity")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        SelfUpdate(host).boot()
        val before = ServerTelemetryManager.outcomes().selfUpdate
        val kept = SelfUpdate(host).boot()
        assertContentEquals(update, kept.staged.readBytes())
        val executor = Executors.newSingleThreadScheduledExecutor()
        try {
            PluginPortalSelfUpdateManager.start(executor)
            assertEquals(before, ServerTelemetryManager.outcomes().selfUpdate)
            assertFalse(PluginPortalBase.updateIsAvailable)
        } finally {
            PluginPortalSelfUpdateManager.stopPeriodicCheck()
            executor.shutdownNow()
        }
    }

    @Test fun `Velocity killed after staging keeps the JAR that is running as its rollback copy`() {
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val host = host("4.0.0", applyOwnPending = true, platform = "velocity")
        val running = host.jarFile.readBytes()
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        File(state, "healthy").writeText("4.0.0")

        SelfUpdate(host).boot() // stages 4.0.1, then the proxy is killed before its shutdown move
        logs.clear()
        val restarted = SelfUpdate(host).apply { boot() }
        assertContentEquals(running, host.jarFile.readBytes())
        assertTrue(logs.single().let { "4.0.1" in it && "verified" in it && "clean stop" in it }, logs.toString())
        restarted.applyOwnPending()

        assertContentEquals(update, host.jarFile.readBytes())
        assertEquals("4.0.0", File(state, "previous.version").readText())
        assertContentEquals(running, File(state, "previous.jar").readBytes())
    }

    @Test fun `a rollback never stops the check, and a newer release beats the rollback copy`() {
        val host = host("4.0.1")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        File(state, "previous.jar").writeBytes(jar("4.0.0"))
        File(state, "previous.version").writeText("4.0.0")
        serve(manifest(listOf(entry("4.0.1", jar("4.0.1")))), null)
        SelfUpdate(host).apply { boot(); enabling() } // killed while enabling
        SelfUpdate(host).apply { boot(); enabling() } // and again

        val fix = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.1", jar("4.0.1")), entry("4.0.2", fix)), updated = "2026-12-09T00:00:00.000Z"), fix)
        val decision = assertNotNull(SelfUpdate(host).boot())

        assertEquals("4.0.2", decision.target.version)
        assertContentEquals(fix, File(host.stagingDir, "PluginPortal.jar").readBytes())
        assertEquals("4.0.1", File(state, "failed-versions").readText().trim())
    }

    @Test fun `a second failed start keeps a fix staged in the same start`() {
        val host = host("4.0.1")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        File(state, "previous.jar").writeBytes(jar("4.0.0"))
        File(state, "previous.version").writeText("4.0.0")
        serve(manifest(listOf(entry("4.0.1", jar("4.0.1")))), null)
        SelfUpdate(host).apply { boot(); enabling(); failed() }

        val fix = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.1", jar("4.0.1")), entry("4.0.2", fix)), updated = "2026-12-09T00:00:00.000Z"), fix)
        SelfUpdate(host).apply { boot(); enabling(); failed() }

        assertContentEquals(fix, File(host.stagingDir, "PluginPortal.jar").readBytes())
        assertEquals("4.0.1", File(state, "failed-versions").readText().trim())
    }

    @Test fun `Velocity puts the rollback copy in place at once, so a broken JAR gets no extra start`() {
        val host = host("4.0.1", applyOwnPending = true).apply { keys = emptyMap() }
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val previous = jar("4.0.0")
        File(state, "previous.jar").writeBytes(previous)
        File(state, "previous.version").writeText("4.0.0")

        SelfUpdate(host).apply { boot(); enabling() } // killed while enabling
        SelfUpdate(host).apply { boot(); enabling() } // and again
        SelfUpdate(host).apply { boot(); enabling() } // the third start restores 4.0.0, then is killed too

        assertContentEquals(previous, host.jarFile.readBytes()) // the next start loads 4.0.0
    }

    @Test fun `Velocity never installs an abandoned JAR without a trusted manifest`() {
        val host = host("4.0.0", applyOwnPending = true).apply { keys = emptyMap() }
        val running = host.jarFile.readBytes()
        val staged = jar("staged")
        host.stagingDir.mkdirs()
        File(host.stagingDir, "PluginPortal.jar").writeBytes(staged)

        SelfUpdate(host).apply { boot(); applyOwnPending() }

        assertContentEquals(running, host.jarFile.readBytes())
        assertContentEquals(staged, File(host.stagingDir, "PluginPortal.jar").readBytes())
    }

    @Test fun `a forced downgrade never crosses the minimum for rollout`() {
        val m = parsed(entry("4.0.0", jar("a")), entry("4.0.1", jar("b"), percent = 0),
            bad = listOf("4.0.2"), minSafe = "4.0.1")
        assertEquals("4.0.1", decide(m, current = "4.0.2").target.version)
    }

    @Test fun `only development builds trust the extra local signing key`() {
        val host = host("4.0.0").apply { keys = null }
        val prior = System.getProperty("pluginportal.devKey")
        try {
            System.setProperty("pluginportal.devKey", Base64.getEncoder().encodeToString(second.public.encoded))
            System.clearProperty("pluginportal.dev")
            assertEquals(SelfUpdate.RELEASE_KEYS.keys, SelfUpdate(host).keys().keys)
            System.setProperty("pluginportal.dev", "true")
            val trusted = SelfUpdate(host).keys()
            assertTrue(trusted.keys.containsAll(SelfUpdate.DEV_KEYS.keys))
            val text = manifest(emptyList())
            assertTrue(SelfUpdate.verify(text, listOf(sign(text, "dev-local", second.private)), trusted))
        } finally {
            System.setProperty("pluginportal.dev", "true")
            if (prior == null) System.clearProperty("pluginportal.devKey") else System.setProperty("pluginportal.devKey", prior)
        }
    }

    @Test fun `a download never opens a temporary file in the server update directory`() {
        val host = host("4.0.0")
        val bytes = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", bytes))), null)
        var visible = emptyList<String>()
        routes["/PluginPortal.jar"] = {
            visible = host.stagingDir.list().orEmpty().toList()
            it.respond(bytes)
        }
        assertNotNull(SelfUpdate(host).boot().staged)
        assertTrue(visible.isEmpty(), visible.toString())
    }

    @Test fun `boot clears only leftover updater partials`() {
        val host = host("4.0.0").apply { keys = emptyMap(); stagingDir.mkdirs() }
        val old = File(host.stagingDir, "PluginPortal-12345.part").apply { writeBytes(jar("4.0.1")) }
        val other = File(host.stagingDir, "Other-12345.part").apply { writeText("busy") }
        SelfUpdate(host).boot()
        assertFalse(old.exists())
        assertTrue(other.exists())
    }

    @Test fun `a competing Paper descriptor cannot override plugin yml`() {
        assertTrue("paper-plugin.yml" in refused(jar("4.0.1", paper = true)))
    }

    @Test fun `the updater and the entry interface must both be present`() {
        for (missing in listOf("SelfUpdate", "PortalEntry")) {
            assertTrue(missing in refused(jar("4.0.1", missing = missing)))
        }
    }

    @Test fun `generic staging leaves Plugin Portal for the bootstrap under any filename`() {
        for (type in listOf(ServerType.VELOCITY, ServerType.SPONGE)) {
            val host = host("4.0.0", applyOwnPending = true)
            fun bytes(version: String) = if (type == ServerType.SPONGE) spongeJar(version) else jar(version)
            host.jarFile.writeBytes(bytes("4.0.0"))
            val running = host.jarFile.readBytes()
            host.stagingDir.mkdirs()
            val pending = File(host.stagingDir, "Custom.jar").apply { writeBytes(bytes("4.0.1")) }
            val errors = StagedUpdates.apply(host.stagingDir, host.jarFile.parentFile, File(root, "backups"), listOf(type))
            assertTrue(errors.isEmpty(), errors.toString())
            assertTrue(pending.isFile, type.name)
            assertContentEquals(running, host.jarFile.readBytes())
        }
    }

    @Test fun `a later change on disk cannot become the running version's backup`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val updater = SelfUpdate(host)
        val running = host.jarFile.readBytes()
        updater.boot()
        updater.enabling()
        host.jarFile.writeBytes(update)
        updater.started()
        serve(manifest(listOf(entry("4.0.2", jar("4.0.2"), path = "/offline"))), null)
        updater.recheck()
        assertContentEquals(running, File(host.dataFolder, "self-update/previous.jar").readBytes())
    }

    @Test fun `a healthy start keeps the older backup until a replacement is actually staged`() {
        val host = host("4.0.1")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val previous = File(state, "previous.jar").apply { writeBytes(jar("4.0.0")) }
        File(state, "previous.version").writeText("4.0.0")
        val update = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", update))), null)
        val updater = SelfUpdate(host).apply { boot(); enabling(); started() }
        assertContentEquals(jar("4.0.0"), previous.readBytes())
        serve(manifest(listOf(entry("4.0.2", update))), update)
        updater.recheck()
        assertContentEquals(host.jarFile.readBytes(), previous.readBytes())
    }

    @Test fun `a first clean start promotes the running JAR if its replacement is already staged`() {
        val host = host("4.0.1")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val previous = File(state, "previous.jar").apply { writeBytes(jar("4.0.0")) }
        File(state, "previous.version").writeText("4.0.0")
        File(state, "failed-versions").writeText("4.0.1\n4.0.3")
        val update = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", update))), update)
        val updater = SelfUpdate(host).apply { boot(); enabling() }
        assertContentEquals(jar("4.0.0"), previous.readBytes())
        updater.started()
        assertEquals(setOf("4.0.3"), updater.failedVersions())
        assertContentEquals(host.jarFile.readBytes(), previous.readBytes())
    }

    @Test fun `a second failed enable keeps the earlier working backup for a failing fix`() {
        val host = host("4.0.1", true, "velocity")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        File(state, "previous.jar").writeBytes(jar("4.0.0"))
        File(state, "healthy").writeText("4.0.1")
        File(state, "start-marker").writeText("4.0.1\n1")
        val fix = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", fix))), fix)
        SelfUpdate(host).apply { boot(); enabling(); failed() }
        assertContentEquals(fix, host.jarFile.readBytes())
        val next = host("4.0.2", true, "velocity").apply { keys = emptyMap() }
        repeat(2) { SelfUpdate(next).apply { boot(); enabling() } }
        val recovery = SelfUpdate(next).apply { boot() }
        assertFalse(recovery.enabling(), logs.toString())
        assertContentEquals(jar("4.0.0"), host.jarFile.readBytes())
    }

    @Test fun `the first failed start gives a step that works without commands`() {
        val host = host("4.0.1", true, "velocity").apply { keys = emptyMap() }
        SelfUpdate(host).apply { boot(); enabling(); failed() }
        assertTrue("Restart" in logs.last() && "last working version" in logs.last() && "plugins/" !in logs.last() && "/pp" !in logs.last(), logs.toString())
    }

    @Test fun `two kills with no backup still allow enable and give offline recovery steps`() {
        val host = host("4.0.1").apply { keys = emptyMap() }
        repeat(2) { SelfUpdate(host).apply { boot(); enabling() } }
        val recovery = SelfUpdate(host).apply { boot() }
        assertTrue(recovery.enabling())
        assertTrue(logs.any { "4.0.1" in it && "twice" in it && "no other version" in it && "plugins/" in it && "/pp" !in it }, logs.toString())
        recovery.started()
        assertTrue(recovery.failedVersions().isEmpty())
        assertFalse(File(host.dataFolder, "self-update/start-marker").exists())
    }

    @Test fun `recovery cannot replace a good backup with the twice failed running version`() {
        val host = host("4.0.1")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val previous = File(state, "previous.jar").apply { writeBytes(jar("4.0.0")) }
        File(state, "previous.version").writeText("4.0.0")
        File(state, "healthy").writeText("4.0.1")
        File(state, "start-marker").writeText("4.0.1\n2")
        val fix = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", fix))), fix)
        val recovery = SelfUpdate(host).apply { boot() }
        assertFalse(recovery.enabling())
        assertContentEquals(fix, File(host.stagingDir, host.jarFile.name).readBytes())
        assertContentEquals(jar("4.0.0"), previous.readBytes())
    }

    @Test fun `a failed backup is ineligible even if its sidecar still names a healthy version`() {
        val host = host("4.0.2").apply { keys = emptyMap() }
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        File(state, "previous.jar").writeBytes(jar("4.0.1"))
        File(state, "previous.version").writeText("4.0.0")
        File(state, "failed-versions").writeText("4.0.1")
        File(state, "start-marker").writeText("4.0.2\n2")
        val recovery = SelfUpdate(host).apply { boot() }
        assertFalse(File(host.stagingDir, host.jarFile.name).exists())
        assertTrue(recovery.enabling())
    }

    @Test fun `rollback uses the Velocity descriptor even with a stale version file`() {
        val host = host("4.0.2", true, "velocity").apply { keys = emptyMap() }
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val earlier = jar("4.0.1")
        File(state, "previous.jar").writeBytes(earlier)
        File(state, "previous.version").writeText("4.0.2")
        File(state, "start-marker").writeText("4.0.2\n2")
        val recovery = SelfUpdate(host).apply { boot() }
        assertContentEquals(earlier, host.jarFile.readBytes())
        assertFalse(recovery.enabling())
        assertTrue(logs.any { "Restored 4.0.1" in it })
    }

    @Test fun `a recovery start gives no command even when a release is available for manual upgrade`() {
        val host = host("4.0.0", true, "sponge")
        File(host.dataFolder, "config.yml").apply { parentFile.mkdirs(); writeText("EnabledFeatures: {AUTOMATICALLY_UPDATE_PPP: false}") }
        File(host.dataFolder, "self-update/start-marker").apply { parentFile.mkdirs(); writeText("4.0.0\n2") }
        val update = spongeJar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update, servers = listOf("sponge")))), update)
        SelfUpdate(host).apply { boot(); enabling(); failed() }
        assertFalse(logs.any { "/pp " in it }, logs.toString())
        assertEquals(1, logs.count { "mods/" in it }, logs.toString())
    }

    @Test fun `a recovery enable that throws gives one warning and a step that works while disabled`() {
        val host = host("4.0.1").apply { keys = emptyMap() }
        File(host.dataFolder, "self-update/start-marker").apply { parentFile.mkdirs(); writeText("4.0.1\n2") }
        val recovery = SelfUpdate(host).apply { boot() }
        assertTrue(recovery.enabling())
        recovery.failed()
        assertEquals(1, logs.count { "no other version" in it }, logs.toString())
        assertEquals(1, logs.count { "plugins/" in it }, logs.toString())
        assertTrue("off for this start" in logs.last() && "/pp" !in logs.last(), logs.toString())
    }

    @Test fun `an update removed before Bukkit recovery cannot close the enable gate`() {
        val host = host("4.0.1")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        File(state, "start-marker").writeText("4.0.1\n1")
        val fix = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", fix))), fix)
        val updater = SelfUpdate(host).apply { boot(); enabling() }
        assertTrue(File(host.stagingDir, host.jarFile.name).delete())
        updater.failed()
        assertTrue(updater.enabling(), logs.toString())
        assertTrue("off for this start" in logs.last() && "/pp" !in logs.last(), logs.toString())
    }

    @Test fun `a missing staged file at shutdown returns the older backup`() {
        val host = host("4.0.1", true, "velocity")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val backup = File(state, "previous.jar").apply { writeBytes(jar("4.0.0")) }
        val fix = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", fix))), fix)
        val updater = SelfUpdate(host).apply { boot(); enabling(); started() }
        assertTrue(File(host.stagingDir, host.jarFile.name).delete())
        updater.applyOwnPending()
        assertContentEquals(jar("4.0.0"), backup.readBytes())
        assertContentEquals(jar("4.0.1"), host.jarFile.readBytes())
    }

    @Test fun `a failed fix falls back to the backup with a single restart instruction`() {
        val host = host("4.0.1", true, "velocity")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        File(state, "previous.jar").writeBytes(jar("4.0.0"))
        File(state, "start-marker").writeText("4.0.1\n1")
        val fix = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", fix))), fix)
        val updater = SelfUpdate(host).apply { boot(); enabling() }
        val staged = File(host.stagingDir, host.jarFile.name)
        assertContentEquals(fix, staged.readBytes())
        staged.writeText("interrupted copy")
        updater.failed()
        updater.applyOwnPending()
        assertContentEquals(jar("4.0.0"), host.jarFile.readBytes())
        assertFalse(updater.enabling())
        assertEquals(1, logs.count { "Restart the proxy" in it })
        assertFalse(logs.any { "no other version" in it || "Copy " in it })
    }

    @Test fun `Velocity recovery applies a verified pending fix without promising a later clean stop`() {
        val host = host("4.0.0", true, "velocity")
        val fix = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", fix))), fix)
        SelfUpdate(host).boot()
        File(host.dataFolder, "self-update/start-marker").writeText("4.0.0\n2")
        logs.clear()
        val recovery = SelfUpdate(host).apply { boot() }
        assertFalse(recovery.enabling())
        assertContentEquals(fix, host.jarFile.readBytes())
        assertFalse(logs.any { "clean stop" in it }, logs.toString())
    }

    @Test fun `a staged fix at recovery asks for one restart on Velocity`() {
        val host = host("4.0.1", true, "velocity")
        File(host.dataFolder, "self-update/start-marker").apply { parentFile.mkdirs(); writeText("4.0.1\n2") }
        val fix = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", fix))), fix)
        val recovery = SelfUpdate(host).apply { boot() }
        assertFalse(recovery.enabling())
        assertContentEquals(fix, host.jarFile.readBytes())
        assertEquals(1, logs.count { "Restart the proxy" in it }, logs.toString())
    }

    @Test fun `a recovery never overwrites a Bukkit update put there by the owner`() {
        val host = host("4.0.1").apply { keys = emptyMap() }
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        File(state, "previous.jar").writeBytes(jar("4.0.0"))
        File(state, "start-marker").writeText("4.0.1\n2")
        val manual = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(jar("4.0.3")) }
        val recovery = SelfUpdate(host).apply { boot() }
        assertContentEquals(jar("4.0.3"), manual.readBytes())
        assertTrue(recovery.enabling())
        assertTrue(logs.any { manual.name in it && "left" in it.lowercase() }, logs.toString())
    }

    @Test fun `a failed restore leaves the gate open and names both paths for manual recovery`() {
        val host = host("4.0.1", true, "velocity").apply { keys = emptyMap() }
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val backup = File(state, "previous.jar").apply { writeBytes(jar("4.0.0")) }
        File(state, "previous.version").writeText("4.0.0")
        File(state, "start-marker").writeText("4.0.1\n2")
        host.jarFile.delete()
        host.jarFile.mkdir() // a directory cannot be replaced by a file
        val recovery = SelfUpdate(host).apply { boot() }
        assertTrue(recovery.enabling())
        assertTrue(logs.any { backup.absolutePath in it && host.jarFile.absolutePath in it && "proxy" in it && ".part" !in it }, logs.toString())
        assertTrue(backup.isFile)
        recovery.failed()
        assertEquals(1, logs.count { "Copy " in it }, logs.toString())
        assertFalse(logs.any { "no other version" in it }, logs.toString())
    }

    @Test fun `Sponge publishes a complete update from a temporary file in mods and names the server`() {
        val host = host("4.0.0", true, "sponge")
        val fix = spongeJar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", fix, servers = listOf("sponge")))), fix)
        val updater = SelfUpdate(host).apply { boot() }
        val mods = host.jarFile.parentFile.toPath()
        mods.fileSystem.newWatchService().use { watch ->
            mods.register(watch, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE)
            updater.applyOwnPending()
            assertContentEquals(fix, host.jarFile.readBytes())
            val created = assertNotNull(watch.poll(2, TimeUnit.SECONDS)).pollEvents().map { it.context().toString() }
            assertTrue(created.any { it.endsWith(".part") }, created.toString())
            assertFalse(created.any { it.endsWith(".jar") && it != host.jarFile.name })
        }
        assertTrue(logs.any { "Restart the server" in it }, logs.toString())
    }

    @Test fun `a failed staged recovery on Sponge leaves the installed path and pending fix for the owner`() {
        val host = host("4.0.0", true, "sponge")
        val fix = spongeJar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", fix, servers = listOf("sponge")))), fix)
        File(host.dataFolder, "self-update/start-marker").apply { parentFile.mkdirs(); writeText("4.0.0\n2") }
        host.jarFile.delete()
        host.jarFile.mkdir()
        val recovery = SelfUpdate(host).apply { boot() }
        val pending = File(host.stagingDir, host.jarFile.name)
        assertTrue(recovery.enabling())
        assertContentEquals(fix, pending.readBytes())
        recovery.applyOwnPending()
        assertFalse(logs.any { "no other version" in it }, logs.toString())
        assertEquals(1, logs.count { "Copy " in it }, logs.toString())
        assertTrue(logs.any { pending.absolutePath in it && host.jarFile.absolutePath in it && "server" in it && ".part" !in it }, logs.toString())
    }

    @Test fun `boot clears abandoned download and backup copies without touching unrelated files`() {
        val host = host("4.0.0", true, "velocity").apply { keys = emptyMap() }
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val parts = listOf(File(state, "PluginPortal-123.part"), File(state, "previous-123.part"),
            File(host.jarFile.parentFile, "PluginPortal-123.part"))
        parts.forEach { it.writeText("partial") }
        val other = File(state, "other.part").apply { writeText("keep") }
        SelfUpdate(host).boot()
        assertTrue(parts.none { it.exists() })
        assertTrue(other.isFile)
    }

    @Test fun `the next version records the prior version's second crash before checking for updates`() {
        val host = host("4.0.2")
        File(host.dataFolder, "self-update/start-marker").apply { parentFile.mkdirs(); writeText("4.0.1\n2") }
        val bad = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", bad)), bad = listOf("4.0.2")), bad)
        val updater = SelfUpdate(host).apply { boot(); enabling(); started() }
        assertEquals(setOf("4.0.1"), updater.failedVersions())
        assertFalse(File(host.stagingDir, host.jarFile.name).exists())
    }

    @Test fun `a pulled update is removed even when its replacement fails to download`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val updater = SelfUpdate(host).apply { boot() }
        serve(manifest(listOf(entry("4.0.2", jar("4.0.2"), path = "/offline")), minSafe = "4.0.2"), null)
        updater.recheck()
        assertFalse(File(host.stagingDir, host.jarFile.name).exists())
        assertTrue("404" in updater.lastError())
    }

    @Test fun `a manual check withdraws a pulled download`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val updater = SelfUpdate(host).apply { boot() }
        serve(manifest(emptyList(), bad = listOf("4.0.1")), null)
        updater.check("stable", true)
        assertFalse(File(host.stagingDir, host.jarFile.name).exists())
    }

    @Test fun `a manual decision cannot overwrite a later signed pull`() {
        val host = host("4.0.0")
        val first = jar("4.0.1")
        val fix = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.1", first))), first)
        val updater = SelfUpdate(host)
        val old = updater.check("stable", true)
        serve(manifest(listOf(entry("4.0.2", fix, path = "/fix")), bad = listOf("4.0.1"), updated = "2026-12-09T00:00:00Z"), null)
        routes["/fix"] = { it.respond(fix) }
        updater.recheck()
        val superseded = assertFailsWith<SelfUpdate.Superseded> { updater.stage(old) }
        assertTrue("another" in superseded.message!!.lowercase() && "out of date" in superseded.message!!)
        assertContentEquals(fix, File(host.stagingDir, host.jarFile.name).readBytes())
    }

    @Test fun `an abandoned update can be withdrawn at boot or before shutdown`() {
        for (pullAtBoot in listOf(true, false)) {
            val host = host("4.0.0", applyOwnPending = true, platform = "velocity")
            val running = host.jarFile.readBytes()
            val update = jar("4.0.1")
            serve(manifest(listOf(entry("4.0.1", update))), update)
            SelfUpdate(host).boot()
            fun pull() = serve(manifest(emptyList(), bad = listOf("4.0.1")), null)
            if (pullAtBoot) pull()
            val updater = SelfUpdate(host).apply { boot() }
            if (!pullAtBoot) { pull(); updater.recheck() }
            updater.applyOwnPending()
            assertContentEquals(running, host.jarFile.readBytes())
            assertFalse(File(host.stagingDir, host.jarFile.name).exists())
        }
    }

    @Test fun `a manual pull also clears the join offer before the timer runs`() {
        val updater = SelfUpdate(host("4.0.0"))
        val oldAvailable = PluginPortalBase.updateIsAvailable
        val oldVersion = PluginPortalBase.latestVersion
        try {
            PluginPortalBase.updateIsAvailable = true
            PluginPortalBase.latestVersion = "4.0.1"
            serve(manifest(emptyList(), bad = listOf("4.0.1")), null)
            PluginPortalSelfUpdateManager.checkForUpgrade(updater, "stable")
            assertFalse(PluginPortalBase.updateIsAvailable)
            assertNull(PluginPortalBase.latestVersion)
        } finally {
            PluginPortalBase.updateIsAvailable = oldAvailable
            PluginPortalBase.latestVersion = oldVersion
        }
    }

    @Test fun `a withdrawn join offer is reported once`() {
        val host = host("4.0.0")
        File(host.dataFolder, "config.yml").apply { parentFile.mkdirs(); writeText("EnabledFeatures:\n  AUTOMATICALLY_UPDATE_PPP: false") }
        serve(manifest(listOf(entry("4.0.1", jar("4.0.1")))), null)
        val updater = SelfUpdate(host)
        assertEquals(SelfUpdate.Action.NOTIFY, updater.boot().action)
        serve(manifest(emptyList(), bad = listOf("4.0.1")), null)
        assertEquals(SelfUpdate.Action.NONE, updater.recheck()?.action)
        assertNull(updater.recheck())
    }

    @Test fun `a stopped periodic check cannot publish a blocked download or hold up the executor`() {
        val host = host("4.0.0")
        serve(manifest(emptyList()), null)
        val updater = SelfUpdate(host).apply { boot() }
        val bytes = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", bytes))), null)
        val waiting = CountDownLatch(1)
        val releaseDownload = CountDownLatch(1)
        val done = CountDownLatch(1)
        routes["/PluginPortal.jar"] = {
            waiting.countDown()
            releaseDownload.await(10, TimeUnit.SECONDS)
            it.respond(bytes)
        }
        val executor = Executors.newSingleThreadScheduledExecutor()
        val timer = PeriodicCheck({ _, task -> executor.schedule(task, 0, TimeUnit.MILLISECONDS) }) {
            try { updater.recheck(it) } finally { done.countDown() }
        }
        try {
            timer.start()
            assertTrue(waiting.await(5, TimeUnit.SECONDS))
            timer.stop()
            executor.shutdown()
            val terminated = executor.awaitTermination(1, TimeUnit.SECONDS)
            releaseDownload.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertFalse(File(host.stagingDir, host.jarFile.name).exists())
            assertTrue(terminated)
        } finally {
            releaseDownload.countDown()
            timer.stop()
            executor.shutdownNow()
        }
    }

    @Test fun `an abandoned automatic update may not retry a twice failed release`() {
        val host = host("4.0.0", applyOwnPending = true, platform = "velocity")
        val running = host.jarFile.readBytes()
        val update = jar("4.0.1")
        val pending = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(update) }
        File(host.dataFolder, "self-update/start-marker").apply { parentFile.mkdirs(); writeText("4.0.1\n2") }
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val updater = SelfUpdate(host).apply { boot(); applyOwnPending() }
        assertContentEquals(running, host.jarFile.readBytes())
        assertFalse(pending.exists())
        assertTrue(logs.any { "4.0.1" in it && "twice" in it && "Removed" in it }, logs.toString())
        updater.stage(updater.check("stable", true))
        updater.applyOwnPending()
        assertContentEquals(update, host.jarFile.readBytes())
    }

    @Test fun `Velocity leaves an installed replacement alone at shutdown`() = ownerChange("velocity", delete = false)
    @Test fun `Velocity leaves a removed JAR absent at shutdown`() = ownerChange("velocity", delete = true)
    @Test fun `Sponge leaves an installed replacement alone at shutdown`() = ownerChange("sponge", delete = false)
    @Test fun `Sponge leaves a removed JAR absent at shutdown`() = ownerChange("sponge", delete = true)
    @Test fun `Bukkit withdraws its update for a replaced JAR on disable`() = ownerChange("paper", delete = false)
    @Test fun `Bukkit withdraws its update for a deleted JAR on disable`() = ownerChange("paper", delete = true)
    @Test fun `a periodic check withdraws an update after the owner swaps the installed JAR`() =
        ownerChange("velocity", delete = false, recheck = true)

    private fun ownerChange(platform: String, delete: Boolean, recheck: Boolean = false) {
        val host = host("4.0.0", platform != "paper", platform)
        val update = if (platform == "sponge") spongeJar("4.0.1") else jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update, servers = listOf(platform)))), update)
        val updater = SelfUpdate(host).apply { boot(); enabling(); started() }
        val pending = File(host.stagingDir, host.jarFile.name)
        assertContentEquals(update, pending.readBytes())
        val replacement = if (platform == "sponge") spongeJar("4.0.2") else jar("4.0.2")
        if (delete) assertTrue(host.jarFile.delete()) else host.jarFile.writeBytes(replacement)
        if (recheck) updater.recheck() else {
            updater.stop()
            updater.applyOwnPending()
        }
        if (delete) assertFalse(host.jarFile.exists()) else assertContentEquals(replacement, host.jarFile.readBytes())
        assertFalse(pending.exists())
        assertTrue(logs.any { "4.0.1" in it && "changed" in it && "removed" in it }, logs.toString())
    }

    @Test fun `a pulled stage gives back the older working backup even after a new check`() {
        val host = host("4.0.1")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val previous = File(state, "previous.jar").apply { writeBytes(jar("4.0.0")) }
        File(state, "previous.version").writeText("4.0.0")
        val update = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", update))), update)
        val updater = SelfUpdate(host).apply { boot(); enabling(); started() }
        assertContentEquals(host.jarFile.readBytes(), previous.readBytes())
        serve(manifest(emptyList(), bad = listOf("4.0.2")), null)
        updater.recheck()
        assertContentEquals(jar("4.0.0"), previous.readBytes())
        assertEquals("4.0.0", File(state, "previous.version").readText())
        File(state, "start-marker").writeText("4.0.1\n2")
        assertFalse(SelfUpdate(host).apply { boot() }.enabling())
        assertContentEquals(jar("4.0.0"), File(host.stagingDir, host.jarFile.name).readBytes())
    }

    @Test fun `a kill before the shutdown move preserves a distinct backup when the release is withdrawn`() {
        val host = host("4.0.1", true, "velocity")
        val state = File(host.dataFolder, "self-update").apply { mkdirs() }
        val previous = File(state, "previous.jar").apply { writeBytes(jar("4.0.0")) }
        val update = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", update))), update)
        SelfUpdate(host).apply { boot(); enabling(); started() }
        serve(manifest(emptyList(), bad = listOf("4.0.2")), null)
        SelfUpdate(host).boot()
        assertContentEquals(jar("4.0.0"), previous.readBytes())
    }

    @Test fun `Bukkit leaves the owner's failed retry in place even when another release is offered`() {
        val host = host("4.0.0")
        val retry = jar("4.0.1")
        val fix = jar("4.0.2")
        File(host.dataFolder, "self-update/failed-versions").apply { parentFile.mkdirs(); writeText("4.0.1") }
        serve(manifest(listOf(entry("4.0.1", retry))), retry)
        val updater = SelfUpdate(host).apply { boot(); enabling(); started() }
        val pending = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(retry) }
        serve(manifest(listOf(entry("4.0.1", retry), entry("4.0.2", fix))), fix)
        updater.recheck()
        assertContentEquals(retry, pending.readBytes())
        assertTrue(logs.any { pending.name in it && "left" in it.lowercase() }, logs.toString())
    }

    @Test fun `Bukkit also leaves a hand replacement of its own staged JAR in place`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val updater = SelfUpdate(host).apply { boot(); enabling(); started() }
        val pending = File(host.stagingDir, host.jarFile.name)
        val manual = jar("4.0.2")
        pending.writeBytes(manual)
        serve(manifest(emptyList(), bad = listOf("4.0.1")), null)
        updater.recheck()
        assertContentEquals(manual, pending.readBytes())
    }

    @Test fun `Bukkit keeps a JAR staged by the owner even if its release was pulled`() {
        val host = host("4.0.0")
        val pending = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(jar("4.0.1")) }
        serve(manifest(emptyList(), bad = listOf("4.0.1")), null)
        SelfUpdate(host).boot()
        assertContentEquals(jar("4.0.1"), pending.readBytes())
        assertTrue(logs.any { pending.name in it && "left" in it.lowercase() })
    }

    @Test fun `a rejected legacy pending JAR does not block a valid replacement`() {
        val host = host("4.0.0", applyOwnPending = true, platform = "velocity")
        val invalid = jar("4.0.1", missing = "PortalEntry")
        val fix = jar("4.0.2")
        val pending = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(invalid) }
        serve(manifest(listOf(entry("4.0.1", invalid), entry("4.0.2", fix))), fix)
        SelfUpdate(host).boot()
        assertContentEquals(fix, pending.readBytes())
    }

    @Test fun `a manual stage outside the rollout gives the command to stage it again after a kill`() {
        val host = host("4.0.0", true, "velocity")
        val update = jar("4.0.1")
        val id = generateSequence("owner") { it + "x" }.first { SelfUpdate.bucket(it, "4.0.1") > 0 }
        File(host.dataFolder, "self-update/install-id").apply { parentFile.mkdirs(); writeText(id) }
        serve(manifest(listOf(entry("4.0.1", update, percent = 1))), update)
        val updater = SelfUpdate(host).apply { boot() }
        val pending = assertNotNull(updater.stage(updater.check("stable", true)))
        SelfUpdate(host).boot()
        assertFalse(pending.exists())
        assertTrue(logs.any { "4.0.1" in it && "/ppv upgrade --yes" in it && "again" in it }, logs.toString())
    }

    @Test fun `an interrupted beta upgrade from stable gives the requested channel in the retry command`() {
        val host = host("4.0.0", true, "velocity")
        val update = jar("4.0.1-beta.1")
        serve(manifest(listOf(entry("4.0.1-beta.1", update, channel = "beta"))), update)
        val updater = SelfUpdate(host).apply { boot() }
        val pending = assertNotNull(updater.stage(updater.check("beta", true)))
        SelfUpdate(host).boot()
        assertFalse(pending.exists())
        assertTrue(logs.any { "/ppv upgrade --yes --channel beta" in it }, logs.toString())
    }

    @Test fun `enabling the same instance again restarts manual and periodic checks`() {
        val host = host("4.0.0")
        serve(manifest(emptyList()), null)
        val updater = SelfUpdate(host).apply { boot(); enabling(); started(); stop() }
        assertNull(updater.check("stable", true))
        assertTrue(updater.enabling())
        updater.started()
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        assertEquals("4.0.1", updater.check("stable", true)?.target?.version)
        assertContentEquals(update, assertNotNull(updater.recheck()?.staged).readBytes())
    }

    private class Messages : Audience {
        val inbox = LinkedBlockingQueue<Component>()
        override fun sendMessage(message: Component) { inbox.add(message) }
        fun next() = assertNotNull(inbox.poll(3, TimeUnit.SECONDS), "missing upgrade reply")
        fun text() = PlainTextComponentSerializer.plainText().serialize(next())
    }

    @Test fun `a stopped updater answers upgrade after the checking message`() {
        val messages = Messages()
        SelfUpdate(host("4.0.0").apply { keys = emptyMap() }).apply { boot(); stop() }
        UpgradeSubCommand().onCommand(messages, false)
        assertTrue("Checking" in messages.text())
        assertTrue("stopped" in messages.text())
    }

    @Test fun `an interrupted manual stage explains why it stopped`() {
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val updater = SelfUpdate(host("4.0.0"))
        val decision = updater.check("stable", true)
        updater.stop()
        val messages = Messages()
        UpgradeSubCommand().performUpgrade(messages, updater, decision)
        assertTrue("Starting" in messages.text())
        assertTrue("stopped" in messages.text())
    }

    @Test fun `an explicit retry names the two failed starts before the owner confirms`() {
        val host = host("4.0.0")
        File(host.dataFolder, "self-update/failed-versions").apply { parentFile.mkdirs(); writeText("4.0.1") }
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        SelfUpdate(host).boot()
        val messages = Messages()
        UpgradeSubCommand().onCommand(messages, false)
        messages.next()
        val offer = messages.text()
        assertTrue("4.0.1" in offer && "failed" in offer && "twice" in offer, offer)
        assertTrue(offer.lines().size <= 10, "The retry warning pushed the offer out of closed chat")
    }

    @Test fun `the upgrade button suggests the command with its selected channel`() {
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update, channel = "beta"))), update)
        SelfUpdate(host("4.0.0")).boot()
        val messages = Messages()
        UpgradeSubCommand().onCommand(messages, false, "beta")
        messages.next()
        fun clicks(line: Component): List<Component> =
            listOfNotNull(line.takeIf { it.clickEvent() != null }) + line.children().flatMap(::clicks)
        val button = clicks(messages.next()).single()
        assertEquals(ClickEvent.suggestCommand("/pp upgrade --yes --channel beta"), button.clickEvent())
        assertTrue("4.0.1" in PlainTextComponentSerializer.plainText().serialize(button))
    }

    @Test fun `an upgrade on Velocity asks the owner to restart the proxy`() {
        val messages = Messages()
        UpgradeSubCommand().sendUpgradeSuccess(messages, "4.0.1", SelfUpdate(host("4.0.0", true, "velocity")))
        assertTrue("restart your proxy" in messages.text())
    }

    @Test fun `an abandoned update cannot downgrade a newer JAR the owner installed`() {
        val host = host("4.0.2", true, "velocity")
        val update = jar("4.0.1")
        val pending = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(update) }
        serve(manifest(listOf(entry("4.0.1", update))), update)
        SelfUpdate(host).apply { boot(); applyOwnPending() }
        assertContentEquals(jar("4.0.2"), host.jarFile.readBytes())
        assertFalse(pending.exists())
        assertTrue(logs.any { "4.0.1" in it && "older than the running 4.0.2" in it && "Removed" in it }, logs.toString())
    }

    @Test fun `an abandoned Sponge update needs an automatic stage decision even after a manual check`() {
        val host = host("4.0.0", true, "sponge")
        val update = spongeJar("4.0.1")
        val pending = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(update) }
        File(host.dataFolder, "config.yml").writeText("EnabledFeatures: {AUTOMATICALLY_UPDATE_PPP: false}")
        val updater = SelfUpdate(host).apply { boot() } // offline at startup
        serve(manifest(listOf(entry("4.0.1", update, servers = listOf("sponge")))), update)
        assertEquals("4.0.1", updater.check("stable", true).target.version)
        updater.applyOwnPending()
        assertFalse(pending.exists())
        assertContentEquals(spongeJar("4.0.0"), host.jarFile.readBytes())
        assertTrue(logs.any { "4.0.1" in it && "automatic" in it }, logs.toString())
    }

    @Test fun `an abandoned update is removed if the chosen replacement cannot download`() {
        val host = host("4.0.0", true, "velocity")
        val update = jar("4.0.1")
        val pending = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(update) }
        serve(manifest(listOf(entry("4.0.1", update), entry("4.0.2", jar("4.0.2")))), null)
        SelfUpdate(host).apply { boot(); applyOwnPending() }
        assertFalse(pending.exists())
        assertContentEquals(jar("4.0.0"), host.jarFile.readBytes())
        assertTrue(logs.any { "4.0.1" in it && "4.0.2" in it }, logs.toString())
    }

    @Test fun `an unlisted abandoned update is identified in the log before removal`() {
        val host = host("4.0.0", true, "velocity")
        val pending = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(jar("4.0.1")) }
        serve(manifest(emptyList()), null)
        SelfUpdate(host).boot()
        assertFalse(pending.exists())
        assertTrue(logs.any { "4.0.1" in it && "signed" in it }, logs.toString())
    }

    @Test fun `an offline Bukkit reload can still withdraw its own stage at clean stop`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val staged = assertNotNull(SelfUpdate(host).boot().staged)
        // Existing records have no installed hash.
        File(host.dataFolder, "self-update/staged").writeText("4.0.1\n${sha256(update)}")
        routes.clear()
        val reload = SelfUpdate(host)
        assertNull(reload.boot())
        host.jarFile.writeBytes(jar("4.0.3"))
        reload.stop()
        reload.applyOwnPending()
        assertFalse(staged.exists())
        assertFalse(File(host.dataFolder, "self-update/staged").exists())
        assertContentEquals(jar("4.0.3"), host.jarFile.readBytes())
    }

    @Test fun `a replacement already running at reload cancels the stage before the first request`() {
        val host = host("4.0.0")
        val update = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", update))), update)
        val staged = assertNotNull(SelfUpdate(host).boot().staged)
        var pendingAtRequest: Boolean? = null
        routes["/v4/self"] = { pendingAtRequest = staged.exists(); it.sendResponseHeaders(503, -1) }
        SelfUpdate(host("4.0.1")).boot()
        assertEquals(false, pendingAtRequest)
        assertFalse(staged.exists())
    }

    @Test fun `a differently named owner update takes precedence on Paper and Folia but not Spigot`() {
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update, servers = emptyList()))), update)
        for (platform in listOf("paper", "folia", "spigot")) {
            val host = host("4.0.0", platform = platform)
            val owner = File(host.stagingDir, "owner.jar").apply { parentFile.mkdirs(); writeBytes(jar("4.0.3")) }
            val decision = SelfUpdate(host).boot()
            assertContentEquals(jar("4.0.3"), owner.readBytes())
            if (platform == "spigot") assertContentEquals(update, decision.staged.readBytes())
            else {
                assertTrue("update/owner.jar" in decision.reason, decision.reason)
                assertFalse(File(host.stagingDir, host.jarFile.name).exists())
            }
        }
    }

    @Test fun `a new owner's JAR beside a pending update leaves only the owner's JAR on Paper`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val updater = SelfUpdate(host)
        val staged = assertNotNull(updater.boot().staged)
        val owner = File(host.stagingDir, "replacement.jar").apply { writeBytes(jar("4.0.3")) }
        updater.stop()
        updater.applyOwnPending()
        assertContentEquals(jar("4.0.3"), owner.readBytes())
        assertFalse(staged.exists())
    }

    @Test fun `the owner warning says which announced update it removed, at a check and after a restart`() {
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        for (restart in listOf(false, true)) {
            val host = host("4.0.0")
            val updater = SelfUpdate(host)
            val staged = assertNotNull(updater.boot().staged)
            val owner = File(host.stagingDir, "Mine.jar").apply { writeBytes(jar("4.0.3")) }
            logs.clear()
            if (restart) SelfUpdate(host).boot() else repeat(2) { updater.recheck() }
            assertFalse(staged.exists())
            val warning = logs.single { "Mine.jar" in it }
            assertTrue(listOf("4.0.3", "update/Mine.jar", "removed the 4.0.1 update").all { it in warning }, warning)
            owner.delete()
        }
    }

    @Test fun `Paper follows the record after a rename and withdraws only the pulled stage`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val staged = assertNotNull(SelfUpdate(host).boot().staged)
        val renamed = File(host.stagingDir, "renamed.bin")
        assertTrue(staged.renameTo(renamed))
        val other = File(host.stagingDir, "Other.jar").apply { writeBytes(jar("4.0.3", name = "Other")) }
        serve(manifest(emptyList(), bad = listOf("4.0.1")), null)
        SelfUpdate(host).boot()
        assertTrue(other.exists())
        assertFalse(renamed.exists())
        assertFalse(File(host.dataFolder, "self-update/staged").exists())
    }

    @Test fun `a later pull warns once more about the same owner update`() {
        val host = host("4.0.0")
        File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(jar("4.0.3")) }
        serve(manifest(emptyList()), null)
        val updater = SelfUpdate(host).apply { boot(); recheck() }
        serve(manifest(emptyList(), bad = listOf("4.0.0")), null)
        repeat(2) { updater.recheck() }
        assertEquals(1, logs.count { "4.0.3" in it && "pulled" !in it })
        assertEquals(1, logs.count { "4.0.0" in it && "pulled" in it })
    }

    @Test fun `a broken Spigot update names the relative file to delete before restarting`() {
        val host = host("4.0.0", platform = "spigot")
        File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeText("invalid") }
        serve(manifest(emptyList()), null)
        SelfUpdate(host).apply { boot(); recheck() }
        val warning = logs.single { "update/PluginPortal.jar" in it }
        assertTrue("Delete" in warning && "before restarting" in warning && root.path !in warning, warning)
    }

    @Test fun `Paper uses paper-plugin yml before plugin yml for a renamed owner update`() {
        val host = host("4.0.0")
        val owner = File(host.stagingDir, "custom.jar").apply { parentFile.mkdirs() }
        JarOutputStream(owner.outputStream()).use { jar ->
            jar.putNextEntry(fixtureEntry("plugin.yml"))
            jar.write("name: Other\nversion: 1.0\nmain: other.Main\n".toByteArray())
            jar.putNextEntry(fixtureEntry("paper-plugin.yml"))
            jar.write("name: PluginPortal\nversion: '4.0.3 custom'\nmain: $BUKKIT_MAIN\napi-version: '1.21'\n".toByteArray())
        }
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        assertTrue("update/custom.jar" in SelfUpdate(host).boot().reason)
        assertFalse(File(host.stagingDir, host.jarFile.name).exists())
    }

    @Test fun `a Bukkit reload can withdraw a pulled stage and replace it before restart`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        SelfUpdate(host).apply { boot(); enabling(); started(); stop(); applyOwnPending() }
        val pending = File(host.stagingDir, host.jarFile.name)
        assertContentEquals(update, pending.readBytes())
        val reload = SelfUpdate(host).apply { boot(); enabling(); started() }
        val fix = jar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", fix)), bad = listOf("4.0.1")), fix)
        reload.recheck()
        assertContentEquals(fix, pending.readBytes())
        assertTrue(logs.any { "4.0.1" in it && "pulled" in it })
        pending.copyTo(host.jarFile, overwrite = true)
        pending.delete()
        SelfUpdate(host("4.0.2")).boot()
        assertFalse(File(host.dataFolder, "self-update/staged").exists())
    }

    @Test fun `an owner replacement after a Bukkit reload pauses updates once per JAR and names a pulled install`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), update)
        val pending = assertNotNull(SelfUpdate(host).boot().staged)
        pending.writeBytes(jar("4.0.3"))
        serve(manifest(listOf(entry("4.0.1", update)), bad = listOf("4.0.0")), update)
        logs.clear()
        val reload = SelfUpdate(host).apply { boot(); recheck(); check("stable", true) }
        assertContentEquals(jar("4.0.3"), pending.readBytes())
        assertEquals(1, logs.size, logs.toString())
        assertTrue(listOf("4.0.0", "pulled", "4.0.3", pending.name, "won't update", "delete").all { it in logs.single() })
        assertFalse(File(host.dataFolder, "self-update/staged").exists())
        pending.writeBytes(jar("4.0.4"))
        reload.recheck()
        assertEquals(2, logs.size)
        assertTrue("4.0.4" in logs.last())
        pending.delete()
        assertContentEquals(update, assertNotNull(reload.recheck()?.staged).readBytes())
    }

    @Test fun `a verified repair can replace an invalid Bukkit update but leaves it until then`() {
        val host = host("4.0.0")
        val pending = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeText("not a ZIP") }
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update)), bad = listOf("4.0.0")), jar("wrong"))
        val updater = SelfUpdate(host).apply { boot() }
        assertEquals("not a ZIP", pending.readText())
        assertTrue(logs.any { pending.name in it })
        serve(manifest(listOf(entry("4.0.1", update)), bad = listOf("4.0.0")), update)
        assertContentEquals(update, assertNotNull(updater.recheck()?.staged).readBytes())
    }

    @Test fun `a changed install pauses checks with one restart instruction on the proxy`() {
        val host = host("4.0.0", true, "velocity")
        serve(manifest(emptyList()), null)
        val updater = SelfUpdate(host).apply { boot(); enabling(); started() }
        host.jarFile.writeBytes(jar("4.0.2"))
        logs.clear()
        repeat(2) { updater.recheck() }
        assertNull(updater.check("stable", true).target)
        assertEquals(1, logs.size, logs.toString())
        assertTrue("Restart the proxy" in logs.single())
    }

    @Test fun `a JAR changed during a manual upgrade is not a failed download`() {
        val host = host("4.0.0", true, "sponge")
        serve(manifest(emptyList()), null)
        val updater = SelfUpdate(host).apply { boot(); enabling(); started() }
        val update = spongeJar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update, servers = listOf("sponge")))), update)
        val offer = updater.check("stable", true)
        host.jarFile.writeBytes(spongeJar("4.0.2"))
        val before = ServerTelemetryManager.outcomes().selfUpdate
        val messages = Messages()
        logs.clear()
        UpgradeSubCommand().performUpgrade(messages, updater, offer)
        messages.next()
        val reply = messages.text()
        assertTrue("Restart the server" in reply && "download" !in reply, reply)
        assertEquals(before, ServerTelemetryManager.outcomes().selfUpdate)
        assertTrue("download" !in logs.single())
        assertContentEquals(spongeJar("4.0.2"), host.jarFile.readBytes())
    }

    @Test fun `a hand placed Bukkit JAR during an automatic download cancels the offer without failure telemetry`() {
        val host = host("4.0.0")
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), null)
        val pending = File(host.stagingDir, host.jarFile.name)
        routes["/PluginPortal.jar"] = { pending.writeBytes(jar("4.0.2")); it.respond(update) }
        val before = ServerTelemetryManager.outcomes().selfUpdate
        val updater = SelfUpdate(host)
        assertNull(updater.boot().target)
        assertContentEquals(jar("4.0.2"), pending.readBytes())
        assertEquals(1, logs.count { pending.name in it })
        assertFalse(logs.any { "Could not download" in it })
        val executor = Executors.newSingleThreadScheduledExecutor()
        try {
            PluginPortalSelfUpdateManager.start(executor)
            assertEquals(before, ServerTelemetryManager.outcomes().selfUpdate)
            assertFalse(PluginPortalBase.updateIsAvailable)
        } finally {
            PluginPortalSelfUpdateManager.stopPeriodicCheck()
            executor.shutdownNow()
        }
    }

    @Test fun `a malformed Sponge plugin list is an invalid JAR and cannot block a later fix`() {
        val host = host("4.0.0", true, "sponge")
        val invalid = spongeJar("4.0.1", plugins = "{}")
        val pending = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(invalid) }
        serve(manifest(listOf(entry("4.0.1", invalid, servers = listOf("sponge")))), null)
        val updater = SelfUpdate(host)
        assertNotNull(updater.boot())
        assertFalse(pending.exists())
        assertTrue(logs.any { "4.0.1" in it && "sponge_plugins.json" in it }, logs.toString())
        val fix = spongeJar("4.0.2")
        serve(manifest(listOf(entry("4.0.2", fix, servers = listOf("sponge")))), fix)
        assertNotNull(updater.recheck()?.staged)
        assertContentEquals(fix, pending.readBytes())
    }

    @Test fun `development checks leave the production replay stamp intact`() {
        val host = host("4.0.0")
        val production = File(host.dataFolder, "self-update/manifest-updated").apply {
            parentFile.mkdirs()
            writeText("2026-12-07T00:00:00Z")
        }
        serve(manifest(emptyList()), null)
        SelfUpdate(host).boot()
        assertEquals("2026-12-07T00:00:00Z", production.readText())
        assertEquals("2026-12-08T00:00:00Z", File(production.parentFile, "manifest-updated-dev").readText())
    }

    @Test fun `a later pause withdraws a release adopted after a crash`() {
        val host = host("4.0.0", true, "velocity")
        val update = jar("4.0.1")
        val pending = File(host.stagingDir, host.jarFile.name).apply { parentFile.mkdirs(); writeBytes(update) }
        serve(manifest(listOf(entry("4.0.1", update))), null)
        val updater = SelfUpdate(host).apply { boot() }
        assertTrue(pending.isFile)
        serve(manifest(listOf(entry("4.0.1", update, paused = true)), updated = "2026-12-09T00:00:00Z"), null)
        updater.recheck()
        updater.applyOwnPending()
        assertFalse(pending.exists())
        assertContentEquals(jar("4.0.0"), host.jarFile.readBytes())
    }

    @Test fun `shutdown cancels a manual download without waiting for the network`() {
        val host = host("4.0.0", true, "velocity")
        serve(manifest(emptyList()), null)
        val updater = SelfUpdate(host).apply { boot() }
        val update = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", update))), null)
        val decision = updater.check("stable", true)
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        routes["/PluginPortal.jar"] = {
            waiting.countDown()
            release.await(10, TimeUnit.SECONDS)
            it.respond(update)
        }
        val executor = Executors.newFixedThreadPool(2)
        try {
            val staged = executor.submit<File?> { updater.stage(decision) }
            assertTrue(waiting.await(5, TimeUnit.SECONDS))
            executor.submit {
                PluginPortalSelfUpdateManager.stopPeriodicCheck()
                updater.applyOwnPending()
            }.get(2, TimeUnit.SECONDS)
            assertTrue(updater.enabling()) // the old download cannot publish into a new enable
            executor.submit { updater.started() }.get(2, TimeUnit.SECONDS)
            release.countDown()
            assertNull(staged.get(5, TimeUnit.SECONDS))
            assertFalse(File(host.stagingDir, host.jarFile.name).exists())
            assertContentEquals(jar("4.0.0"), host.jarFile.readBytes())
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun `report clears both parts of the join notice after an offer is withdrawn`() {
        val host = host("4.0.0")
        File(host.dataFolder, "config.yml").apply { parentFile.mkdirs(); writeText("EnabledFeatures: {AUTOMATICALLY_UPDATE_PPP: false}") }
        serve(manifest(listOf(entry("4.0.1", jar("4.0.1")))), null)
        val updater = SelfUpdate(host).apply { boot() }
        val oldAvailable = PluginPortalBase.updateIsAvailable
        val oldVersion = PluginPortalBase.latestVersion
        val executor = Executors.newSingleThreadScheduledExecutor()
        try {
            PluginPortalSelfUpdateManager.start(executor)
            assertTrue(PluginPortalBase.updateIsAvailable)
            assertEquals("4.0.1", PluginPortalBase.latestVersion)
            serve(manifest(emptyList(), bad = listOf("4.0.1")), null)
            assertEquals(SelfUpdate.Action.NONE, updater.recheck()?.action)
            PluginPortalSelfUpdateManager.start(executor)
            assertFalse(PluginPortalBase.updateIsAvailable)
            assertNull(PluginPortalBase.latestVersion)
        } finally {
            PluginPortalSelfUpdateManager.stopPeriodicCheck()
            executor.shutdownNow()
            PluginPortalBase.updateIsAvailable = oldAvailable
            PluginPortalBase.latestVersion = oldVersion
        }
    }

    @Test fun `a superseded manual offer gives a new check command without counting a download failure`() {
        val host = host("4.0.0")
        val bytes = jar("4.0.1")
        serve(manifest(listOf(entry("4.0.1", bytes))), bytes)
        val updater = SelfUpdate(host)
        val old = updater.check("stable", true)
        serve(manifest(emptyList(), bad = listOf("4.0.1")), null)
        updater.recheck()
        val before = ServerTelemetryManager.outcomes().selfUpdate
        val lines = mutableListOf<String>()
        val audience = object : Audience {
            override fun sendMessage(message: Component) {
                lines += PlainTextComponentSerializer.plainText().serialize(message)
            }
        }
        UpgradeSubCommand().performUpgrade(audience, updater, old)
        assertEquals(before, ServerTelemetryManager.outcomes().selfUpdate)
        assertTrue("out of date" in lines.last() && "/pp upgrade" in lines.last(), lines.toString())
        assertFalse("download" in lines.last())
    }

    @Test fun `a failed enable stops the partial runtime and preserves the startup error`() {
        var stops = 0
        val failure = IllegalStateException("command registration")
        val entry = object : PortalEntry {
            override fun enable() { throw failure }
            override fun disable() { stops++; error("shutdown") }
        }
        assertEquals(failure, assertFailsWith<IllegalStateException> { entry.enableWithCleanup() })
        assertEquals(1, stops)
        assertEquals("shutdown", failure.suppressed.single().message)
    }

    // Fixtures

    private fun host(version: String, applyOwnPending: Boolean = false, platform: String = "paper", minecraft: String = "1.21.4"): SelfUpdate.Host {
        val plugins = File(root, "plugins").apply { mkdirs() }
        val jar = File(plugins, "PluginPortal.jar").apply { writeBytes(if (platform == "sponge") spongeJar(version) else jar(version)) }
        return SelfUpdate.Host(
            logger, File(plugins, "PluginPortal"), jar, File(plugins, if (applyOwnPending) "PluginPortal/pending-updates" else "update"),
            version, platform, minecraft, if (platform == "velocity") "ppv" else "pp", applyOwnPending,
        ).apply {
            apiBase = base
            keys = trusted()
            java = 21
        }
    }

    private fun assertNoPartials(host: SelfUpdate.Host) {
        val leftovers = host.stagingDir.listFiles().orEmpty().filter { it.name.endsWith(".part") }
        assertTrue(leftovers.isEmpty(), leftovers.toString())
    }

    private fun trusted() = mapOf("release" to release.public)

    private fun serve(text: String, jar: ByteArray?, signature: Array<String> = sign(text, "release", release.private)) {
        val body = """{"manifest":${quote(text)},"signatures":[{"keyId":"${signature[0]}","signature":"${signature[1]}"}]}"""
        routes["/v4/self"] = { it.respond(body.toByteArray()) }
        if (jar != null) routes["/PluginPortal.jar"] = { it.respond(jar) }
    }

    private fun com.sun.net.httpserver.HttpExchange.respond(bytes: ByteArray) {
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.write(bytes)
    }

    private fun entry(
        version: String, jar: ByteArray, channel: String = "stable", percent: Int = 100, paused: Boolean = false,
        java: Int = 17, mc: String = ">=1.18.2", servers: List<String> = listOf("paper", "velocity"), path: String = "/PluginPortal.jar",
    ) = """    {
      "version": "$version",
      "channel": "$channel",
      "url": "BASE$path",
      "sha256": "${sha256(jar)}",
      "size": ${jar.size},
      "published": "2026-12-08T00:00:00.000Z",
      "notes": "Fixes things.",
      "requires": {
        "java": $java,
        "servers": [${servers.joinToString(",") { "\n          \"$it\"" }}${if (servers.isEmpty()) "" else "\n        "}],
        "mc": "$mc"
      },
      "rollout": {
        "percent": $percent,
        "paused": $paused
      }
    }"""

    /** Shaped like renderManifest's output. */
    private fun manifest(
        releases: List<String>, bad: List<String> = emptyList(), minSafe: String? = null, updated: String = "2026-12-08T00:00:00.000Z",
    ) = """{
  "schema": 1,
  "updated": "$updated",
  "releases": [
${releases.joinToString(",\n")}
  ],
  "badVersions": [${bad.joinToString(", ") { "\"$it\"" }}],
  "minSafeVersion": ${minSafe?.let { "\"$it\"" } ?: "null"}
}
""".replace("BASE", base)

    /** Shaped like the main JAR: both descriptors for [version], and class files that need Java [java]. */
    private fun jar(
        version: String, java: Int = 17, bootstrapJava: Int = java, name: String = "PluginPortal", main: String = BUKKIT_MAIN,
        velocity: String = """{"id":"pluginportal","name":"PluginPortal","version":"$version","main":"$VELOCITY_MAIN"}""",
        paper: Boolean = false, missing: String? = null,
        extraYaml: String = "api-version: 1.13\nfolia-supported: true\n",
    ): ByteArray = ByteArrayOutputStream().also { out ->
        JarOutputStream(out).use { jar ->
            jar.putNextEntry(fixtureEntry("plugin.yml")); jar.write("name: $name\nmain: $main\nauthor: Flyte\nversion: $version\n$extraYaml".toByteArray())
            jar.putNextEntry(fixtureEntry("velocity-plugin.json")); jar.write(velocity.toByteArray())
            jar.classFile(BUKKIT_MAIN, java)
            jar.classFile(VELOCITY_MAIN, java)
            if (paper) jar.putNextEntry(fixtureEntry("paper-plugin.yml"))
            if (missing != "SelfUpdate") jar.classFile("gg.flyte.pluginportal.bootstrap.SelfUpdate", bootstrapJava)
            if (missing != "PortalEntry") jar.classFile("gg.flyte.pluginportal.bootstrap.PortalEntry", bootstrapJava)
        }
    }.toByteArray()

    /** Shaped like the Sponge JAR: a Sponge descriptor and no Bukkit or Velocity one. */
    private fun spongeJar(
        version: String, java: Int = 17, entrypoint: String = SPONGE_MAIN,
        plugins: String = """[{"id":"pluginportal","version":"$version","entrypoint":"$entrypoint"}]""",
    ): ByteArray = ByteArrayOutputStream().also { out ->
        JarOutputStream(out).use { jar ->
            jar.putNextEntry(fixtureEntry("META-INF/sponge_plugins.json"))
            jar.write("""{"loader":{"name":"java_plain","version":"1.0"},"plugins":$plugins}""".toByteArray())
            jar.classFile(SPONGE_MAIN, java)
            jar.classFile("gg.flyte.pluginportal.bootstrap.SelfUpdate", java)
            jar.classFile("gg.flyte.pluginportal.bootstrap.PortalEntry", java)
            jar.classFile("gg.flyte.pluginportal.sponge.SpongeEntry", java)
        }
    }.toByteArray()

    private fun fixtureEntry(name: String) = JarEntry(name).apply { time = 0L }

    /** A class file header: enough for the Java version check, which reads nothing else. */
    private fun JarOutputStream.classFile(name: String, java: Int) {
        putNextEntry(fixtureEntry(name.replace('.', '/') + ".class"))
        write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte(), 0, 0, 0, (44 + java).toByte()))
    }

    private fun sign(text: String, keyId: String, key: PrivateKey): Array<String> {
        val signer = Signature.getInstance("Ed25519").apply { initSign(key); update(text.toByteArray()) }
        return arrayOf(keyId, Base64.getEncoder().encodeToString(signer.sign()))
    }

    private fun quote(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun ed25519(): KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
}
