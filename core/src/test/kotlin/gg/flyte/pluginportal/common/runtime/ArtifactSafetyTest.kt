package gg.flyte.pluginportal.common.runtime

import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.requireCompatibleJar
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.*

class ArtifactSafetyTest {
    @TempDir lateinit var root: File
    private fun jar(file: File, velocity: Boolean, version: String = "1", id: String = "fixture"): File {
        file.parentFile.mkdirs()
        JarOutputStream(file.outputStream()).use {
            it.putNextEntry(JarEntry(if (velocity) "velocity-plugin.json" else "plugin.yml"))
            it.write((if (velocity) """{"id":"$id","name":"Fixture","version":"$version","main":"test.Plugin"}""" else "name: Fixture\nversion: '$version'\nmain: test.Plugin\n").toByteArray())
            it.closeEntry()
        }
        return file
    }
    @Test fun `proxy rejects backend artifacts and backend rejects proxy artifacts`() {
        val backend = jar(File(root, "backend.jar"), false)
        val proxy = jar(File(root, "proxy.jar"), true)
        assertFailsWith<IllegalArgumentException> { backend.requireCompatibleJar(listOf(ServerType.VELOCITY)) }
        assertFailsWith<IllegalArgumentException> { proxy.requireCompatibleJar(listOf(ServerType.PAPER)) }
        backend.requireCompatibleJar(listOf(ServerType.PAPER))
        proxy.requireCompatibleJar(listOf(ServerType.VELOCITY))
    }
    @Test fun `folia accepts only jars marked folia-supported`() {
        fun backend(name: String, descriptor: String, extra: String) = File(root, name).also { file ->
            JarOutputStream(file.outputStream()).use {
                it.putNextEntry(JarEntry(descriptor))
                it.write("name: Fixture\nversion: '1'\nmain: test.Plugin\n$extra".toByteArray())
                it.closeEntry()
            }
        }
        val unmarked = backend("unmarked.jar", "plugin.yml", "")
        val marked = backend("marked.jar", "plugin.yml", "folia-supported: true\n")
        val paperPlugin = backend("paper-plugin.jar", "paper-plugin.yml", "folia-supported: true\n")
        val failure = assertFailsWith<IllegalArgumentException> { unmarked.requireCompatibleJar(listOf(ServerType.FOLIA)) }
        assertTrue(failure.message!!.contains("not marked as supporting Folia"))
        marked.requireCompatibleJar(listOf(ServerType.FOLIA))
        paperPlugin.requireCompatibleJar(listOf(ServerType.FOLIA))
        unmarked.requireCompatibleJar(listOf(ServerType.PAPER))
        assertFailsWith<IllegalArgumentException> { paperPlugin.requireCompatibleJar(listOf(ServerType.SPIGOT, ServerType.BUKKIT)) }
    }
    @Test fun `folia checks the paper descriptor when both descriptors exist`() {
        fun dualJar(paperSupported: Boolean) = File(root, "dual-$paperSupported.jar").also { file ->
            JarOutputStream(file.outputStream()).use { jar ->
                for (name in listOf("plugin.yml", "paper-plugin.yml")) {
                    val supported = if (name == "paper-plugin.yml") paperSupported else !paperSupported
                    jar.putNextEntry(JarEntry(name))
                    jar.write("name: Fixture\nversion: '1'\nmain: test.Plugin\nfolia-supported: $supported\n".toByteArray())
                    jar.closeEntry()
                }
            }
        }
        val folia = listOf(ServerType.FOLIA)
        assertFailsWith<IllegalArgumentException> { dualJar(false).requireCompatibleJar(folia) }
        dualJar(true).requireCompatibleJar(folia)
    }

    @Test fun `refuses a jar whose main class needs a newer Java than the server runs`() {
        fun backend(name: String, classMajor: Int) = File(root, name).also { file ->
            JarOutputStream(file.outputStream()).use {
                it.putNextEntry(JarEntry("plugin.yml"))
                it.write("name: Fixture\nversion: '1'\nmain: test.Plugin\n".toByteArray())
                it.closeEntry()
                it.putNextEntry(JarEntry("test/Plugin.class"))
                it.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte(), 0, 0, (classMajor shr 8).toByte(), classMajor.toByte()))
                it.closeEntry()
            }
        }
        val runs = Runtime.version().feature()
        val failure = assertFailsWith<IllegalArgumentException> { backend("newer.jar", runs + 1 + 44).requireCompatibleJar(listOf(ServerType.PAPER)) }
        assertEquals("Downloaded JAR needs Java ${runs + 1}, but this server runs Java $runs, so it would not load", failure.message)
        backend("same.jar", runs + 44).requireCompatibleJar(listOf(ServerType.PAPER))
        backend("older.jar", 61).requireCompatibleJar(listOf(ServerType.PAPER))
    }
    @Test fun `graceful proxy stop replaces by identity with a recoverable backup`() {
        val installed = jar(File(root, "plugins/old-name.jar"), true)
        val old = installed.readBytes()
        val staged = jar(File(root, "staging/new-name.jar"), true, "2")
        val updated = staged.readBytes()
        assertEquals(emptyList(), StagedUpdates.apply(File(root, "staging"), File(root, "plugins"), File(root, "backup")))
        assertContentEquals(updated, installed.readBytes())
        assertContentEquals(old, File(root, "backup/old-name.jar.previous").readBytes())
        assertFalse(staged.exists())
        assertEquals(listOf("old-name.jar"), File(root, "plugins").list()!!.toList())
    }
    @Test fun `ambiguous identity and filename collision retain staged files`() {
        jar(File(root, "plugins/a.jar"), true)
        jar(File(root, "plugins/b.jar"), true)
        val staged = jar(File(root, "staging/update.jar"), true, "2")
        assertEquals(1, StagedUpdates.apply(File(root, "staging"), File(root, "plugins"), File(root, "backup")).size)
        assertTrue(staged.exists())
        File(root, "plugins/b.jar").delete()
        jar(File(root, "staging/a.jar"), true, "3", "other")
        assertEquals(1, StagedUpdates.apply(File(root, "staging"), File(root, "plugins"), File(root, "backup")).size)
        assertTrue(File(root, "staging/a.jar").exists())
    }
}
