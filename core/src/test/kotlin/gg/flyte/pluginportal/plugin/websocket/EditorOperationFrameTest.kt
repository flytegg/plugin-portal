package gg.flyte.pluginportal.plugin.websocket

import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.types.ErrorCodes
import gg.flyte.pluginportal.common.types.PluginActionResponse
import gg.flyte.pluginportal.common.types.PluginIdentifier
import gg.flyte.pluginportal.common.v4.ChangeOptions
import gg.flyte.pluginportal.common.v4.V4Pick
import gg.flyte.pluginportal.common.v4.V4ProjectRef
import gg.flyte.pluginportal.common.v4.V4Resolve
import gg.flyte.pluginportal.common.v4.changeNotes
import gg.flyte.pluginportal.common.v4.text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The editor shows the same install notes as a dashboard or proxy install. */
class EditorOperationFrameTest {
    private val identifier = PluginIdentifier("MODRINTH", "8VMk6P0I")

    @Test fun `an editor install reply carries the API's reason and the beta notice`() {
        val beta = V4Pick("ver_1", "5.0.0-beta.2", "beta", null, "listed", emptyList(), null)
        val answer = V4Resolve(V4ProjectRef("prj_1", "Multiverse-Portals"), beta, "newest beta build for paper", emptyList(), null)
        val notes = changeNotes("Multiverse-Portals", beta, answer, ChangeOptions()).text()!!

        val frame = JsonParser.parseString(TypedSocketManager.operationFrame("m1", "INSTALL_PLUGIN", identifier, "install",
            PluginActionResponse(true, notes), ErrorCodes.INSTALL_FAILED, "Installation failed")).asJsonObject

        assertEquals("m1", frame.get("id").asString)
        val result = frame.getAsJsonObject("result")
        assertEquals("success", result.get("status").asString)
        val data = result.getAsJsonObject("data")
        assertEquals("install", data.get("operation").asString)
        assertEquals("8VMk6P0I", data.get("id").asString)
        assertEquals("5.0.0-beta.2: newest beta build for paper. This plugin has no stable release for your server, so Multiverse-Portals 5.0.0-beta.2 is a beta build.",
            data.get("message").asString)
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
