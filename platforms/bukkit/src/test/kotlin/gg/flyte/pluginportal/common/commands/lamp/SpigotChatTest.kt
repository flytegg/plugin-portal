package gg.flyte.pluginportal.common.commands.lamp

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import kotlin.test.Test
import kotlin.test.assertTrue

class SpigotChatTest {
    private val message = Component.text("List").clickEvent(ClickEvent.runCommand("/pp list"))

    @Test
    fun `uses the click_event format from Minecraft 1_21_5`() {
        val json = SpigotChat.serializer(4325).serialize(message) // 1.21.5
        assertTrue("\"click_event\"" in json && "\"command\":\"/pp list\"" in json, json)
    }

    @Test
    fun `keeps the clickEvent format before Minecraft 1_21_5`() {
        val json = SpigotChat.serializer(2975).serialize(message) // 1.18.2
        assertTrue("\"clickEvent\"" in json && "\"value\":\"/pp list\"" in json, json)
    }
}
