package gg.flyte.pluginportal.velocity

import com.velocitypowered.api.command.Command
import com.velocitypowered.api.command.CommandManager
import com.velocitypowered.api.command.CommandMeta
import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.proxy.ConsoleCommandSource
import com.velocitypowered.api.proxy.Player
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import net.kyori.adventure.text.Component
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Registers `ppv` against a recording CommandManager; Velocity's own interfaces are stubbed with java.lang.reflect.Proxy. */
class PpvCommandTest {
    private val plugin = Any()
    private var meta: CommandMeta? = null
    private var command: SimpleCommand? = null
    private val dispatched = mutableListOf<Pair<PortalCommandActor, String>>()

    private inline fun <reified T> stub(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            answer(method.name, args ?: emptyArray())
        } as T

    private fun register() {
        val aliases = mutableListOf<String>()
        var owner: Any? = null
        lateinit var builder: CommandMeta.Builder
        builder = stub { name, args ->
            when (name) {
                "aliases" -> { aliases += (args[0] as Array<*>).map { it as String }; builder }
                "plugin" -> { owner = args[0]; builder }
                "build" -> stub<CommandMeta> { getter, _ -> when (getter) { "getAliases" -> aliases.toList(); "getPlugin" -> owner; else -> null } }
                else -> builder
            }
        }
        val manager = stub<CommandManager> { name, args ->
            when (name) {
                "metaBuilder" -> { aliases += args[0] as String; builder }
                "register" -> { meta = args[0] as CommandMeta; command = args[1] as SimpleCommand; null }
                else -> null
            }
        }
        registerPpv(manager, plugin) { actor, line -> dispatched += actor to line }
    }

    private fun invocation(source: CommandSource, vararg arguments: String) = stub<SimpleCommand.Invocation> { name, _ ->
        when (name) { "source" -> source; "arguments" -> arrayOf(*arguments); "alias" -> "ppv"; else -> null }
    }

    private fun player(vararg permissions: String) = stub<Player> { name, args ->
        when (name) {
            "hasPermission" -> args[0] in permissions
            "getUsername" -> "Steve"
            "getUniqueId" -> UUID(1, 2)
            else -> null
        }
    }

    @Test
    fun `ppv and pluginportalvelocity are registered for this plugin`() {
        register()
        assertEquals(listOf("ppv", "pluginportalvelocity"), meta!!.aliases.toList())
        assertEquals(plugin, meta!!.plugin)
    }

    @Test
    fun `ppv runs the shared pp command as the console`() {
        register()
        val sent = mutableListOf<Component>()
        val console = stub<ConsoleCommandSource> { name, args -> if (name == "sendMessage") { sent += args[0] as Component }; null }
        command!!.execute(invocation(console, "install", "LuckPerms", "--server", "lobby"))
        val (actor, line) = dispatched.single()
        assertEquals("pp install LuckPerms --server lobby", line)
        assertTrue(actor.isConsole)
        assertEquals("CONSOLE", actor.name())
        actor.audience.sendMessage(Component.text("reply"))
        assertEquals(1, sent.size, "replies reach the console that ran the command")
    }

    @Test
    fun `players need pluginportal view or admin, the console never does`() {
        register()
        val console = stub<ConsoleCommandSource> { _, _ -> null }
        assertTrue(command!!.hasPermission(invocation(console)))
        assertFalse(command!!.hasPermission(invocation(player())))
        assertTrue(command!!.hasPermission(invocation(player("pluginportal.view"))))
        assertTrue(command!!.hasPermission(invocation(player("pluginportal.admin"))))
        command!!.execute(invocation(player("pluginportal.view"), "servers"))
        val (actor, line) = dispatched.single()
        assertEquals("pp servers", line)
        assertFalse(actor.isConsole)
        assertEquals(UUID(1, 2), actor.uniqueId())
    }
}
