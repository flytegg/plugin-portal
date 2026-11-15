package gg.flyte.pluginportal.plugin.websocket

import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.types.ErrorCodes
import gg.flyte.pluginportal.common.types.PluginActionResponse
import gg.flyte.pluginportal.common.types.PluginIdentifier
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.VersionDependency
import gg.flyte.pluginportal.common.types.changeNotes
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import java.time.Instant
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The editor shows the same install notes as a dashboard or proxy install. */
class EditorOperationFrameTest {
    private val identifier = PluginIdentifier("MODRINTH", "8VMk6P0I")

    @Test fun `an editor install reply carries the beta notice and dependency hint`() {
        val beta = Version("5.0.0-beta.2", Date.from(Instant.parse("2026-10-01T00:00:00Z")), "beta", "https://example.com/p.jar",
            null, null, arrayOf(ServerType.PAPER), null, dependencies = listOf(VersionDependency("3wmN97b8", "Multiverse-Core", "multiverse-core")))
        val notes = changeNotes("Multiverse-Portals", beta, defaultChannel = true, ignoredMinecraft = false, minecraftVersion = "1.21.11",
            missingDependencies = listOf("Multiverse-Core"), marketplace = MarketplacePlatform.MODRINTH)!!

        val frame = JsonParser.parseString(TypedSocketManager.operationFrame("m1", "INSTALL_PLUGIN", identifier, "install",
            PluginActionResponse(true, notes), ErrorCodes.INSTALL_FAILED, "Installation failed")).asJsonObject

        assertEquals("m1", frame.get("id").asString)
        val result = frame.getAsJsonObject("result")
        assertEquals("success", result.get("status").asString)
        val data = result.getAsJsonObject("data")
        assertEquals("install", data.get("operation").asString)
        assertEquals("8VMk6P0I", data.get("id").asString)
        assertEquals(notes, data.get("message").asString)
    }

    @Test fun `a plain success omits the message and a failure keeps the error shape`() {
        val plain = JsonParser.parseString(TypedSocketManager.operationFrame("m2", "UPDATE_PLUGIN", identifier, "update",
            PluginActionResponse(true), ErrorCodes.UPDATE_FAILED, "Update failed")).asJsonObject
        assertFalse(plain.getAsJsonObject("result").getAsJsonObject("data").has("message"))

        val failed = JsonParser.parseString(TypedSocketManager.operationFrame("m3", "UPDATE_PLUGIN", identifier, "update",
            PluginActionResponse(false), ErrorCodes.UPDATE_FAILED, "Update failed")).asJsonObject.getAsJsonObject("result")
        assertEquals("error", failed.get("status").asString)
        assertEquals("UPDATE_FAILED", failed.getAsJsonObject("error").get("code").asString)
        assertEquals("Update failed", failed.getAsJsonObject("error").get("message").asString)
    }
}
