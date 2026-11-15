package gg.flyte.pluginportal.common.commands.lamp

import gg.flyte.pluginportal.common.commands.lamp.LampExceptionHandler.PortalCommandException
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform.HANGAR
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform.MODRINTH
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class MarketplaceArgumentsTest {
    @Test
    fun `marketplace comes from the flag, the positional form, or both when they agree`() {
        assertNull(MarketplaceArguments.marketplace(null, null))
        assertEquals(MODRINTH, MarketplaceArguments.marketplace(null, MODRINTH))
        assertEquals(MODRINTH, MarketplaceArguments.marketplace(MODRINTH, null))
        assertEquals(MODRINTH, MarketplaceArguments.marketplace(MODRINTH, MODRINTH))
        val conflict = assertFailsWith<PortalCommandException> { MarketplaceArguments.marketplace(HANGAR, MODRINTH) }
        assertEquals("You chose two marketplaces: hangar and --from modrinth. Use only --from <marketplace>.", conflict.msg)
    }

    @Test
    fun `marketplace values ignore case`() {
        for (value in listOf("modrinth", "Modrinth", "MODRINTH")) assertEquals(MODRINTH, MarketplacePlatform.of(value))
        assertNull(MarketplacePlatform.of("curseforge"))
    }

    @Test
    fun `channel comes from the flag, the positional form, or both when they agree in any case`() {
        assertNull(MarketplaceArguments.channel(null, null))
        assertNull(MarketplaceArguments.channel("", " "))
        assertEquals("beta", MarketplaceArguments.channel(null, "beta"))
        assertEquals("beta", MarketplaceArguments.channel("beta", null))
        assertEquals("Beta", MarketplaceArguments.channel("BETA", "Beta"))
        val conflict = assertFailsWith<PortalCommandException> { MarketplaceArguments.channel("Alpha", "BETA") }
        assertEquals("You chose two channels: alpha and --channel beta. Use only --channel <channel>.", conflict.msg)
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
