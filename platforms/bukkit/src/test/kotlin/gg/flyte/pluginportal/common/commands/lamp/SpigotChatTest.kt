package gg.flyte.pluginportal.common.commands.lamp

import com.google.gson.JsonParser
import gg.flyte.pluginportal.plugin.TestServer
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SpigotChatTest {
    private val server get() = TestServer.server
    private val dispatched = CopyOnWriteArrayList<String>()
    private val message = Component.text("List").clickEvent(ClickEvent.runCommand("/pp list"))

    /** MockBukkit has no vanilla tellraw; this stand-in records what the console was asked to run. */
    @BeforeAll fun registerTellraw() {
        server.commandMap.register("minecraft", object : Command("tellraw") {
            override fun execute(sender: CommandSender, label: String, args: Array<out String>): Boolean {
                dispatched += args.joinToString(" ")
                return true
            }
        })
    }

    @BeforeEach fun reset() {
        TestServer.reset()
        dispatched.clear()
    }

    @Test
    fun `a player message becomes one tellraw for that player that round-trips the click`() {
        val player = server.addPlayer()
        SpigotChat.send(player, message)
        val (target, json) = dispatched.single().split(' ', limit = 2)
        assertEquals(player.uniqueId.toString(), target)
        JsonParser.parseString(json) // valid JSON, so vanilla tellraw accepts it
        assertEquals(message, GsonComponentSerializer.gson().deserialize(json).compact())
    }

    @Test
    fun `a send from a background thread runs on the main thread at the next tick`() {
        val player = server.addPlayer()
        thread { SpigotChat.send(player, message) }.join()
        assertTrue(dispatched.isEmpty(), "Spigot refuses commands dispatched off the main thread")
        server.scheduler.performOneTick()
        assertEquals(1, dispatched.size)
    }

    @Test
    fun `failed native player chat falls back to plain text without scheduling tellraw`() {
        val messages = CopyOnWriteArrayList<String>()
        val player = object : Player by server.addPlayer() {
            override fun sendMessage(message: Component) = error("Native delivery failed")
            override fun sendMessage(message: String) { messages += message }
        }
        val audience = CommandSenderAudience(player)
        thread { audience.sendMessage(message) }.join()
        server.scheduler.performOneTick()
        assertTrue(dispatched.isEmpty(), "Folia does not support the Bukkit scheduler")
        assertEquals(listOf("List"), messages)
    }

    @Test
    fun `a 1_21_4 server gets clickEvent and a 1_21_5 server gets click_event`() {
        // Release data versions: 4189 is Minecraft 1.21.4, 4325 is 1.21.5, which renamed the click field.
        val before = JsonParser.parseString(SpigotChat.serializer(4189).serialize(message)).asJsonObject
        val after = JsonParser.parseString(SpigotChat.serializer(4325).serialize(message)).asJsonObject
        assertEquals(setOf("clickEvent"), before.keySet().filter { it.startsWith("click") }.toSet())
        assertEquals(setOf("click_event"), after.keySet().filter { it.startsWith("click") }.toSet())
    }
}
