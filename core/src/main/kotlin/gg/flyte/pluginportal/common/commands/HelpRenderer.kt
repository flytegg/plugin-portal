package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.*
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor.AQUA

/**
 * Renders [CommandHelp] for chat (hover and click) or the console (plain indented lines).
 * Text always says `/pp`; CommandAliasAudience swaps in the root the sender typed.
 */
object HelpRenderer {
    const val DOCS_URL = "https://pluginportal.link/docs/reference/commands"
    private const val SHOWN_OPTIONS = 5

    fun command(help: CommandHelp, console: Boolean): Component =
        if (console) consoleCommand(help) else chatCommand(help)

    fun overview(page: Int, topics: List<CommandHelp>, console: Boolean): Component =
        if (console) consoleOverview(page, topics) else chatOverview(page, topics)

    /** Shown after a parser error: the required form and where to find the rest. */
    fun usage(help: CommandHelp): Component = lines(
        line(body("Usage "), value(help.title).clickEvent(ClickEvent.suggestCommand(help.suggestion))
            .hoverEvent(HoverEvent.showText(lines(body("Fill in this command."), meta(help.suggestion))))),
        line(body("Run "), action("/pp help ${help.name}", "Show every option for ${help.title}.", "/pp help ${help.name}", run = true),
            body(" for options.")),
    )

    private fun chatCommand(help: CommandHelp): Component {
        val shown = help.common.take(SHOWN_OPTIONS)
        val folded = help.common.drop(SHOWN_OPTIONS) + help.advanced
        val result = mutableListOf<Component>(title(help), body(help.summary))
        if (shown.isNotEmpty() || folded.isNotEmpty() || help.notes.isNotEmpty()) result += Component.empty()
        shown.forEach { option ->
            val hover = listOf(optionText(option)) + wrap(option.note).map(::body) + meta("Click to fill in ${help.suggestion(option)}")
            result += line(body("  "), optionText(option), body("  ${option.text}"))
                .clickEvent(ClickEvent.suggestCommand(help.suggestion(option)))
                .hoverEvent(HoverEvent.showText(lines(*hover.toTypedArray())))
        }
        val extras = mutableListOf<Component>()
        if (folded.isNotEmpty()) {
            val hover = folded.flatMap { option ->
                listOf(line(optionText(option), body("  ${option.text}"))) + wrap(option.note).map { meta("  $it") }
            }
            extras += meta("+ ${folded.size} advanced option${if (folded.size == 1) "" else "s"}")
                .hoverEvent(HoverEvent.showText(lines(*hover.toTypedArray())))
        }
        if (help.notes.isNotEmpty()) {
            val hover = help.notes.flatMap { note ->
                wrap(note).mapIndexed { index, text -> line(meta(if (index == 0) "• " else "  "), body(text)) }
            }
            extras += meta("Notes").hoverEvent(HoverEvent.showText(lines(*hover.toTypedArray())))
        }
        if (extras.isNotEmpty()) result += line(meta("  "), Component.join(JoinConfiguration.separator(meta("    ")), extras))
        help.example?.let { example ->
            result += Component.empty()
            result += line(meta("Example  "), action("/pp $example", "Fill in this example.", "/pp $example"))
        }
        return lines(*result.toTypedArray())
    }

    private fun consoleCommand(help: CommandHelp): Component {
        val result = mutableListOf<Component>(title(help.title), body(help.summary))
        val width = help.options.maxOfOrNull { it.usage.length } ?: 0
        fun section(name: String, options: List<HelpOption>) {
            if (options.isEmpty()) return
            result += Component.empty()
            result += body(name)
            options.forEach { option ->
                val padding = " ".repeat(width - option.usage.length + 2)
                result += line(body("  "), optionText(option), body(padding + option.text))
                option.note?.let { result += meta(" ".repeat(width + 4) + it) }
            }
        }
        section("Options", help.common)
        section("Advanced options", help.advanced)
        if (help.notes.isNotEmpty()) {
            result += Component.empty()
            result += body("Notes")
            help.notes.forEach { result += body("  $it") }
        }
        help.example?.let {
            result += Component.empty()
            result += line(body("Example: "), text("/pp $it", AQUA))
        }
        return lines(*result.toTypedArray())
    }

    private fun chatOverview(page: Int, topics: List<CommandHelp>): Component {
        val result = mutableListOf(header(page), Component.empty())
        topics.forEach { help ->
            val hover = lines(
                value(help.title),
                body(help.summary),
                meta("Click to fill in ${help.suggestion}"),
                meta("/pp help ${help.name} shows its options."),
            )
            result += line(
                text(help.shortTitle, AQUA)
                    .clickEvent(ClickEvent.suggestCommand(help.suggestion))
                    .hoverEvent(HoverEvent.showText(hover)),
                body("  ${help.brief}"),
            )
        }
        result += Component.empty()
        result += line(
            pageButton("‹ Previous", page - 1), meta("    "),
            pageButton("Next ›", page + 1), meta("    "),
            link("Docs", "Open the command reference in your browser.", DOCS_URL),
        )
        return lines(*result.toTypedArray())
    }

    private fun consoleOverview(page: Int, topics: List<CommandHelp>): Component {
        val width = topics.maxOfOrNull { it.shortTitle.length } ?: 0
        val result = mutableListOf(header(page))
        topics.forEach { help ->
            result += line(body("  "), text(help.shortTitle, AQUA), body(" ".repeat(width - help.shortTitle.length + 2) + help.brief))
        }
        result += Component.empty()
        result += body("Command help: /pp help <command>" + if (page < helpPages.size) "   Next page: /pp help ${page + 1}" else "")
        result += body("Docs: $DOCS_URL")
        return lines(*result.toTypedArray())
    }

    private fun header(page: Int): Component =
        line(title("Plugin Portal"), meta(" · "), body(helpPages[page - 1].first), meta("  $page/${helpPages.size}"))

    private fun pageButton(label: String, target: Int): Component =
        if (target !in 1..helpPages.size) meta(label)
        else action(label, "Show help page $target.", "/pp help $target", run = true)

    private fun title(help: CommandHelp): Component = title(help.title)
        .clickEvent(ClickEvent.suggestCommand(help.suggestion))
        .hoverEvent(HoverEvent.showText(lines(body("Fill in this command."), meta(help.suggestion))))

    private fun optionText(option: HelpOption): Component {
        val flag = text(option.flag, AQUA)
        return if (option.value == null) flag else line(flag, meta(" ${option.value}"))
    }
}
