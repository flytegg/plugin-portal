package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.runtime.InstalledPlugin
import gg.flyte.pluginportal.common.runtime.PluginDescription
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import gg.flyte.pluginportal.common.runtime.ServerDescription
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.HashType
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.logging.Logger
import gg.flyte.pluginportal.common.runtime.ListenAddress
import gg.flyte.pluginportal.common.runtime.ProxyBackend
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class NetworkInventoryTest {
    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    @Test fun `inventory reports listen and velocity backends within the API limits`() {
        val inventory = JsonObject()
        NetworkClient.addAddresses(inventory, ListenAddress("0.0.0.0", 25577), listOf(
            ProxyBackend("lobby", "127.0.0.1:25566"),
            ProxyBackend("v6", "[::1]:25567"),
            ProxyBackend("n".repeat(81), "127.0.0.1:1"),
            ProxyBackend("long", "h".repeat(256)),
        ))
        assertEquals(json("""{"listen":{"host":"0.0.0.0","port":25577},"backends":[{"name":"lobby","address":"127.0.0.1:25566"},{"name":"v6","address":"[::1]:25567"}]}"""), inventory)

        val bukkit = JsonObject().also { NetworkClient.addAddresses(it, ListenAddress("", 25565), emptyList()) }
        assertEquals(json("""{"listen":{"port":25565}}"""), bukkit)

        val many = JsonObject().also { json -> NetworkClient.addAddresses(json, null, (1..250).map { ProxyBackend("s$it", "127.0.0.1:${20000 + it}") }) }
        assertFalse(many.has("listen"))
        assertEquals(200, many.getAsJsonArray("backends").size())
    }

    @TempDir lateinit var root: File

    @Test fun `inventories match the shared contract fixture`() {
        val fixture = json(javaClass.getResource("/contracts/network-inventory.json")!!.readText())
        for (velocity in listOf(false, true)) {
            val folder = File(root, if (velocity) "velocity" else "bukkit")
            val runtime = object : PortalRuntime() {
                override val dataFolder = File(folder, "plugins/pluginportal")
                override val platformLogger: Logger = Logger.getAnonymousLogger()
                override val description = PluginDescription("PluginPortal", "4.0.0")
                override val jarFile = File(folder, "plugins/PluginPortal.jar")
                override val serverTypes = listOf(if (velocity) ServerType.VELOCITY else ServerType.PAPER)
                override val updateDirectory = File(folder, if (velocity) "plugins/pluginportal/pending-updates" else "plugins/update")
                override val server = ServerDescription(if (velocity) "Velocity" else "Paper", if (velocity) "3.5.1" else "1", if (velocity) "" else "1.21.11", true,
                    listOf(InstalledPlugin("Fixture", PluginDescription("Fixture", "1"), true)))
                override val listen = if (velocity) ListenAddress("0.0.0.0", 25577) else ListenAddress("", 25565)
                override val backends = if (velocity) listOf(ProxyBackend("lobby", "127.0.0.1:25566"), ProxyBackend("v6", "[::1]:25567")) else emptyList()
            }
            runtime.use {
                val installed = jar(File(runtime.installDirectory, "fixture.jar"), "1", velocity)
                if (velocity) jar(File(runtime.updateDirectory, "fixture-2.jar"), "2", velocity)
                val managed = LocalPlugin("entry", "fixture-id", "Fixture", "1", MarketplacePlatform.MODRINTH, HashType.SHA256.hash(installed), "", 0)
                val snapshot = runtime.inventory.snapshot(listOf(managed)) { if (velocity) null else "2" }
                val built = NetworkClient.inventory(runtime, if (velocity) "velocity" else "bukkit", !velocity, 1_760_000_000_000, snapshot)
                assertEquals(fixture.getAsJsonObject(if (velocity) "velocity" else "bukkit"), built)
            }
        }
    }

    private fun jar(file: File, version: String, velocity: Boolean): File {
        file.parentFile.mkdirs()
        JarOutputStream(file.outputStream()).use {
            it.putNextEntry(JarEntry(if (velocity) "velocity-plugin.json" else "plugin.yml"))
            it.write((if (velocity) """{"id":"fixture","name":"Fixture","version":"$version"}""" else "name: Fixture\nversion: '$version'\nmain: test.Plugin\n").toByteArray())
            it.closeEntry()
        }
        return file
    }
}
