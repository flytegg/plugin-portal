package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.types.ModrinthPlatformEntry
import gg.flyte.pluginportal.common.types.Platforms
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.types.HangarPlatformEntry
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.util.currentServerTypePreference
import gg.flyte.pluginportal.plugin.TestServer.api
import gg.flyte.pluginportal.plugin.TestServer.catalog
import gg.flyte.pluginportal.plugin.TestServer.console
import gg.flyte.pluginportal.plugin.TestServer.text
import gg.flyte.pluginportal.plugin.TestServer.version
import gg.flyte.pluginportal.plugin.adapters.AdapterPluginCache
import gg.flyte.pluginportal.plugin.adapters.AdapterPluginCache.findFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Date
import java.util.jar.JarFile
import java.util.logging.Handler
import java.util.logging.LogRecord

/** Install, update, updateAll and uninstall through the real command dispatcher against the fake API. */
class ManagedPluginsTest {
    @BeforeEach fun reset() = TestServer.reset()

    private fun records(name: String) = LocalPluginCache.filter { it.name == name }

    /** Every JAR in the plugins and update folders whose plugin.yml names [name], with its declared version. */
    private fun jars(name: String): Map<File, String> = listOf(TestServer.installDirectory, TestServer.updateDirectory)
        .flatMap { it.listFiles { file -> file.extension == "jar" }.orEmpty().toList() }
        .mapNotNull { file ->
            JarFile(file).use { jar ->
                val yml = jar.getJarEntry("plugin.yml")?.let { jar.getInputStream(it).reader().readText() } ?: return@use null
                if (Regex("(?m)^name: (.+)$").find(yml)?.groupValues?.get(1) != name) return@use null
                file to Regex("(?m)^version: (.+)$").find(yml)!!.groupValues[1]
            }
        }.toMap()

    private fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    private fun downloads() = api.requests.filter { it.startsWith("/files/") }

    /** Replaces [name] in the catalog, as if the marketplace published new versions. */
    private fun publish(name: String, vararg numbers: String) {
        TestServer.fixtures.removeIf { it.name == name }
        catalog(name, *numbers.mapIndexed { index, number -> version(name, number, released = 2_000_000_000_000 - index) }.toTypedArray())
    }

    /** A Bukkit-family server type this server doesn't run: the API skips its builds unless asked. */
    private fun otherType(): ServerType = listOf(ServerType.PURPUR, ServerType.PUFFERFISH).first { it !in currentServerTypePreference() }

    private fun premium() {
        api.validKey = "pp_fixture_premium"
        Config.setApiKey("pp_fixture_premium")
        assertTrue(PortalApplication.refreshEntitlement())
    }

    private fun withUnreadable(file: File, action: () -> Unit) {
        try {
            file.setReadable(false, false)
            org.junit.jupiter.api.Assumptions.assumeFalse(file.canRead())
            action()
        } finally {
            file.setReadable(true)
        }
    }

    @Test
    fun `an unreadable JAR does not prevent updating and uninstalling another plugin`() {
        val names = listOf("Fixture", "Other")
        names.forEach { publish(it, "1.0"); console("pp install $it") }
        val files = TestServer.installDirectory.listFiles()!!.mapNotNull { file ->
            LocalPluginCache.singleOrNull { it.fileName == file.name && it.name in names }?.let { file to it.name }
        }
        assertEquals(2, files.size)
        val (broken, kept) = files.first()
        val (jar, target) = files.last()
        withUnreadable(broken) {
            startWithCache()
            publish(target, "2.0", "1.0")
            val update = text(console("pp update $target"))
            val staged = File(TestServer.updateDirectory, jar.name)
            assertTrue(staged.isFile && records(target).single().version == "2.0", update)
            val uninstall = text(console("pp uninstall $target"))
            assertTrue(records(target).isEmpty() && !jar.exists() && !staged.exists(), uninstall)
            assertTrue(broken.isFile && records(kept).size == 1)
        }
    }

    @Test
    fun `an unreadable install destination is kept and the owner gets permission advice`() = withJarFormat("{plugin-name}") {
        publish("Fixture", "1.0")
        val occupied = File(TestServer.installDirectory, "Fixture.jar").apply { writeText("someone else's file") }
        withUnreadable(occupied) {
            val reply = text(console("pp install Fixture"))
            assertTrue("Fixture.jar" in reply && "permissions" in reply, reply)
            assertTrue(downloads().isEmpty() && records("Fixture").isEmpty())
        }
        assertEquals("someone else's file", occupied.readText())
    }

