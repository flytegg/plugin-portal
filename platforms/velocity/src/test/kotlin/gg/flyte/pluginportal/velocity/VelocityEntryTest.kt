package gg.flyte.pluginportal.velocity

import com.velocitypowered.api.plugin.PluginContainer
import com.velocitypowered.api.plugin.PluginManager
import com.velocitypowered.api.proxy.ProxyServer
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.lang.reflect.Proxy
import java.net.URLClassLoader
import java.nio.file.Path
import java.util.Optional
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.*

class VelocityEntryTest {
    @TempDir lateinit var root: File

    private inline fun <reified T> stub(crossinline answer: (String) -> Any?) =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> answer(method.name) } as T

    @Test fun `a restored JAR stops Velocity before it loads the runtime`() {
        val data = File(root, "pluginportal")
        val state = File(data, "self-update").apply { mkdirs() }
        val plugins = stub<PluginManager> { if (it == "getPlugin") Optional.empty<PluginContainer>() else null }
        val proxy = stub<ProxyServer> { if (it == "getPluginManager") plugins else null }
        File(state, "start-marker").writeText("unknown\n2")
        val backup = File(state, "previous.jar")
        JarOutputStream(backup.outputStream()).use {
            it.putNextEntry(JarEntry("velocity-plugin.json"))
            it.write("""{"id":"pluginportal","version":"4.0.0"}""".toByteArray())
        }

        // The entry point finds its installed JAR via its own code source.
        val entry = VelocityPluginPortal::class.java
        val path = entry.name.replace('.', '/') + ".class"
        val jar = File(root, "PluginPortal.jar")
        JarOutputStream(jar.outputStream()).use {
            it.putNextEntry(JarEntry(path))
            entry.classLoader.getResourceAsStream(path)!!.use { source -> source.copyTo(it) }
        }
        var runtimeRequested = false
        val loader = object : URLClassLoader(arrayOf(jar.toURI().toURL()), entry.classLoader) {
            override fun loadClass(name: String): Class<*> = when (name) {
                entry.name -> findClass(name)
                VelocityPortal::class.java.name -> {
                    runtimeRequested = true
                    throw ClassNotFoundException(name)
                }
                else -> super.loadClass(name)
            }
        }
        val dev = System.setProperty("pluginportal.dev", "true")
        val url = System.setProperty("pluginportal.apiUrl", "http://127.0.0.1:1")
        try {
            loader.use {
                val type = it.loadClass(entry.name)
                val instance = type.getConstructor(ProxyServer::class.java, Path::class.java).newInstance(proxy, data.toPath())
                type.getMethod("initialize", com.velocitypowered.api.event.proxy.ProxyInitializeEvent::class.java).invoke(instance, null)
            }
            assertContentEquals(backup.readBytes(), jar.readBytes())
            assertFalse(runtimeRequested)
        } finally {
            if (dev == null) System.clearProperty("pluginportal.dev") else System.setProperty("pluginportal.dev", dev)
            if (url == null) System.clearProperty("pluginportal.apiUrl") else System.setProperty("pluginportal.apiUrl", url)
        }
    }
}
