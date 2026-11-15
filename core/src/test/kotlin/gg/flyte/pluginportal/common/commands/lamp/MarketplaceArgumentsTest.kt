package gg.flyte.pluginportal.common.commands.lamp

import gg.flyte.pluginportal.common.commands.lamp.LampExceptionHandler.PortalCommandException
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform.HANGAR
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform.MODRINTH
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MarketplaceArgumentsTest {
    @Test
    fun `marketplace comes from the flag, the positional form, or both when they agree`() {
        assertNull(MarketplaceArguments.marketplace(null, null))
        assertEquals(MODRINTH, MarketplaceArguments.marketplace(null, MODRINTH))
        assertEquals(MODRINTH, MarketplaceArguments.marketplace(MODRINTH, null))
        assertEquals(MODRINTH, MarketplaceArguments.marketplace(MODRINTH, MODRINTH))
        val conflict = assertFailsWith<PortalCommandException> { MarketplaceArguments.marketplace(HANGAR, MODRINTH) }
        assertTrue("hangar" in conflict.msg && "--from modrinth" in conflict.msg, conflict.msg)
    }

    @Test
    fun `channel comes from the flag, the positional form, or both when they agree in any case`() {
        assertNull(MarketplaceArguments.channel(null, null))
        assertNull(MarketplaceArguments.channel("", " "))
        assertEquals("beta", MarketplaceArguments.channel(null, "beta"))
        assertEquals("beta", MarketplaceArguments.channel("beta", null))
        assertEquals("Beta", MarketplaceArguments.channel("BETA", "Beta"))
        val conflict = assertFailsWith<PortalCommandException> { MarketplaceArguments.channel("Alpha", "BETA") }
        assertTrue("alpha" in conflict.msg && "--channel beta" in conflict.msg, conflict.msg)
    }

    @Test
    fun `printed commands use lowercase flags`() {
        assertEquals(" --from spigotmc", MarketplacePlatform.SPIGOTMC.fromArgument())
        assertEquals("", (null as MarketplacePlatform?).fromArgument())
        assertEquals(" --channel beta", "BETA".channelArgument())
        assertEquals(" --channel \"early access\"", "Early Access".channelArgument())
        assertEquals("", null.channelArgument())
    }
}
