package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.VersionDependency
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import java.io.File
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PluginDependenciesTest {
    private val paper = bukkitServerTypePreference(ServerType.PAPER)
    private val spigot = bukkitServerTypePreference(ServerType.SPIGOT)
    private val velocity = listOf(ServerType.VELOCITY)

    private val luckPerms = VersionDependency("Vebnzrzj", "LuckPerms", "luckperms")

    @Test
    fun `a Velocity id matches the marketplace project and installs it exactly`() {
        val hint = dependencyHint("luckperms", listOf(luckPerms), MarketplacePlatform.MODRINTH, "pp")
        assertEquals(DependencyHint("LuckPerms", "/pp install LuckPerms --from modrinth",
            "/pp install Vebnzrzj --from modrinth --byId", install = true), hint)
    }

    @Test
    fun `without marketplace data the hint searches instead of guessing`() {
        assertEquals(DependencyHint("WorldEdit", "/pp search WorldEdit", "/pp search WorldEdit", install = false),
            dependencyHint("WorldEdit", emptyList(), MarketplacePlatform.MODRINTH, "pp"))
    }

    @Test
    fun `a similar but different project is not offered`() {
        val fawe = VersionDependency("z4HZZnLr", "FastAsyncWorldEdit", "fastasyncworldedit")
        assertNull(listOf(fawe).projectFor("WorldEdit"))
        assertEquals(false, dependencyHint("WorldEdit", listOf(fawe), MarketplacePlatform.MODRINTH, "pp").install)
    }

    @Test
    fun `versions parse with and without the dependencies field`() {
        val old = """{"versionNumber":"5.3.0","releasedAt":"2026-08-21T16:05:26Z","channel":"release","serverTypes":["PAPER"]}"""
        val new = old.dropLast(1) + ""","dependencies":[{"platformId":"3wmN97b8","name":"Multiverse-Core","slug":"multiverse-core"}]}"""
        assertNull(GSON.fromJson(old, Version::class.java).dependencies)
        assertEquals(listOf(VersionDependency("3wmN97b8", "Multiverse-Core", "multiverse-core")),
            GSON.fromJson(new, Version::class.java).dependencies)
    }

    @Test
    fun `plugin yml depend is required and softdepend is ignored`() {
        val jar = jar("plugin.yml" to "name: WorldGuard\nversion: 7.0.14\nmain: a.B\ndepend: [WorldEdit]\nsoftdepend: [Vault]\n")
        assertEquals(listOf("WorldEdit"), requiredDependencies(jar.getPluginDescriptors(), paper))
        assertEquals(listOf("WorldEdit"), requiredDependencies(jar.getPluginDescriptors(), spigot))
    }

    @Test
    fun `paper plugin yml wins on paper and is ignored on spigot when plugin yml exists`() {
        val jar = jar(
            "plugin.yml" to "name: Example\nversion: 1\nmain: a.B\ndepend: [Legacy]\n",
            "paper-plugin.yml" to """
                name: Example
                version: 1
                main: a.B
                dependencies:
                  bootstrap:
                    Boot: { load: BEFORE }
                  server:
                    WorldEdit: { load: BEFORE, required: true }
                    Vault: { load: BEFORE, required: false }
            """.trimIndent(),
        )
        assertEquals(listOf("Boot", "WorldEdit"), requiredDependencies(jar.getPluginDescriptors(), paper))
        assertEquals(listOf("Legacy"), requiredDependencies(jar.getPluginDescriptors(), spigot))
    }

    @Test
    fun `older paper plugin yml dependency lists are read`() {
        val jar = jar("paper-plugin.yml" to "name: Example\nversion: 1\nmain: a.B\ndependencies:\n  - name: WorldEdit\n  - name: Vault\n    required: false\n")
        assertEquals(listOf("WorldEdit"), requiredDependencies(jar.getPluginDescriptors(), paper))
    }

    @Test
    fun `velocity dependencies skip optional ones`() {
        val jar = jar("velocity-plugin.json" to """{"id":"velocitab","name":"Velocitab","version":"1","main":"a.B","dependencies":[{"id":"luckperms","optional":true},{"id":"signedvelocity"}]}""")
        assertEquals(listOf("signedvelocity"), requiredDependencies(jar.getPluginDescriptors(), velocity))
        assertEquals(emptyList(), requiredDependencies(jar.getPluginDescriptors(), paper))
    }

    @Test
    fun `provides satisfies a dependency, as FastAsyncWorldEdit does for WorldEdit`() {
        val fawe = jar("plugin.yml" to "name: FastAsyncWorldEdit\nversion: 2\nmain: a.B\nprovides: [WorldEdit]\n")
        assertEquals(setOf("fastasyncworldedit", "worldedit"), providedNames(fawe.getPluginDescriptors()))
    }

    @Test
    fun `a single dependency string and a JAR without descriptors are handled`() {
        assertEquals(listOf("WorldEdit"), requiredDependencies(jar("plugin.yml" to "name: X\nversion: 1\nmain: a.B\ndepend: WorldEdit\n").getPluginDescriptors(), paper))
        assertEquals(emptyList(), requiredDependencies(jar("other.txt" to "x").getPluginDescriptors(), paper))
    }

    private fun jar(vararg entries: Pair<String, String>): File {
        val file = Files.createTempFile("pp-deps", ".jar").toFile().apply { deleteOnExit() }
        JarOutputStream(file.outputStream()).use { out ->
            entries.forEach { (name, text) ->
                out.putNextEntry(JarEntry(name))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }
        return file
    }
}
