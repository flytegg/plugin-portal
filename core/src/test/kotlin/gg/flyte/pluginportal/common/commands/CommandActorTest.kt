package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.isConsole
import gg.flyte.pluginportal.common.commands.lamp.CommandAliasAudience
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CommandActorTest {
    @Test fun `a console with no platform identity supplies its name to the audit log`() {
        val anonymous = CommandAliasAudience(Audience.empty(), "pp")
        val actor = PortalCommandActor(anonymous, "CONSOLE", UUID(0, 0), true) { true }
        assertEquals("CONSOLE", actor.audience.getOrDefault(Identity.NAME, "[UNKNOWN]"))
        assertTrue(actor.audience.isConsole())
    }
}
