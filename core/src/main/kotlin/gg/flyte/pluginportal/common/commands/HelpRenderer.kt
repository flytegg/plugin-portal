package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.*
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent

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
        title(help),
        textSecondary("Run ").append(
            textPrimary("/pp help ${help.name}")
                .clickEvent(ClickEvent.runCommand("/pp help ${help.name}"))
                .hoverEvent(HoverEvent.showText(textDark("Click to show options")))
        ).append(textSecondary(" for options.")),
    )

    private fun chatCommand(help: CommandHelp): Component {
        val shown = help.common.take(SHOWN_OPTIONS)
        val folded = help.common.drop(SHOWN_OPTIONS) + help.advanced
        val result = mutableListOf<Component>(title(help), textSecondary(help.summary))
        if (shown.isNotEmpty() || folded.isNotEmpty() || help.notes.isNotEmpty()) result += Component.empty()
        shown.forEach { option ->
            val hover = listOf(optionText(option)) + wrap(option.note).map(::textSecondary) + textDark("Click to fill in")
            result += textSecondary("  ").append(optionText(option)).append(textSecondary("  ${option.text}"))
                .clickEvent(ClickEvent.suggestCommand(help.suggestion(option)))
                .hoverEvent(HoverEvent.showText(lines(*hover.toTypedArray())))
        }
        val extras = mutableListOf<Component>()
        if (folded.isNotEmpty()) {
            val hover = folded.flatMap { option ->
                listOf(optionText(option).append(textSecondary("  ${option.text}"))) + wrap(option.note).map { textDark("  $it") }
            }
            extras += textDark("+ ${folded.size} advanced option${if (folded.size == 1) "" else "s"}")
                .hoverEvent(HoverEvent.showText(lines(*hover.toTypedArray())))
        }
        if (help.notes.isNotEmpty()) {
            val hover = help.notes.flatMap { note ->
                wrap(note).mapIndexed { index, line -> textDark(if (index == 0) "• " else "  ").append(textSecondary(line)) }
            }
            extras += textDark("ⓘ Notes").hoverEvent(HoverEvent.showText(lines(*hover.toTypedArray())))
        }
        if (extras.isNotEmpty()) result += extras.fold(textDark("  ") as Component) { line, part ->
            if (line.children().isEmpty()) line.append(part) else line.append(textDark("    ")).append(part)
        }
        help.example?.let { example ->
            result += Component.empty()
            result += textDark("Example  ").append(
                textPrimary("/pp $example")
                    .clickEvent(ClickEvent.suggestCommand("/pp $example"))
                    .hoverEvent(HoverEvent.showText(textDark("Click to fill in")))
            )
        }
        return lines(*result.toTypedArray())
    }

    private fun consoleCommand(help: CommandHelp): Component {
        val result = mutableListOf<Component>(textPrimary(help.title).bold(), textSecondary(help.summary))
        val width = help.options.maxOfOrNull { it.usage.length } ?: 0
        fun section(name: String, options: List<HelpOption>) {
            if (options.isEmpty()) return
            result += Component.empty()
            result += textSecondary(name)
            options.forEach { option ->
                val padding = " ".repeat(width - option.usage.length + 2)
                result += textSecondary("  ").append(optionText(option)).append(textSecondary(padding + option.text))
                option.note?.let { result += textDark(" ".repeat(width + 4) + it) }
            }
        }
        section("Options", help.common)
        section("Advanced options", help.advanced)
        if (help.notes.isNotEmpty()) {
            result += Component.empty()
            result += textSecondary("Notes")
            help.notes.forEach { result += textDark("  - ").append(textSecondary(it)) }
        }
        help.example?.let {
            result += Component.empty()
            result += textSecondary("Example: ").append(textPrimary("/pp $it"))
        }
        return lines(*result.toTypedArray())
    }

    private fun chatOverview(page: Int, topics: List<CommandHelp>): Component {
        val result = mutableListOf(header(page), Component.empty())
        topics.forEach { help ->
            val hover = lines(
                textPrimary(help.title),
                textSecondary(help.summary),
                textDark("Click to fill in. /pp help ${help.name} for options."),
            )
            result += textPrimary(help.shortTitle)
                .clickEvent(ClickEvent.suggestCommand(help.suggestion))
                .hoverEvent(HoverEvent.showText(hover))
                .append(textSecondary("  ${help.brief}"))
        }
        result += Component.empty()
        result += pageButton("‹ Prev", page - 1)
            .append(textDark("    "))
            .append(pageButton("Next ›", page + 1))
            .append(textDark("    "))
            .append(textPrimary("Docs")
                .clickEvent(ClickEvent.openUrl(DOCS_URL))
                .hoverEvent(HoverEvent.showText(textDark("Open the command reference"))))
        return lines(*result.toTypedArray())
    }

    private fun consoleOverview(page: Int, topics: List<CommandHelp>): Component {
        val width = topics.maxOfOrNull { it.shortTitle.length } ?: 0
        val result = mutableListOf(header(page))
        topics.forEach { help ->
            result += textSecondary("  ").append(textPrimary(help.shortTitle))
                .append(textSecondary(" ".repeat(width - help.shortTitle.length + 2) + help.brief))
        }
        result += Component.empty()
        var footer = textSecondary("Command help: /pp help <command>")
        if (page < helpPages.size) footer = footer.append(textSecondary("   Next page: /pp help ${page + 1}"))
        result += footer
        result += textSecondary("Docs: $DOCS_URL")
        return lines(*result.toTypedArray())
    }

    private fun header(page: Int): Component = Component.empty()
        .append(textPrimary("Plugin Portal").bold())
        .append(textDark(" · "))
        .append(textSecondary(helpPages[page - 1].first))
        .append(textDark("  $page/${helpPages.size}"))

    private fun pageButton(label: String, target: Int): Component =
        if (target !in 1..helpPages.size) textDark(label)
        else textPrimary(label)
            .clickEvent(ClickEvent.runCommand("/pp help $target"))
            .hoverEvent(HoverEvent.showText(textDark("Page $target")))

    private fun title(help: CommandHelp): Component = textPrimary(help.title).bold()
        .clickEvent(ClickEvent.suggestCommand(help.suggestion))
        .hoverEvent(HoverEvent.showText(textDark("Click to fill in")))

    private fun optionText(option: HelpOption): Component {
        val flag: Component = textPrimary(option.flag)
        return if (option.value == null) flag else flag.append(textDark(" ${option.value}"))
    }

    /** Hover text does not wrap, so break long notes at word boundaries. */
    private fun wrap(text: String?, width: Int = 48): List<String> = text?.split(' ')?.fold(mutableListOf<String>()) { lines, word ->
        if (lines.isEmpty() || lines.last().length + 1 + word.length > width) lines += word
        else lines[lines.lastIndex] = lines.last() + " " + word
        lines
    } ?: emptyList()

    /** Joins under an unstyled parent, so one line's bold or colour never leaks into the next. */
    private fun lines(vararg parts: Component): Component =
        Component.join(JoinConfiguration.newlines(), *parts)
}
