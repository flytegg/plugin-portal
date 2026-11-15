package gg.flyte.pluginportal.common.commands.lamp

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import java.util.regex.Pattern

/** Each invocation keeps its alias, including messages sent by background tasks. */
class CommandAliasAudience(
    private val delegate: Audience,
    commandRoot: String,
) : Audience {
    private val localCommand = "/$commandRoot"

    override fun pointers() = delegate.pointers()
    // Only sendMessage(Component) exists in both Adventure 4 and 5 (Paper 26 ships 5).
    override fun sendMessage(message: Component) = delegate.sendMessage(render(message))

    private fun render(message: Component): Component = actions(message.replaceText {
        it.match(COMMAND_REFERENCE).replacement { _, builder -> builder.content(localCommand) }
    })

    private fun actions(message: Component): Component {
        var result = message.children(message.children().map(::actions))
        message.clickEvent()?.let { click ->
            val action = click.action()
            val text = if (action == RUN_COMMAND || action == SUGGEST_COMMAND) commandText(click) else null
            if (text != null) {
                val value = COMMAND_ACTION.matcher(text).let { match ->
                    if (match.find()) localCommand + text.substring(match.end()) else text
                }
                result = result.clickEvent(if (action == RUN_COMMAND) ClickEvent.runCommand(value) else ClickEvent.suggestCommand(value))
            }
        }
        (message.hoverEvent()?.value() as? Component)?.let { hover ->
            result = result.hoverEvent(HoverEvent.showText(render(hover)))
        }
        return result
    }

    private companion object {
        // Taken from the factories, whose signatures match in Adventure 4 and 5; the
        // Action constants and ClickEvent.value() do not.
        val RUN_COMMAND: Any = ClickEvent.runCommand("").action()
        val SUGGEST_COMMAND: Any = ClickEvent.suggestCommand("").action()

        /** Adventure 4: ClickEvent.value(). Adventure 5: ClickEvent.payload() as Payload.Text, then value(). */
        fun commandText(click: ClickEvent): String? = runCatching {
            ClickEvent::class.java.getMethod("value").invoke(click) as String
        }.recoverCatching {
            val payload = ClickEvent::class.java.getMethod("payload").invoke(click)
            Class.forName("net.kyori.adventure.text.event.ClickEvent\$Payload\$Text").getMethod("value").invoke(payload) as String
        }.getOrNull()

        val COMMAND_REFERENCE: Pattern = Pattern.compile("(?<![\\w:/])/pp(?=\\s|$|[.,!?;:)\\]])")
        val COMMAND_ACTION: Pattern = Pattern.compile("^/pp(?=\\s|$)")
    }
}