    @Test
    fun `an unreadable target gives permission advice and keeps its record`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val original = jars("Fixture").keys.single()
        val installed = records("Fixture").single()
        publish("Fixture", "2.0", "1.0")
        withUnreadable(original) {
            for (action in listOf("update", "uninstall", "install")) {
                val reply = text(console("pp $action Fixture"))
                assertTrue("permissions" in reply && "Fixture" in reply && "/pp install" !in reply, reply)
                assertEquals(listOf(installed), records("Fixture"))
                assertTrue(original.isFile)
            }
        }
    }

    @Test
    fun `a missing current JAR names the unreadable file that prevents verification`() {
        for (name in listOf("Fixture", "Other")) {
            publish(name, "1.0")
            console("pp install $name")
        }
        assertTrue(jars("Fixture").keys.single().delete())
        val unreadable = jars("Other").keys.single()
        withUnreadable(unreadable) {
            startWithCache()
            val reply = text(console("pp update Fixture"))
            assertTrue(unreadable.name in reply && "permissions" in reply, reply)
        }
    }

    @Test
    fun `an explicit version cannot be reported as installed after its JAR disappears`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        assertTrue(jars("Fixture").keys.single().delete())
        val reply = text(console("pp update Fixture --version 1.0"))
        assertTrue("Fixture" in reply && "/pp install" in reply, reply)
        val reinstall = text(console("pp install Fixture"))
        assertEquals("1.0", jars("Fixture").values.singleOrNull(), reinstall)
        assertEquals(sha256(jars("Fixture").keys.single()), records("Fixture").single().sha256)
        assertTrue("already installed" in text(console("pp install Fixture")))
        assertEquals(2, downloads().size)
    }

    @Test
    fun `a plugin kept because another JAR is unreadable names that JAR when a command can't verify it`() {
        for (name in listOf("Fixture", "Other")) {
            publish(name, "1.0")
            console("pp install $name")
        }
        assertTrue(jars("Fixture").keys.single().delete())
        val unreadable = jars("Other").keys.single()
        withUnreadable(unreadable) {
            startWithCache()
            assertEquals(1, records("Fixture").size)
            publish("Fixture", "2.0", "1.0")
            for (action in listOf("update", "uninstall")) {
                val reply = text(console("pp $action Fixture"))
                assertTrue(unreadable.name in reply && "permissions" in reply, reply)
            }
        }
    }

    @Test
    fun `recognize names an unreadable JAR instead of saying nothing`() {
        premium()
        val jar = File(TestServer.installDirectory, "Locked.jar").apply { writeText("not readable") }
        withUnreadable(jar) {
            val reply = text(console("pp recognize Locked.jar"))
            assertTrue("Locked.jar" in reply && "permissions" in reply, reply)
        }
    }

    @Test
    fun `an unreadable JAR does not stop renaming another installed plugin`() {
        for (name in listOf("Broken", "Fixture")) {
            publish(name, "1.0")
            console("pp install $name")
        }
        val broken = jars("Broken").keys.single()
        withUnreadable(broken) {
            withJarFormat("{plugin-name}") { LocalPluginCache.applyConfiguredNames() }
            assertTrue(broken.isFile)
            assertTrue(File(TestServer.installDirectory, "Fixture.jar").isFile)
        }
    }

    @Test
    fun `an unreadable renamed JAR is still tracked when the next scan succeeds`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val original = jars("Fixture").keys.single()
        val installed = records("Fixture").single()
        val renamed = File(original.parentFile, "renamed.jar")
        assertTrue(original.renameTo(renamed))
        withUnreadable(renamed) {
            startWithCache()
            LocalPluginCache.reloadCache()
            assertEquals(listOf(installed), records("Fixture"))
        }
        startWithCache()
        assertEquals(installed.sha256, records("Fixture").single().sha256)
    }

    @Test
    fun `an unreadable installed JAR prevents uninstall from removing just the staged copy`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val original = jars("Fixture").keys.single()
        publish("Fixture", "2.0", "1.0")
        console("pp update Fixture")
        val staged = File(TestServer.updateDirectory, original.name)
        withUnreadable(original) {
            val reply = text(console("pp uninstall Fixture"))
            assertTrue("permissions" in reply, reply)
            assertTrue(original.isFile && staged.isFile && records("Fixture").single().version == "2.0")
        }
    }

    @Test
    fun `an unreadable adapter JAR keeps its record and still allows finding another staged JAR`() {
        val file = File(PortalApplication.runtime.dataFolder, "adapter-plugins.json")
        val previous = file.readText()
        val broken = replacement("Broken")
        val staged = File(TestServer.updateDirectory, "Fixture.jar").apply { parentFile.mkdirs(); writeBytes(api.pluginJar("Fixture", "1.0")) }
        try {
            val saved = """[{"platformId":"broken","name":"Broken","version":"1.0","platform":"GITHUB","sha512":"","sha256":"${sha256(broken)}"}]"""
            file.writeText(saved)
            withUnreadable(broken) {
                AdapterPluginCache.load()
                TestServer.awaitWorkers()
                val record = AdapterPluginCache.single { it.platformId == "broken" }
                assertEquals(saved, file.readText())
                assertEquals(staged, record.copy(sha256 = sha256(staged)).findFile())
                assertNull(record.findFile())
            }
        } finally {
            TestServer.awaitWorkers()
            AdapterPluginCache.clear()
            file.writeText(previous)
        }
    }

    @Test
    fun `an unreadable staged JAR does not relink the version it replaces`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        publish("Fixture", "2.0", "1.0")
        console("pp update Fixture")
        val update = records("Fixture").single()
        val staged = jars("Fixture").entries.single { it.value == "2.0" }.key
        try {
            staged.setReadable(false, false)
            org.junit.jupiter.api.Assumptions.assumeFalse(staged.canRead())
            startWithCache()
            LocalPluginCache.reloadCache()
            assertEquals(update, records("Fixture").single())
        } finally {
            staged.setReadable(true)
        }
    }

    @Test
    fun `external uninstall verifies both files before removing either and keeps state on refusal`() {
        val manager = gg.flyte.pluginportal.common.managers.ExternalPluginManager
        val config = File(PortalApplication.runtime.dataFolder, "external-plugins.yml")
        val state = File(PortalApplication.runtime.dataFolder, "external-plugins-state.json")
        val savedConfig = config.readText()
        val savedState = state.readText()
        val installed = replacement("Example", "1.0")
        val staged = File(TestServer.updateDirectory, installed.name)
        try {
            config.writeText("plugins:\n  example:\n    source: github:Example/Example\n    asset: Example\n    file: ${installed.name}\n")
            assertTrue(manager.load().isEmpty())
            fun refused(reason: String) {
                val reply = manager.uninstall("example")
                assertFalse(reply.success, reply.message)
                assertTrue(installed.name in reply.message && reason in reply.message, reply.message)
                assertTrue(installed.isFile)
            }
            refused("Move")
            premium()
            replacement("Example", "2.0").copyTo(staged)
            val original = installed.readBytes()
            val update = staged.readBytes()
            fun artifact(file: File) = """{"artifactId":"example","version":"1","sha256":"${sha256(file)}","recordedAt":"now"}"""
            state.writeText("""{"plugins":{"example":{"installed":${artifact(installed)},"staged":${artifact(staged)}}}}""")
            assertTrue(manager.load().isEmpty())
            installed.writeText("replacement")
            refused("changed")
            val player = TestServer.server.addPlayer().apply { isOp = true }
            TestServer.server.dispatchCommand(player, "pp external uninstall example")
            val sent = java.util.concurrent.CountDownLatch(1)
            manager.executeAsync { sent.countDown() }
            assertTrue(sent.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val retry = TestServer.drain(player)
            assertTrue("Move" in text(retry) && "/pp external uninstall example" in retry.flatMap(TestServer::clicks), text(retry))
            assertTrue(staged.isFile)
            installed.writeBytes(original)
            staged.writeText("replacement")
            refused("changed")
            assertTrue(staged.isFile)
            staged.writeBytes(update)
            val result = manager.uninstall("example")
            assertTrue(result.success, result.message)
            assertFalse(installed.exists() || staged.exists())
            assertTrue(manager.managedHashes().isEmpty())
        } finally {
            config.writeText(savedConfig)
            state.writeText(savedState)
            manager.load()
        }
    }

    @Test
    fun `reload cannot replace an install that has not saved yet`() {
        val changing = java.util.concurrent.CountDownLatch(1)
        val save = java.util.concurrent.CountDownLatch(1)
        val install = java.util.concurrent.CompletableFuture.runAsync {
            gg.flyte.pluginportal.common.managers.PluginModificationManager.exclusive {
                LocalPluginCache.add(LocalPlugin("fixture", "fixture", "Fixture", "1.0", MarketplacePlatform.MODRINTH, "abc", "def", 1L))
                changing.countDown()
                check(save.await(10, java.util.concurrent.TimeUnit.SECONDS))
                LocalPluginCache.save()
            }
        }
        try {
            assertTrue(changing.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val player = TestServer.server.addPlayer().apply { isOp = true }
            TestServer.server.dispatchCommand(player, "pp reload")
            val messages = TestServer.drain(player)
            val reply = text(messages)
            assertTrue("[FAILURE]" in reply && "/pp reload" in messages.flatMap(TestServer::clicks), reply)
        } finally {
            save.countDown()
            install.join()
        }
        LocalPluginCache.reloadCache()
        assertEquals(1, records("Fixture").size)
    }

    @Test
    fun `an unreadable JAR is reported and kept while another replacement is linked`() {
        for (name in listOf("Fixture", "Other")) {
            publish(name, "1.0")
            console("pp install $name")
        }
        val installed = records("Fixture").single()
        val unreadable = jars("Fixture").keys.single()
        assertTrue(jars("Other").keys.single().delete())
        val replacement = replacement("Other")
        try {
            unreadable.setReadable(false, false)
            org.junit.jupiter.api.Assumptions.assumeFalse(unreadable.canRead())
            startWithCache()
            LocalPluginCache.reloadCache()
            assertEquals(installed.sha256, records("Fixture").single().sha256)
            assertEquals(sha256(replacement), records("Other").single().sha256)
            assertTrue(gg.flyte.pluginportal.common.logging.RecentFailures.lines().any { unreadable.name in it })
        } finally {
            unreadable.setReadable(true)
        }
    }

    @Test
    fun `an unreadable plugins folder keeps adapter records too`() {
        val adapters = gg.flyte.pluginportal.plugin.adapters.AdapterPluginCache
        val file = File(PortalApplication.runtime.dataFolder, "adapter-plugins.json")
        val previous = file.readText()
        val folder = TestServer.installDirectory
        org.junit.jupiter.api.Assumptions.assumeTrue(folder.toPath().fileSystem.supportedFileAttributeViews().contains("posix"))
        val permissions = java.nio.file.Files.getPosixFilePermissions(folder.toPath())
        try {
            file.writeText("""[{"platformId":"fixture","name":"Fixture","platform":"GITHUB","sha256":"abc"}]""")
            folder.setReadable(false, false)
            org.junit.jupiter.api.Assumptions.assumeTrue(folder.listFiles() == null)
            adapters.load()
            assertTrue(adapters.hasPlugin("fixture"))
        } finally {
            java.nio.file.Files.setPosixFilePermissions(folder.toPath(), permissions)
            TestServer.awaitWorkers()
            adapters.clear()
            file.writeText(previous)
        }
    }

    @Test
    fun `an unreadable plugins folder keeps the saved plugins in memory and on disk`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val installed = records("Fixture").single()
        val cache = File(PortalApplication.runtime.dataFolder, "plugins.json")
        val saved = cache.readText()
        LocalPluginCache.clear()
        val folder = TestServer.installDirectory
        org.junit.jupiter.api.Assumptions.assumeTrue(folder.toPath().fileSystem.supportedFileAttributeViews().contains("posix"))
        val permissions = java.nio.file.Files.getPosixFilePermissions(folder.toPath())
        try {
            folder.setReadable(false, false)
            org.junit.jupiter.api.Assumptions.assumeTrue(folder.listFiles() == null)
            startWithCache()
            assertEquals(listOf(installed), records("Fixture"))
            assertEquals(saved, cache.readText())
            assertTrue(gg.flyte.pluginportal.common.logging.RecentFailures.lines().any { folder.path in it })
            publish("Fixture", "2.0", "1.0")
            for (action in listOf("update", "uninstall")) {
                val reply = text(console("pp $action Fixture"))
                assertTrue("permissions" in reply && "/pp install" !in reply, reply)
                assertEquals(listOf(installed), records("Fixture"))
            }
        } finally {
            java.nio.file.Files.setPosixFilePermissions(folder.toPath(), permissions)
        }
    }

    @Test
    fun `install, update and uninstall keep exactly one JAR and one matching cache record`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val installed = records("Fixture").single()
        val (installedFile, installedVersion) = jars("Fixture").entries.single().toPair()
        assertEquals("1.0", installed.version)
        assertEquals("1.0", installedVersion)
        assertEquals(sha256(installedFile), installed.sha256)

        publish("Fixture", "2.0", "1.0")
        console("pp update Fixture")
        val updated = records("Fixture").single()
        assertEquals("2.0", updated.version)
        val updateJar = jars("Fixture").entries.single { it.value == "2.0" }.key
        assertEquals(TestServer.updateDirectory.canonicalFile, updateJar.parentFile.canonicalFile, "updates are staged for the next restart")
        assertEquals(sha256(updateJar), updated.sha256)

        console("pp uninstall Fixture")
        assertTrue(records("Fixture").isEmpty())
        assertEquals(emptyMap<File, String>(), jars("Fixture"))
    }

    @Test
    fun `install, update and uninstall each leave one line in the history`() {
        val history = File(gg.flyte.pluginportal.common.PluginPortalBase.plugin.dataFolder, "history.log")
        fun lines(action: String) = history.readLines().count { " $action Audited " in it }
        publish("Audited", "1.0")
        console("pp install Audited")
        publish("Audited", "2.0", "1.0")
        console("pp update Audited")
        console("pp uninstall Audited")
        assertEquals(listOf(1, 1, 1), listOf("INSTALL", "UPDATE", "DELETE").map(::lines), history.readText())
    }

    @Test
    fun `list offers an update only for the JAR the check was about`() {
        val updates = gg.flyte.pluginportal.common.managers.MarketplacePluginCache
        publish("Fixture", "1.0")
        console("pp install Fixture")
        publish("Fixture", "2.0", "1.0")
        updates.refreshUpdateCount()
        val offered = text(console("pp list"))
        assertTrue("version=1.0 latest=2.0 status=Update available" in offered, offered)

        console("pp update Fixture")
        val staged = text(console("pp list"))
        assertTrue("version=2.0 status=Up to date" in staged, staged)
        assertNull(updates.latestVersionFor(records("Fixture").single()), "the join notice and the dashboard read the same answer")

        // The restart: the server moves the staged JAR over the installed one, then Plugin Portal loads and checks again.
        val update = jars("Fixture").entries.single { it.value == "2.0" }.key
        java.nio.file.Files.move(update.toPath(), File(TestServer.installDirectory, update.name).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        startWithCache()
        updates.refreshUpdateCount()
        val restarted = text(console("pp list"))
        assertTrue("version=2.0 status=Up to date" in restarted, restarted)
    }

    private fun startWithCache() {
        // TestServer.reset removes the mock plugin JAR along with the fixtures.
        val jar = PortalApplication.runtime.jarFile
        if (!jar.exists()) java.util.jar.JarOutputStream(jar.outputStream()).close()
        LocalPluginCache.load()
    }

    private fun replacement(name: String, version: String = "2.0"): File {
        val file = File(TestServer.installDirectory, "$name-$version.jar")
        java.util.jar.JarOutputStream(file.outputStream()).use { jar ->
            jar.putNextEntry(java.util.jar.JarEntry("plugin.yml"))
            jar.write("name: $name\nversion: '$version'\nmain: fixture.Main\n".toByteArray())
        }
        return file
    }

    @Test
    fun `a deleted plugin is forgotten even with an unrelated untracked jar`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        assertTrue(jars("Fixture").keys.single().delete())
        val unrelated = replacement("Other")
        startWithCache()
        LocalPluginCache.reloadCache()
        assertTrue(records("Fixture").isEmpty())
        assertTrue(unrelated.exists())
    }

    @Test
    fun `an old cache learns the descriptor and recovers a later replacement offline`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val installed = records("Fixture").single()
        assertEquals("Fixture", installed.descriptorIdentity)
        LocalPluginCache.remove(installed)
        LocalPluginCache.add(installed.copy(descriptorIdentity = null, name = "Catalog title"))
        LocalPluginCache.save()
        startWithCache()
        assertEquals("Fixture", records("Catalog title").single().descriptorIdentity)
        assertTrue(jars("Fixture").keys.single().delete())
        val hash = sha256(replacement("Fixture"))
        api.requests.clear()
        startWithCache()
        LocalPluginCache.reloadCache()
        val linked = records("Catalog title").single()
        assertEquals("2.0", linked.version)
        assertEquals(hash, linked.sha256)
        assertNull(linked.versionId)
        assertTrue(api.requests.isEmpty(), api.requests.toString())
    }

    @Test
    fun `an old entry follows a JAR swapped by hand, and two copies hold updates until one is removed`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val installed = records("Fixture").single()
        // Saved before plugin IDs were recorded, then the JAR was swapped by hand.
        LocalPluginCache.remove(installed)
        LocalPluginCache.add(installed.copy(descriptorIdentity = null))
        LocalPluginCache.save()
        assertTrue(jars("Fixture").keys.single().delete())
        val swapped = replacement("Fixture")
        startWithCache()
        assertEquals(sha256(swapped), records("Fixture").single().sha256)
        assertFalse(records("Fixture").single().manualUpdateUnresolved)

        assertTrue(swapped.delete())
        val first = replacement("Fixture", "3.0")
        val second = replacement("Fixture", "4.0")
        startWithCache()
        assertTrue(records("Fixture").single().manualUpdateUnresolved)
        premium()
        api.requests.clear()
        val refusal = text(console("pp update Fixture"))
        assertTrue(first.name in refusal && second.name in refusal, refusal)
        console("pp updateAll")
        console("pp list --outdated")
        assertFalse(api.requests.any { it.startsWith("/v4/updates") || it.startsWith("/v4/resolve") }, api.requests.toString())

        assertTrue(second.delete())
        startWithCache()
        LocalPluginCache.reloadCache()
        assertEquals(sha256(first), records("Fixture").single().sha256)
        assertFalse(records("Fixture").single().manualUpdateUnresolved)
        assertTrue(first.isFile)
    }

    @Test
    fun `a copy left beside the tracked JAR holds updates and uninstall until one is removed`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val tracked = jars("Fixture").keys.single()
        val copy = replacement("Fixture")
        startWithCache()
        assertTrue(records("Fixture").single().manualUpdateUnresolved)
        val refusal = text(console("pp uninstall Fixture"))
        assertTrue(tracked.name in refusal && copy.name in refusal, refusal)
        assertTrue(tracked.isFile && copy.isFile)

        assertTrue(copy.delete())
        startWithCache()
        assertFalse(records("Fixture").single().manualUpdateUnresolved)
        assertEquals(sha256(tracked), records("Fixture").single().sha256)
    }

    @Test
    fun `two tracked records with one plugin's JARs both hold`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val installed = records("Fixture").single()
        val copy = replacement("Fixture")
        LocalPluginCache.add(installed.copy(entryId = "second", platformId = "second", sha256 = sha256(copy), fileName = null))
        LocalPluginCache.save()
        startWithCache()
        assertEquals(listOf(true, true), records("Fixture").map { it.manualUpdateUnresolved })
    }

    @Test
    fun `recognizeAll leaves the JAR a staged update replaces to its plugin`() {
        premium()
        publish("Fixture", "1.0")
        console("pp install Fixture")
        publish("Fixture", "2.0", "1.0")
        console("pp update Fixture")
        console("pp recognizeAll")
        assertEquals(listOf("2.0"), records("Fixture").map { it.version })
        assertTrue("Fixture" !in text(console("pp list --untracked")))
    }

    private fun withJarFormat(format: String, block: () -> Unit) {
        val runtime = PortalApplication.runtime
        val previous = runtime.config.get("JarNames")
        try {
            runtime.config.set("JarNames.Format", format)
            runtime.saveConfig()
            Config.reload()
            block()
        } finally {
            runtime.config.set("JarNames", previous)
            runtime.saveConfig()
            Config.reload()
        }
    }

    @Test
    fun `versioned names change only after the staged JAR is applied`() = withJarFormat("{plugin-name}-{version}") {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val installed = jars("Fixture").keys.single()
        assertEquals("Fixture-1.0.jar", installed.name)
        publish("Fixture", "2.0", "1.0")
        console("pp update Fixture")
        val staged = File(TestServer.updateDirectory, installed.name)
        assertEquals("2.0", jars("Fixture")[staged])
        startWithCache()
        // What PortalApplication.stop does once plugin tasks have stopped. Spigot matches the staged JAR by name.
        LocalPluginCache.applyConfiguredNames()
        assertTrue(staged.isFile && installed.isFile, "a JAR whose update is still staged keeps its name")
        staged.copyTo(installed, overwrite = true)
        staged.delete()
        LocalPluginCache.load()
        assertTrue(installed.isFile, "a running plugin reopens its JAR by path, so nothing is renamed while it runs")
        LocalPluginCache.applyConfiguredNames()
        assertEquals("Fixture-2.0.jar", jars("Fixture").keys.single().name)
        assertEquals(records("Fixture").single().sha256, sha256(jars("Fixture").keys.single()))
        LocalPluginCache.reloadCache()
        assertEquals("Fixture-2.0.jar", records("Fixture").single().fileName)
    }

    @Test
    fun `a JAR keeps its name while a file with that name is staged, even with the same bytes`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val installed = jars("Fixture").keys.single()
        val staged = installed.copyTo(File(TestServer.updateDirectory, installed.name))
        withJarFormat("{plugin-name}") {
            LocalPluginCache.applyConfiguredNames()
            assertTrue(installed.isFile && staged.isFile, "the update folder replaces the JAR by its name")
            assertTrue(staged.delete())
            PortalApplication.runtime.config.set("JarNames.RenameExisting", false)
            PortalApplication.runtime.saveConfig()
            Config.reload()
            LocalPluginCache.applyConfiguredNames()
            assertEquals(installed.name, jars("Fixture").keys.single().name, "RenameExisting: false keeps every name")
            PortalApplication.runtime.config.set("JarNames.RenameExisting", true)
            PortalApplication.runtime.saveConfig()
            Config.reload()
            LocalPluginCache.applyConfiguredNames()
            assertEquals("Fixture.jar", jars("Fixture").keys.single().name)
        }
    }

    @Test
    fun `an install never takes the file name an external plugin is configured with`() {
        val external = File(PortalApplication.runtime.dataFolder, "external-plugins.yml")
        val previous = external.takeIf(File::isFile)?.readText()
        try {
            external.writeText("plugins:\n  fixture:\n    source: github:Example/Fixture\n    asset: Fixture\n    file: Fixture.jar\n")
            assertTrue(gg.flyte.pluginportal.common.managers.ExternalPluginManager.reload().isEmpty())
            publish("Fixture", "1.0")
            withJarFormat("{plugin-name}") {
                val refusal = text(console("pp install Fixture"))
                assertTrue("Fixture.jar" in refusal, refusal)
                assertTrue(records("Fixture").isEmpty())
                assertEquals(emptyMap<File, String>(), jars("Fixture"))
            }
        } finally {
            if (previous == null) external.delete() else external.writeText(previous)
            gg.flyte.pluginportal.common.managers.ExternalPluginManager.reload()
        }
    }

    @Test
    fun `only JARs Plugin Portal named take the configured name`() {
        premium()
        publish("Fixture", "1.0")
        publish("Renamed", "1.0")
        publish("Found", "1.0")
        listOf("Fixture", "Renamed", "Found").forEach { console("pp install $it") }
        // A 3.x entry has no recorded name, but its file has the name 3.x gave every install.
        val legacy = records("Fixture").single()
        LocalPluginCache.remove(legacy)
        LocalPluginCache.add(legacy.copy(fileName = null))
        assertTrue(jars("Renamed").keys.single().renameTo(File(TestServer.installDirectory, "Renamed-admin.jar")))
        // Tracked by hand: recognizeAll takes over the admin's name.
        LocalPluginCache.removeIf { it.name == "Found" }
        LocalPluginCache.save()
        assertTrue(jars("Found").keys.single().renameTo(File(TestServer.installDirectory, "Found-admin.jar")))
        withJarFormat("{plugin-name}-{version}") {
            startWithCache()
            console("pp recognizeAll")
            assertEquals("Found-admin.jar", jars("Found").keys.single().name, "a running plugin keeps its file until the stop")
            LocalPluginCache.applyConfiguredNames()
            assertEquals("Fixture-1.0.jar", jars("Fixture").keys.single().name)
            assertEquals("Found-1.0.jar", jars("Found").keys.single().name)
            assertEquals("Renamed-admin.jar", jars("Renamed").keys.single().name, "a file the admin renamed keeps its name")
            assertNull(records("Renamed").single().fileName)
        }
    }

    @Test
    fun `an update is staged under the installed JAR's file name, so Spigot's update folder applies it`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val installed = jars("Fixture").keys.single()
        val renamed = File(installed.parentFile, "Fixture-custom.jar")
        assertTrue(installed.renameTo(renamed))

        publish("Fixture", "2.0", "1.0")
        console("pp update Fixture")
        val staged = jars("Fixture").entries.single { it.value == "2.0" }.key
        assertEquals(File(TestServer.updateDirectory, renamed.name).canonicalFile, staged.canonicalFile)
        assertEquals(sha256(staged), records("Fixture").single().sha256)
    }

    @Test
    fun `installing a different plugin with the same name never replaces the other plugin's JAR`() {
        fun action(id: String) = com.google.gson.JsonObject().apply { addProperty("platform", "MODRINTH"); addProperty("id", id) }
        catalog("Same", version("Same", "1.0"), id = "same-a")
        catalog("Same", version("Same", "2.0"), id = "same-b")
        assertTrue(gg.flyte.pluginportal.common.types.SocketActions().install.run(action("same-a")).success)
        val first = jars("Same").keys.single()
        val firstSha = sha256(first)

        val refused = gg.flyte.pluginportal.common.types.SocketActions().install.run(action("same-b"))
        assertFalse(refused.success, refused.message)
        assertEquals(firstSha, sha256(first))
        assertEquals(listOf("same-a"), records("Same").map { it.platformId })
    }

    @Test
    fun `updateAll skips blacklisted, UpdateAll Exclude and Plugin Portal itself`() {
        for (name in listOf("Wanted", "Blacklisted", "Configured")) {
            publish(name, "1.0")
            console("pp install $name")
        }
        console("pp blacklist Blacklisted")
        assertTrue(records("Blacklisted").single().excludedFromUpdates)
        PortalApplication.runtime.config.set("UpdateAll.Exclude", listOf("configured"))
        PortalApplication.runtime.saveConfig()
        for (name in listOf("Wanted", "Blacklisted", "Configured")) publish(name, "1.1", "1.0")
        // Plugin Portal is in the catalog with a newer build; only /pp upgrade may replace it.
        TestServer.fixtures += Plugin("pluginportal", "PluginPortal", 0, Platforms(ModrinthPlatformEntry(
            "68813756d1528bfc8a6782f6", MarketplacePlatform.MODRINTH, "5qkQnnWO", "Flyte", null, null, 0, null,
            listOf(version("PluginPortal", "999.0")), 0, Date(0)), null, null, null), Date(0), Date(0))
        premium()
        api.requests.clear()

        val reply = text(console("pp updateAll"))

        assertEquals(listOf("/files/Wanted/1.1.jar"), downloads())
        assertEquals("1.1", records("Wanted").single().version)
        assertEquals("1.0", records("Blacklisted").single().version)
        assertEquals("1.0", records("Configured").single().version)
        assertEquals(PortalApplication.runtime.description.version, records("PluginPortal").single().version)
        assertEquals(emptyMap<File, String>(), jars("PluginPortal"))
        // Plugin Portal is neither checked nor counted, and with no upgrade waiting it is not mentioned.
        assertTrue("Checking 3 plugins" in reply && "1 updated, 0 failed, 2 skipped" in reply, reply)
        assertFalse("PluginPortal" in reply || "Plugin Portal" in reply || "upgrade" in reply, reply)

        // With an upgrade waiting, one line names it and /pp upgrade.
        gg.flyte.pluginportal.common.PluginPortalBase.updateIsAvailable = true
        gg.flyte.pluginportal.common.PluginPortalBase.latestVersion = "999.0"
        try {
            val waiting = text(console("pp updateAll"))
            assertEquals(1, Regex("Plugin Portal ").findAll(waiting).count(), waiting)
            assertEquals(1, Regex("/pp upgrade").findAll(waiting).count(), waiting)
            assertTrue("999.0" in waiting, waiting)
        } finally {
            gg.flyte.pluginportal.common.PluginPortalBase.updateIsAvailable = false
            gg.flyte.pluginportal.common.PluginPortalBase.latestVersion = null
        }
    }

    @Test
    fun `updateAll installs only what the API marks same-major and reports the rest`() {
        for (name in listOf("Minor", "Major")) {
            publish(name, "1.0")
            console("pp install $name")
        }
        publish("Minor", "1.2", "1.0")
        publish("Major", "2.0", "1.0")
        premium()
        api.requests.clear()

        val reply = text(console("pp updateAll"))

        assertTrue(api.requests.contains("/v4/updates"), api.requests.toString())
        assertEquals(1, api.requests.count { it == "/v4/updates" }, "one request for every plugin: ${api.requests}")
        assertEquals(listOf("/files/Minor/1.2.jar"), downloads())
        assertEquals("1.2", records("Minor").single().version)
        assertEquals("1.0", records("Major").single().version)
        assertTrue("Major" in reply && "2.0" in reply && "a new major version" in reply && "/pp update" in reply, reply)

        // An explicit update of one plugin crosses the major version.
        console("pp update Major")
        assertEquals("2.0", records("Major").single().version)
    }

    @Test
    fun `an install records the v4 project and version and a hash mismatch installs nothing`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val installed = records("Fixture").single()
        assertEquals("prj_fixture", installed.projectId)
        assertEquals("ver_1.0", installed.versionId)
        assertEquals("prj_fixture", installed.ref)

        publish("Fixture", "1.1", "1.0")
        api.tamperDownloads = true
        val refused = text(console("pp update Fixture"))
        assertTrue("checksum does not match" in refused, refused)
        assertEquals("1.0", records("Fixture").single().version)
        assertEquals(listOf("1.0"), jars("Fixture").values.toList(), "nothing is staged")
    }

    /** One project on Modrinth and Hangar; [versions] maps each marketplace to its version numbers, newest first. */
    private fun twoMarketplaces(name: String, modrinth: List<String>, hangar: List<String>): Plugin {
        fun versions(numbers: List<String>) = numbers.mapIndexed { index, number -> version(name, number, released = 2_000_000_000_000 - index) }
        val id = name.lowercase()
        TestServer.fixtures.removeIf { it.name == name }
        return Plugin(id, name, 0, Platforms(
            ModrinthPlatformEntry("m-$id", MarketplacePlatform.MODRINTH, id, "fixture", null, null, 0, null, versions(modrinth), 0, Date(0)),
            null,
            HangarPlatformEntry("h-$id", MarketplacePlatform.HANGAR, "H$id", "fixture", null, null, 0, null, versions(hangar), 0),
            null,
        ), Date(0), Date(0)).also { TestServer.fixtures += it }
    }

    @Test
    fun `an update stays on the tracked marketplace when it has the same version, and never uses a turned-off one`() {
        twoMarketplaces("Twin", modrinth = listOf("1.0"), hangar = listOf("1.0"))
        console("pp install Twin --from hangar")
        assertEquals(MarketplacePlatform.HANGAR, records("Twin").single().platform)

        twoMarketplaces("Twin", modrinth = listOf("1.1", "1.0"), hangar = listOf("1.1", "1.0"))
        premium()
        console("pp updateAll")
        val sent = api.lastUpdates!!.getAsJsonArray("plugins").map { it.asJsonObject }.single { it.get("ref").asString == "prj_twin" }
        assertEquals("hangar", sent.get("prefer").asString)
        assertEquals("1.1", records("Twin").single().version)
        assertEquals(MarketplacePlatform.HANGAR, records("Twin").single().platform, "same version on both: the tracked marketplace wins")

        // Hangar turned off: the API is told, and the update comes from Modrinth.
        twoMarketplaces("Twin", modrinth = listOf("1.2", "1.1", "1.0"), hangar = listOf("1.2", "1.1", "1.0"))
        PortalApplication.runtime.config.set("DownloadPlatforms.Disabled", listOf("HANGAR"))
        try {
            api.requests.clear()
            console("pp update Twin")
            assertEquals(MarketplacePlatform.MODRINTH, records("Twin").single().platform)
            assertEquals("1.2", records("Twin").single().version)
        } finally {
            PortalApplication.runtime.config.set("DownloadPlatforms.Disabled", emptyList<String>())
        }
    }

    @Test
    fun `recognize tracks the listing the file belongs to, never a turned-off one when another has it`() {
        // 1.1 is only on Hangar; 1.0 is on both. Modrinth is listed first, as the old most-downloaded pick chose.
        twoMarketplaces("Twin", modrinth = listOf("1.0"), hangar = listOf("1.1", "1.0"))
        premium()
        console("pp install Twin --from hangar")
        fun recognizeByHand(): LocalPlugin {
            LocalPluginCache.removeIf { it.name == "Twin" }
            LocalPluginCache.save()
            console("pp recognizeAll")
            return records("Twin").single()
        }
        val hangarOnly = recognizeByHand()
        assertEquals(MarketplacePlatform.HANGAR to "Htwin", hangarOnly.platform to hangarOnly.platformId)
        assertEquals("1.1", hangarOnly.version)

        // The same file on both listings: Modrinth by the usual order, Hangar when Modrinth is turned off.
        console("pp uninstall Twin")
        LocalPluginCache.removeIf { it.name == "Twin" }
        jars("Twin").keys.forEach { it.delete() }
        twoMarketplaces("Twin", modrinth = listOf("1.0"), hangar = listOf("1.0"))
        console("pp install Twin --from hangar")
        assertEquals(MarketplacePlatform.MODRINTH, recognizeByHand().platform)
        PortalApplication.runtime.config.set("DownloadPlatforms.Disabled", listOf("MODRINTH"))
        try {
            assertEquals(MarketplacePlatform.HANGAR, recognizeByHand().platform)
            assertEquals(listOf("modrinth"), api.lastIdentify!!.getAsJsonArray("exclude").map { it.asString })
        } finally {
            PortalApplication.runtime.config.set("DownloadPlatforms.Disabled", emptyList<String>())
        }
    }

    @Test
    fun `updates send each plugin's saved channel`() {
        catalog("Beta", version("Beta", "2.0-beta", channel = "beta"), version("Beta", "1.0", released = 1))
        console("pp install Beta --channel beta")
        catalog("Stable", version("Stable", "1.0"))
        console("pp install Stable")
        premium()
        console("pp updateAll")
        val sent = api.lastUpdates!!.getAsJsonArray("plugins").map { it.asJsonObject }.associateBy { it.get("ref").asString }
        assertEquals("beta", sent.getValue("prj_beta").get("channel").asString)
        assertEquals("stable", sent.getValue("prj_stable").get("channel").asString)
    }

    private val pluginsJson get() = File(PortalApplication.runtime.dataFolder, "plugins.json")

    /** The channel in plugins.json, which is all 3.x knows of a plugin's channel after a downgrade. */
    private fun savedChannel(name: String): String? = com.google.gson.JsonParser.parseString(pluginsJson.readText()).asJsonArray
        .map { it.asJsonObject }.single { it.get("name").asString == name }.get("preferredChannel")?.asString

    /** The version 3.8.7 updates to: with no saved channel it takes the newest build of any channel. */
    private fun updateOn3x(name: String, versions: List<gg.flyte.pluginportal.common.types.Version>): String {
        val channel = savedChannel(name)
        return versions.filter { channel == null || it.releaseChannel.equals(channel, ignoreCase = true) }.maxBy { it.releasedAt }.versionNumber
    }

    @Test
    fun `a stable install keeps 3_x on stable builds after a downgrade, and a chosen prerelease channel stays`() {
        val builds = listOf(version("Via", "5.13.1-SNAPSHOT", channel = "beta", released = 2_000_000_000_000), version("Via", "5.13.0"))
        catalog("Via", *builds.toTypedArray())
        console("pp install Via")
        assertEquals("5.13.0", records("Via").single().version)
        assertEquals("5.13.0", updateOn3x("Via", builds))
        // 4.0 still reads it as stable: the snapshot is not an update.
        assertTrue("already up to date" in text(console("pp update Via")))
        assertEquals("5.13.0", records("Via").single().version)

        val pinned = listOf(version("Pinned", "2.0", released = 2_000_000_000_000), version("Pinned", "1.0"))
        catalog("Pinned", *pinned.toTypedArray())
        console("pp install Pinned --version 1.0")
        assertEquals("release", savedChannel("Pinned"), "3.x has no channel named stable")

        val betas = listOf(version("Beta", "2.0-beta", channel = "beta", released = 2_000_000_000_000), version("Beta", "1.0"))
        catalog("Beta", *betas.toTypedArray())
        console("pp install Beta --channel beta")
        assertEquals("2.0-beta", records("Beta").single().version)
        assertEquals("2.0-beta", updateOn3x("Beta", betas))
    }

    @Test
    fun `a start gives a record an earlier 4_0 beta saved without a channel the stable one, and leaves 3_x records alone`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        val old = replacement("Old", "1.0")
        // As 4.0.0-beta.2 saved a default install, beside a record from a 3.x release that had no channels yet.
        val saved = com.google.gson.JsonParser.parseString(pluginsJson.readText()).asJsonArray
        saved.map { it.asJsonObject }.single { it.get("name").asString == "Fixture" }.remove("preferredChannel")
        saved.add(com.google.gson.JsonObject().apply {
            addProperty("platformId", "old"); addProperty("name", "Old"); addProperty("version", "1.0"); addProperty("platform", "MODRINTH")
            addProperty("sha256", sha256(old)); addProperty("sha512", "b"); addProperty("installedAt", 1)
        })
        pluginsJson.writeText(saved.toString())

        startWithCache()

        assertEquals("release", savedChannel("Fixture"))
        assertNull(savedChannel("Old"))
    }

    @Test
    fun `a dashboard install also replaces a missing tracked JAR`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        assertTrue(jars("Fixture").keys.single().delete())
        val action = com.google.gson.JsonObject().apply { addProperty("platform", "MODRINTH"); addProperty("id", "fixture") }
        val reinstalled = gg.flyte.pluginportal.common.types.SocketActions().install.run(action)
        assertTrue(reinstalled.success, reinstalled.message)
        assertEquals(sha256(jars("Fixture").keys.single()), records("Fixture").single().sha256)
    }

    @Test
    fun `a dashboard install of a project tracked from another marketplace by 3_x is refused`() {
        twoMarketplaces("Legacy3", modrinth = listOf("1.0"), hangar = listOf("1.0"))
        // What 3.x wrote: no project ID, tracked on Hangar.
        LocalPluginCache.add(LocalPlugin("legacy:hangar:Hlegacy3", "Hlegacy3", "Legacy3", "1.0", MarketplacePlatform.HANGAR,
            sha256(replacement("Legacy3", "1.0")), "b", 0))
        val action = com.google.gson.JsonObject().apply { addProperty("platform", "MODRINTH"); addProperty("id", "legacy3") }

        val refused = gg.flyte.pluginportal.common.types.SocketActions().install.run(action)

        assertFalse(refused.success, refused.message)
        assertTrue("already installed" in refused.message!!, refused.message)
        assertEquals(emptyList<String>(), downloads())
    }

    @Test
    fun `an install keeps a 3_x readable entry ID and names a missing dependency's exact project`() {
        catalog("Multiverse-Core", version("Multiverse-Core", "5.0"))
        catalog("Multiverse-Portals", version("Multiverse-Portals", "5.0"))
        val reply = text(console("pp install Multiverse-Portals"))
        val installed = records("Multiverse-Portals").single()
        assertEquals("legacy:modrinth:multiverse-portals", installed.entryId)
        assertEquals("prj_multiverse-portals", installed.projectId)
        assertTrue("/pp install prj_multiverse-core --byId" in reply, reply)
    }

    @Test
    fun `every install command offered after a refusal pastes into the real parser and installs`() {
        // Its only stable build is for another Minecraft version; the beta fits this server.
        catalog("BetaOnly", version("BetaOnly", "1.1-beta", channel = "beta"), version("BetaOnly", "1.0", minecraft = listOf("1.8.8"), released = 1))
        catalog("OldMinecraft", version("OldMinecraft", "1.0", minecraft = listOf("1.8.8")))

        // The API's override becomes the plugin's flag: --channel beta stays, --force is --ignoreMinecraftVersion.
        for ((name, flags) in listOf("BetaOnly" to " --channel release", "OldMinecraft" to "")) {
            val refusal = console("pp install $name$flags")
            assertTrue(records(name).isEmpty(), "$name installed without the opt-in")
            // The console prints the command as text; that is what an admin copies.
            val offered = Regex("/pp install [^\\n]+").findAll(text(refusal)).single().value.trim()
            val installed = text(console(offered.removePrefix("/")))
            assertEquals(1, records(name).size, "$offered did not install $name: ${text(refusal)}")
            if (name == "OldMinecraft") assertTrue("--version" !in offered && "--ignoreMinecraftVersion" in offered && "[WARNING]" in installed, "$offered\n$installed")
            if (name == "BetaOnly") assertTrue("--channel beta" in offered, offered)
            assertEquals(1, jars(name).size, offered)
        }
    }

    @Test
    fun `a refusal from one marketplace leads with the stable reason and offers the marketplace that fits, without prereleases`() {
        TestServer.fixtures.removeIf { it.name == "Split" }
        TestServer.fixtures += Plugin("split", "Split", 0, Platforms(
            ModrinthPlatformEntry("m-split", MarketplacePlatform.MODRINTH, "split", "fixture", null, null, 0, null, listOf(
                version("Split", "2.1-beta", channel = "beta", released = 2_000_000_000_000),
                version("Split", "2.0", types = listOf(otherType()), released = 1_900_000_000_000),
            ), 0, Date(0)),
            null,
            HangarPlatformEntry("h-split", MarketplacePlatform.HANGAR, "Hsplit", "fixture", null, null, 0, null, listOf(version("Split", "1.9")), 0),
            null,
        ), Date(0), Date(0))

        val refusal = text(console("pp install Split --from modrinth"))
        assertTrue(records("Split").isEmpty(), refusal)
        val lines = refusal.lines().map(String::trim)
        val stable = lines.indexOfFirst { it.startsWith("2.0: built for ${otherType().name.lowercase()}") }
        val elsewhere = lines.indexOfFirst { it.startsWith("Hangar has 1.9 for this server.") }
        assertTrue(stable > 0 && elsewhere > stable, refusal)
        // The other marketplace is the next step, so the beta's reason is left out.
        assertTrue(lines.none { it.startsWith("2.1-beta") }, refusal)
        // The other marketplace fits as asked, so it is the only command offered, and it installs from there.
        val offered = Regex("/pp install [^\\n]+").findAll(refusal).single().value.trim()
        assertEquals("/pp install Hsplit --from hangar --byId", offered)
        console(offered.removePrefix("/"))
        assertEquals(MarketplacePlatform.HANGAR to "1.9", records("Split").single().let { it.platform to it.version })
    }

    @Test
    fun `a build for another server type installs only with --ignoreServerType, which the API has no override hint for`() {
        catalog("OtherType", version("OtherType", "1.0", types = listOf(otherType())))
        val refusal = text(console("pp install OtherType"))
        assertTrue(records("OtherType").isEmpty(), refusal)
        assertTrue("built for ${otherType().name.lowercase()}" in refusal, refusal)
        assertFalse("/pp install" in refusal, "no override to offer: $refusal")

        console("pp install OtherType --ignoreServerType")
        assertEquals(1, records("OtherType").size)
    }

    @Test
    fun `update skips the Minecraft check only when asked`() {
        publish("Legacy", "1.0")
        console("pp install Legacy")
        TestServer.fixtures.removeIf { it.name == "Legacy" }
        catalog("Legacy", version("Legacy", "2.0", minecraft = listOf("1.8.8"), released = 2_000_000_000_000), version("Legacy", "1.0", released = 1))

        // A plain update keeps the check: 2.0 lists only 1.8.8, so 1.0 stays.
        val plain = text(console("pp update Legacy"))
        assertEquals("1.0", records("Legacy").single().version, plain)

        assertTrue("not listed for Minecraft" in plain && "--ignoreMinecraftVersion" in plain, plain)

        val updated = text(console("pp update Legacy --ignoreMinecraftVersion"))
        assertEquals("2.0", records("Legacy").single().version, updated)
        assertTrue("[WARNING]" in updated, updated)
    }

    @Test
    fun `update takes a build for another server type only with --ignoreServerType`() {
        publish("Crossover", "1.0")
        console("pp install Crossover")
        TestServer.fixtures.removeIf { it.name == "Crossover" }
        // The marketplace now lists only a build for another server type.
        catalog("Crossover", version("Crossover", "2.0", types = listOf(otherType()), released = 2_000_000_000_000))

        val refusal = text(console("pp update Crossover --refresh"))
        assertEquals("1.0", records("Crossover").single().version, refusal)
        assertTrue("built for" in refusal, refusal)

        val updated = text(console("pp update Crossover --ignoreServerType"))
        assertEquals("2.0", records("Crossover").single().version, updated)
        assertTrue("2.0" in jars("Crossover").values, updated)
    }

    @Test
    fun `a remote update takes a build for another server type only when the operation allows it`() {
        publish("Crossremote", "1.0")
        console("pp install Crossremote")
        TestServer.fixtures.removeIf { it.name == "Crossremote" }
        catalog("Crossremote", version("Crossremote", "2.0", types = listOf(otherType()), released = 2_000_000_000_000))
        // The node runs what the relay delivers: the action from /pp update --servers.
        fun action(ignoreServerType: Boolean) = com.google.gson.JsonObject().apply {
            addProperty("platform", "MODRINTH"); addProperty("id", "crossremote")
            if (ignoreServerType) addProperty("ignoreServerType", true)
        }
        // Nothing newer fits, so the plugin is up to date; the message names the build the API skipped.
        val refused = gg.flyte.pluginportal.common.types.SocketActions().update.run(action(false))
        assertTrue(refused.success && !refused.needsRestart, refused.message)
        assertTrue("up to date" in refused.message!! && "built for" in refused.message!!, refused.message)
        assertEquals("1.0", records("Crossremote").single().version)

        val updated = gg.flyte.pluginportal.common.types.SocketActions().update.run(action(true))
        assertTrue(updated.success, updated.message)
        assertEquals("2.0", records("Crossremote").single().version)
    }

    @Test
    fun `a search that got no answer says so, asks once, and a real empty result still names the plugin`() {
        publish("Fixture", "1.0")
        api.searchDown = true
        for (command in listOf("pp search Fixture", "pp install Fixture", "pp view Fixture", "pp install nolisting --from modrinth --byId")) {
            api.requests.clear()
            val reply = text(console(command))
            assertTrue("could not reach the catalog" in reply && "HTTP 503" in reply, "$command: $reply")
            assertFalse("No plugin" in reply, "$command: $reply")
            assertEquals(1, api.requests.count { it == "/v4/search" }, "$command searched again after a failed search")
        }
        val action = com.google.gson.JsonObject().apply { addProperty("platform", "MODRINTH"); addProperty("id", "nolisting") }
        val dashboard = gg.flyte.pluginportal.common.types.SocketActions().install.run(action)
        assertTrue("could not reach the catalog" in dashboard.message!!, dashboard.message)
        assertTrue(records("Fixture").isEmpty())

        api.searchDown = false
        assertTrue("No plugin matches \"Zyxwvut\"" in text(console("pp search Zyxwvut")))
        assertTrue("No plugin matches \"Zyxwvut\"" in text(console("pp install Zyxwvut")))
        assertTrue("No plugin found" in text(console("pp install nolisting --from modrinth --byId")))
    }

    @Test
    fun `with the API down, entitlement fails closed and locked commands download nothing`() {
        publish("Fixture", "1.0")
        console("pp install Fixture")
        publish("Fixture", "2.0", "1.0")
        Config.setApiKey("pp_fixture_premium")
        api.validKey = "pp_fixture_premium"
        val closedPort = ServerSocket(0).use { it.localPort }
        System.setProperty("pluginportal.apiUrl", "http://127.0.0.1:$closedPort")
        val logs = mutableListOf<String>()
        val capture = object : Handler() {
            override fun publish(record: LogRecord) { logs += record.message }
            override fun flush() {}
            override fun close() {}
        }
        TestServer.plugin.logger.addHandler(capture)
        try {
            assertFalse(PortalApplication.refreshEntitlement())
            val info = text(console("pp info"))
            assertTrue(info.contains("not verified"), info)
            api.requests.clear()

            console("pp updateAll")
            assertEquals(emptyList<String>(), downloads(), "the catalog still serves JARs; a locked command must not fetch them")
            assertEquals("1.0", records("Fixture").single().version)

            console("pp search Fixture")
            val search = logs.filter { it.startsWith("Plugin search") }
            assertTrue(search.isNotEmpty(), logs.toString())
            search.forEach {
                assertTrue(it.contains("connect") && it.contains("127.0.0.1"), it)
                assertFalse(it.contains("unexpected response"), it)
            }
        } finally {
            TestServer.plugin.logger.removeHandler(capture)
        }
        assertNull(logs.firstOrNull { "pp_fixture_premium" in it }, "a log line contains the key")
    }
}
