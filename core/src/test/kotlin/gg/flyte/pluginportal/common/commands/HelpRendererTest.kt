package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.pixelLength
import gg.flyte.pluginportal.common.commands.lamp.CommandAliasAudience
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HelpRendererTest {
    private val plain = PlainTextComponentSerializer.plainText()

    private class Sent(root: String, console: Boolean, permissions: (String) -> Boolean = { true }) {
        val messages = mutableListOf<Component>()
        val actor = PortalCommandActor(
            CommandAliasAudience(object : Audience {
                override fun sendMessage(message: Component) { messages += message }
            }, root),
            if (console) "CONSOLE" else "Steve", UUID(0, if (console) 0 else 1), console, permissions,
        )
    }

    private fun help(topic: String, root: String = "pp", console: Boolean = false): Pair<String, Component> {
        val sent = Sent(root, console)
        assertTrue(HelpSubCommand().showCommandHelp(sent.actor, topic), topic)
        val message = sent.messages.single()
        return lines(message) to message
    }

    private fun overview(page: Int, root: String = "pp", console: Boolean = false, permissions: (String) -> Boolean = { true }): String {
        val sent = Sent(root, console, permissions)
        HelpSubCommand().helpCommand(sent.actor, page.toString())
        return lines(sent.messages.single())
    }

    /** Plain text without the blank frame lines. */
    private fun lines(message: Component) = plain.serialize(message).lines().filter { it.isNotBlank() || it.isEmpty() }
        .joinToString("\n").trim('\n')

    private fun clicks(component: Component): List<String> =
        listOfNotNull(component.clickEvent()?.value()) + component.children().flatMap(::clicks)

    private fun hovers(component: Component): List<String> =
        listOfNotNull((component.hoverEvent()?.value() as? Component)?.let(plain::serialize)) + component.children().flatMap(::hovers)

    @Test
    fun `overview pages and help topics match`() {
        val listed = helpPages.flatMap { it.second }
        assertEquals(listed.size, listed.toSet().size, "a command is listed twice")
        assertEquals(helpTopics.map { it.name }.toSet() - "help", listed.toSet())
        val names = helpTopics.flatMap { listOf(it.name.lowercase()) + it.aliases }
        assertEquals(names.size, names.toSet().size, "a name or alias is used twice")
        val sentences = helpTopics.flatMap { listOf(it.brief, it.summary) + it.notes + it.options.flatMap { o -> listOfNotNull(o.text, o.note) } }
        sentences.forEach { assertTrue(it.first().isUpperCase() || it.startsWith("/pp ") || it.startsWith("--"), "capitalize: $it") }
        for (alias in listOf("delete" to "uninstall", "version" to "info", "config" to "reload", "dashboard" to "control", "UPDATEALL" to "updateAll")) {
            assertEquals(alias.second, helpTopic(alias.first)?.name)
        }
    }

    @Test
    fun `chat command pages show required args, five options, collapsed advanced options and an example`() {
        for (topic in helpTopics) {
            val (text, message) = help(topic.name)
            val lines = text.lines()
            assertEquals(topic.title, lines.first(), "title for ${topic.name}")
            assertFalse('[' in lines.first(), lines.first())
            topic.options.forEach { assertFalse(" ${it.flag}" in lines.first() && it.flag !in topic.args, "optional ${it.flag} in title") }
            assertEquals(topic.summary, lines[1])
            assertTrue(topic.summary.length <= 50, topic.summary)
            val optionLines = lines.filter { line -> topic.options.any { line.startsWith("  ${it.usage}  ") } }
            assertEquals(topic.common.size, optionLines.size, text)
            assertTrue(optionLines.size <= 5, text)
            topic.options.forEach { assertTrue(it.text.length <= 30, it.text) }
            topic.advanced.forEach { assertFalse(text.contains("  ${it.usage}  "), "${it.usage} should be collapsed:\n$text") }
            if (topic.advanced.isNotEmpty()) assertTrue(text.contains("+ ${topic.advanced.size} advanced option"), text)
            if (topic.notes.isNotEmpty()) assertTrue(text.contains("ⓘ Notes"), text)
            val hoverText = hovers(message).map { it.replace(Regex("\\s*\n[•\\s]*"), " ") }
            (topic.notes + topic.options.mapNotNull { it.note }).forEach { note -> assertTrue(hoverText.any { note in it }, note) }
            hovers(message).flatMap { it.lines() }.forEach { assertTrue(it.length <= 52, "hover line too wide: $it") }
            if (topic.args.isNotEmpty()) assertNotNull(topic.example, "${topic.name} needs an example")
            topic.example?.let { assertTrue(text.endsWith("Example  /pp $it"), text) }
            assertTrue(topic.suggestion in clicks(message), clicks(message).toString())
            for (line in lines) {
                val width = if (line == lines.first()) line.pixelLength(true) else line.pixelLength()
                assertTrue(width <= 320, "too wide for chat ($width px): $line")
            }
        }
    }

    @Test
    fun `console command pages print advanced options and notes indented`() {
        val (text, _) = help("install", console = true)
        val install = helpTopic("install")!!
        assertTrue(text.startsWith("/pp install <plugin>\n${install.summary}\n"), text)
        assertTrue(text.contains("\nAdvanced options\n"), text)
        install.options.forEach { option -> assertTrue(text.contains("\n  ${option.usage} "), option.usage) }
        assertTrue(text.contains("Requires --version."), text)
        install.notes.forEach { assertTrue(text.contains("\n  - $it"), it) }
        assertTrue(text.endsWith("Example: /pp install LuckPerms --from modrinth"), text)
        assertFalse(text.contains("advanced option"), text)
    }

    @Test
    fun `velocity root is used in text, clicks and hovers`() {
        val (text, message) = help("install", root = "ppv")
        assertTrue(text.startsWith("/ppv install <plugin>\n"), text)
        assertTrue(text.endsWith("Example  /ppv install LuckPerms --from modrinth"), text)
        assertTrue(clicks(message).isNotEmpty())
        clicks(message).forEach { assertTrue(it.startsWith("/ppv "), it) }
        (hovers(message) + text).forEach { assertFalse(Regex("/pp(?: |$)").containsMatchIn(it), it) }
        assertTrue(clicks(message).contains("/ppv install --channel "), clicks(message).toString())
    }

    @Test
    fun `overview lists one line per permitted command with page buttons`() {
        val first = overview(1, root = "ppv")
        assertTrue(first.startsWith("Plugin Portal · Plugins  1/3\n"), first)
        assertTrue(first.contains("\n/ppv install <plugin>  Install a plugin\n"), first)
        assertTrue(first.endsWith("‹ Prev    Next ›    Docs"), first)
        assertFalse(first.contains("Hover"), first)
        val sent = Sent("ppv", false)
        HelpSubCommand().helpCommand(sent.actor, "2")
        val clicks = clicks(sent.messages.single())
        assertTrue(clicks.containsAll(listOf("/ppv help 1", "/ppv help 3", "/ppv export", "/ppv external ")), clicks.toString())

        val limited = overview(3) { it == "pluginportal.view" }
        assertFalse(limited.contains("/pp link"), limited)
        assertTrue(limited.contains("/pp reload"), limited)

        val console = overview(3, console = true)
        assertTrue(Regex("\n  /pp refresh {2,}Refresh inventories\n").containsMatchIn(console), console)
        assertTrue(console.contains("Docs: ${HelpRenderer.DOCS_URL}"), console)
        for (page in 1..helpPages.size) overview(page).lines().forEach { line ->
            assertTrue(line.pixelLength() <= 320, "too wide for chat: $line")
        }
    }

    @Test
    fun `usage shows the required form and where to find options`() {
        val sent = Sent("ppv", false)
        sent.actor.audience.sendMessage(HelpRenderer.usage(helpTopic("platform")!!))
        val message = sent.messages.single()
        assertEquals("/ppv platform <plugin> --from <marketplace>\nRun /ppv help platform for options.", plain.serialize(message))
        assertTrue(clicks(message).containsAll(listOf("/ppv platform ", "/ppv help platform")), clicks(message).toString())
    }
}
