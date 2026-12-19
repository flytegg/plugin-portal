package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkOverviewTest {
    private val plain = PlainTextComponentSerializer.plainText()

    private fun node(id: Int, name: String, vararg plugins: String, platform: String = "bukkit", writes: Boolean = true) = JsonParser.parseString(
        """{"id":"00000000-0000-4000-8000-00000000000$id","name":"$name","platform":"$platform","inventory":{"remoteControl":$writes,"plugins":[${plugins.joinToString(",")}]}}""").asJsonObject
    private fun plugin(name: String, version: String, latest: String? = null, state: String = "running", id: String? = "x") =
        """{"name":"$name","version":"$version","state":"$state"${latest?.let { ""","latestVersion":"$it"""" } ?: ""}${id?.let { ""","id":"$it","platform":"MODRINTH"""" } ?: ""}}"""

    private val nodes: List<JsonObject> = listOf(
        node(1, "lobby", plugin("LuckPerms", "5.4.150"), plugin("ViaVersion", "5.2.1"), plugin("Chunky", "1.4.0", id = null)),
        node(2, "Survival World", plugin("luckperms", "5.4.150"), plugin("ViaVersion", "5.0.0", latest = "5.2.1", state = "staged-update")),
        node(3, "proxy", plugin("LuckPerms", "5.4.150", latest = "5.5.0"), platform = "velocity"),
    )

    @Test fun `one row per plugin with each server's version`() {
        val overview = NetworkOverview(nodes)
        assertEquals(listOf("lobby", "Survival World", "proxy"), overview.servers)
        assertEquals(listOf("Chunky", "LuckPerms", "ViaVersion"), overview.rows.map { it.name })
        val via = overview.rows.single { it.name == "ViaVersion" }
        assertEquals(mapOf("lobby" to "5.2.1", "Survival World" to "5.0.0"), via.copies.associate { it.server to it.version })
        assertTrue(via.outOfSync)
        assertTrue(via.restart)
        assertFalse(overview.rows.single { it.name == "LuckPerms" }.outOfSync)
    }

    @Test fun `the update button fills update for only the servers that have the update`() {
        val overview = NetworkOverview(nodes)
        assertEquals("/pp update ViaVersion --servers \"Survival World\"", overview.updateCommand(overview.rows.single { it.name == "ViaVersion" }))
        assertEquals("/pp update LuckPerms --servers proxy", overview.updateCommand(overview.rows.single { it.name == "LuckPerms" }))
        assertNull(overview.updateCommand(overview.rows.single { it.name == "Chunky" }))
        val row = plain.serialize(overview.chatRow(overview.rows.single { it.name == "LuckPerms" }))
        assertTrue("5.4.150" in row && "5.5.0" in row && "[Update]" in row, row)
    }

    @Test fun `a proxy build is not out of sync with server builds, and the update leaves out servers that refuse changes`() {
        val overview = NetworkOverview(listOf(
            node(1, "lobby", plugin("LuckPerms", "5.4.150", latest = "5.5.0")),
            node(2, "creative", plugin("LuckPerms", "5.4.150", latest = "5.5.0"), writes = false),
            node(3, "proxy", plugin("LuckPerms", "v5.5.71-velocity"), platform = "velocity"),
        ))
        val row = overview.rows.single()
        assertFalse(row.outOfSync)
        assertEquals("/pp update LuckPerms --servers lobby", overview.updateCommand(row))
        // With no server allowing changes, every outdated server is named so the refusal says what to enable.
        val off = NetworkOverview(listOf(node(2, "creative", plugin("LuckPerms", "5.4.150", latest = "5.5.0"), writes = false)))
        assertEquals("/pp update LuckPerms --servers creative", off.updateCommand(off.rows.single()))
    }

    @Test fun `servers sharing a name are named by UUID and untracked keeps only unmanaged plugins`() {
        val twins = NetworkOverview(listOf(node(1, "lobby"), node(2, "lobby")))
        assertEquals(listOf("00000000-0000-4000-8000-000000000001", "00000000-0000-4000-8000-000000000002"), twins.servers)
        assertEquals(listOf("Chunky"), NetworkOverview(nodes, untracked = true).rows.map { it.name })
    }

    @Test fun `console gets a table with a column per server and the update commands`() {
        val table = plain.serialize(NetworkOverview(nodes).table()).lines()
        val header = table.first { it.startsWith("Plugin ") }
        assertEquals(listOf("Plugin", "lobby", "Survival", "World", "proxy"), header.split(Regex("\\s+")))
        val via = table.first { it.startsWith("ViaVersion") }
        assertTrue("5.0.0 -> 5.2.1 (restart)" in via && via.trimEnd().endsWith("-"), via)
        assertTrue(table.any { "/pp update LuckPerms --servers proxy" in it }, table.joinToString("\n"))
    }

    @Test fun `the short view lists only plugins that need attention and counts the rest`() {
        val overview = NetworkOverview(nodes)
        // Chunky is on one server only, which is normal; ViaVersion is out of sync; LuckPerms has an update.
        assertEquals(listOf("LuckPerms", "ViaVersion"), overview.rows.filter { it.needsAttention }.map { it.name })
        val short = plain.serialize(overview.attention("/pp list --servers all --page 1"))
        assertTrue("LuckPerms" in short && "ViaVersion" in short && "Chunky" !in short, short)
        assertTrue("1 other plugin is up to date. [Show all]" in short, short)
    }

    @Test fun `with nothing to do the short view is one line`() {
        val quiet = NetworkOverview(listOf(node(1, "lobby", plugin("LuckPerms", "5.5.0")), node(2, "creative", plugin("Chunky", "1.4.0"))))
        val short = plain.serialize(quiet.attention("/pp list --servers all --page 1")).lines().filter { it.isNotBlank() }
        assertEquals(listOf("[SUCCESS]: All 2 plugins are up to date on 2 servers. [Show all]"), short)
    }

    @Test fun `one server is titled by its name`() {
        assertEquals("Plugins on lobby", NetworkOverview(nodes.take(1)).title)
    }
}
