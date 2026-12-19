package gg.flyte.pluginportal.common.runtime

import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.SPONGE_DESCRIPTOR
import gg.flyte.pluginportal.common.util.bukkitServerTypePreference
import gg.flyte.pluginportal.common.util.getPluginDescriptors
import gg.flyte.pluginportal.common.util.requireCompatibleJar
import gg.flyte.pluginportal.common.util.requiredDependencies
import java.io.File
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Sponge plugins: their descriptor, which servers accept them, their dependencies, and staged replacements. */
class SpongeArtifactTest {
    private val root = Files.createTempDirectory("pp-sponge").toFile()
    private val sponge = listOf(ServerType.SPONGE)

    private fun spongeJar(file: File, id: String, version: String = "1.0", dependencies: String = "[]") = file.apply {
        parentFile.mkdirs()
        JarOutputStream(outputStream()).use { jar ->
            jar.putNextEntry(JarEntry(SPONGE_DESCRIPTOR))
            jar.write("""{"loader":{"name":"java_plain","version":"1.0"},"license":"MIT","plugins":[
                {"id":"$id","version":"$version","entrypoint":"a.Main","dependencies":$dependencies},
                {"id":"$id-extra","version":"$version","entrypoint":"a.Extra"}]}""".toByteArray())
        }
    }

    private fun bukkitJar(file: File) = file.apply {
        parentFile.mkdirs()
        JarOutputStream(outputStream()).use { jar ->
            jar.putNextEntry(JarEntry("plugin.yml")); jar.write("name: Bukkity\nversion: 1\nmain: a.B\n".toByteArray())
        }
    }

    @Test fun `a Sponge descriptor reads as its first plugin`() {
        val descriptor = spongeJar(File(root, "a.jar"), "localeapi", "7.1.0").getPluginDescriptors()[SPONGE_DESCRIPTOR]!!
        assertEquals("localeapi", descriptor["id"])
        assertEquals("7.1.0", descriptor["version"])
    }

    @Test fun `Sponge takes only Sponge plugins, and Bukkit-family servers never take one`() {
        spongeJar(File(root, "s.jar"), "chunky").requireCompatibleJar(sponge)
        assertFailsWith<IllegalArgumentException> { bukkitJar(File(root, "b.jar")).requireCompatibleJar(sponge) }
        assertFailsWith<IllegalArgumentException> { spongeJar(File(root, "s2.jar"), "chunky").requireCompatibleJar(bukkitServerTypePreference(ServerType.PAPER)) }
    }

    @Test fun `required Sponge dependencies leave out Sponge itself and optional ones`() {
        val jar = spongeJar(File(root, "c.jar"), "commandpack", dependencies =
            """[{"id":"spongeapi","version":"21.0.0"},{"id":"localeapi","version":"7.1"},{"id":"h2driver","optional":true}]""")
        assertEquals(listOf("localeapi"), requiredDependencies(jar.getPluginDescriptors(), sponge))
    }

    @Test fun `a stopped Sponge server replaces a plugin by its id and keeps a backup`() {
        val installed = spongeJar(File(root, "mods/[PP] LocaleAPI (ORE).jar"), "localeapi", "7.0.1")
        val old = installed.readBytes()
        val staged = spongeJar(File(root, "pending/LocaleAPI-7.1.0.jar"), "localeapi", "7.1.0")
        val update = staged.readBytes()

        assertEquals(emptyList(), StagedUpdates.apply(File(root, "pending"), File(root, "mods"), File(root, "backups"), sponge))

        assertContentEquals(update, installed.readBytes())
        assertContentEquals(old, File(root, "backups/[PP] LocaleAPI (ORE).jar.previous").readBytes())
        assertTrue(!staged.exists())
    }

    @Test fun `a staged Bukkit JAR is never moved into a Sponge server's mods`() {
        bukkitJar(File(root, "pending/Bukkity.jar"))
        val failures = StagedUpdates.apply(File(root, "pending"), File(root, "mods"), File(root, "backups"), sponge)
        assertEquals(1, failures.size)
        assertTrue(File(root, "pending/Bukkity.jar").exists())
    }
}
