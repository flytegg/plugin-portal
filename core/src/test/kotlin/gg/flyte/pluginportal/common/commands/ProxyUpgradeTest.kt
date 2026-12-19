package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.bootstrap.SelfUpdate
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.runtime.PluginDescription
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import gg.flyte.pluginportal.common.runtime.ServerDescription
import gg.flyte.pluginportal.common.types.enums.ServerType
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.logging.Logger
import kotlin.test.*

class ProxyUpgradeTest {
    @TempDir lateinit var root: File
    private fun runtime() = object : PortalRuntime() {
        override val dataFolder = File(root, "plugins/pluginportal")
        override val platformLogger = Logger.getAnonymousLogger()
        override val description = PluginDescription("PluginPortal", "4")
        override val jarFile = File(root, "plugins/PluginPortal.jar")
        override val serverTypes = listOf(ServerType.VELOCITY)
        override val updateDirectory = File(dataFolder, "pending-updates")
        override val server get() = ServerDescription("Test", "1", "1", true, emptyList())
    }

    @Test fun `the upgrade command on Velocity points at proxy startup when the updater is unavailable`() {
        val plugin = PluginPortalBase::class.java.getDeclaredField("plugin").apply { isAccessible = true }
        val installed = SelfUpdate::class.java.getDeclaredField("installed").apply { isAccessible = true }
        val oldPlugin = plugin.get(null)
        val oldUpdater = installed.get(null)
        runtime().use { proxy ->
            try {
                plugin.set(null, proxy)
                installed.set(null, null)
                val lines = mutableListOf<String>()
                UpgradeSubCommand().onCommand(object : Audience {
                    override fun sendMessage(message: Component) {
                        lines += PlainTextComponentSerializer.plainText().serialize(message)
                    }
                }, false)
                assertTrue("proxy" in lines.single(), lines.toString())
            } finally {
                installed.set(null, oldUpdater)
                plugin.set(null, oldPlugin)
            }
        }
    }
}
