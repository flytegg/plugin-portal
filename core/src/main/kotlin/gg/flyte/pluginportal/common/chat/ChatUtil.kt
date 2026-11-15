package gg.flyte.pluginportal.common.chat

import gg.flyte.pluginportal.common.commands.lamp.fromArgument
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.PlatformPlugin
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.util.format
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.ComponentLike
import net.kyori.adventure.text.JoinConfiguration
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.NamedTextColor.*
import net.kyori.adventure.text.format.TextDecoration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import kotlin.jvm.optionals.getOrDefault

/*
 * One chat style for every message. Colour has meaning:
 * body text gray, names and values white, aqua only for things you can click,
 * dark gray for secondary facts, yellow only for "update available".
 * Red and green appear only in status symbols and version arrows. Bold is only for a block's title line.
 */

/** Body text. */
fun body(text: String): TextComponent = text(text, GRAY)

/** Plugin names, versions and other values. */
fun value(text: String): TextComponent = text(text, WHITE)

/** Secondary facts: marketplace, dates, hints. */
fun meta(text: String): TextComponent = text(text, DARK_GRAY)

/** The first line of a multi-line block. The only bold text. */
fun title(text: String): TextComponent = text(text, WHITE, TextDecoration.BOLD)

/** An old → new version change. */
fun versionChange(from: String, to: String): Component = line(text(from, RED), meta(" → "), text(to, GREEN))

/**
 * Clickable text. The label names the action; the hover says what happens and shows the command.
 * Suggest fills the command in for the player to confirm; [run] runs it on click.
 */
fun action(label: String, does: String, command: String, run: Boolean = false): TextComponent = text(label, AQUA)
    .clickEvent(if (run) ClickEvent.runCommand(command) else ClickEvent.suggestCommand(command))
    .hoverEvent(HoverEvent.showText(if (command.usesInternalId()) body(does) else lines(body(does), meta(command))))

/** Commands that name a plugin by marketplace ID read as noise in a hover; the click still fills them in. */
private fun String.usesInternalId() = " --byId" in this

/** A clickable web link. */
fun link(label: String, does: String, url: String): TextComponent = text(label, AQUA)
    .clickEvent(ClickEvent.openUrl(url))
    .hoverEvent(HoverEvent.showText(lines(body(does), meta(url))))

/** Players get a named [action]; the console, which cannot click, gets the full command to copy. */
fun Audience.action(label: String, does: String, command: String, run: Boolean = false): Component =
    if (isConsole()) text(command, AQUA) else gg.flyte.pluginportal.common.chat.action(label, does, command, run)

/** Joins parts under an unstyled parent, so no part's colour or bold leaks into the next. */
// Component.join, not a builder: TextComponent.Builder#build changed its return type in Adventure 5.1.
fun line(vararg parts: ComponentLike): Component = Component.join(JoinConfiguration.noSeparators(), *parts)

/** One component per line, joined under an unstyled parent. */
fun lines(vararg parts: ComponentLike): Component = Component.join(JoinConfiguration.newlines(), *parts)
fun lines(parts: List<ComponentLike>): Component = Component.join(JoinConfiguration.newlines(), parts)

private val DATE_FORMAT = ThreadLocal.withInitial {
    SimpleDateFormat("MMM d, yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
}

/** Hover text does not wrap, so break long text at word boundaries. */
fun wrap(text: String?, width: Int = 48): List<String> = text?.split(' ')?.fold(mutableListOf<String>()) { result, word ->
    if (result.isEmpty() || result.last().length + 1 + word.length > width) result += word
    else result[result.lastIndex] = result.last() + " " + word
    result
} ?: emptyList()

/** Gray hover text, wrapped. */
fun hoverText(text: String): Component = lines(wrap(text).map(::body))

/** Dates as people write them: "Oct 9, 2025". */
fun Date.human(): String = DATE_FORMAT.get().format(this)

/** Players see a coloured symbol; the console sees a word prefix for failures and warnings. */
enum class Status(val symbol: String?, val color: NamedTextColor, val consolePrefix: String) {
    SUCCESS("✔", GREEN, ""),
    FAILURE("✖", RED, "Error: "),
    WARNING("⚠", GOLD, "Warning: "),
    INFO(null, GRAY, ""),
}

/** An outcome sentence. Only the symbol is coloured. */
fun Audience.status(status: Status, message: ComponentLike): Component = when {
    isConsole() -> line(body(status.consolePrefix), message)
    status.symbol == null -> line(message)
    else -> line(text(status.symbol + " ", status.color), message)
}

fun Audience.status(status: Status, message: String): Component = status(status, body(message))

/** Sends the outcome, then each next step on its own line. */
fun Audience.send(status: Status, message: ComponentLike, vararg next: ComponentLike) =
    sendMessage(lines(listOf(status(status, message)) + next))

fun Audience.sendFailure(msg: String, vararg next: ComponentLike) = send(Status.FAILURE, body(msg), *next)
fun Audience.sendWarning(msg: String, vararg next: ComponentLike) = send(Status.WARNING, body(msg), *next)
fun Audience.sendInfo(msg: String, vararg next: ComponentLike) = send(Status.INFO, body(msg), *next)
fun Audience.sendSuccess(msg: String, vararg next: ComponentLike) = send(Status.SUCCESS, body(msg), *next)

/** A reason written as a sentence ("Plugin exceeds the limit.") as a clause for "Can't X: reason." */
fun String.asReason(): String = trim().trimEnd('.').let { if (it.length > 1 && it[1].isLowerCase()) it.replaceFirstChar(Char::lowercaseChar) else it }

/** A short gray line saying a restart is needed. */
fun restartNote(what: String = "load it"): Component = body("Restart the server to $what.")

/**
 * A next step for a refusal. Players click [label] to fill in [command];
 * the console reads [lead] and the command to copy.
 */
fun Audience.nextStep(lead: String, label: String, does: String, command: String): Component =
    if (isConsole()) line(body("$lead "), text(command, AQUA))
    else action(label, does, command)

/** Present on progress lines that a result line follows. */
fun progress(action: String, target: String): Component = line(body("$action "), value(target), body("…"))

fun Audience.isConsole() = get(Identity.UUID).isEmpty && "CONSOLE" == get(Identity.NAME).getOrDefault("")

/** Lists marketplace matches to choose from. [pageCommand] repeats the original command for page buttons. */
fun sendPluginListMessage(
    audience: Audience,
    message: String,
    plugins: List<Plugin>,
    command: String,
    commandSuffix: String = "",
    page: Int? = null,
    pageCommand: String = "/pp $command",
) {
    val console = audience.isConsole()
    val verb = command.replaceFirstChar(Char::uppercaseChar)
    val duplicateNames = plugins.groupingBy { it.name.lowercase() }.eachCount().filterValues { it > 1 }.keys
    val rows = plugins.mapNotNull { plugin ->
        val author = plugin.platforms.best?.author?.takeIf { plugin.name.lowercase() in duplicateNames }
        val choices = plugin.platforms.asList().filter { Config.isDownloadPlatformEnabled(it.platform) }
        fun commandFor(entry: PlatformPlugin) =
            "/pp $command \"${entry.platformId}\"${entry.platform.fromArgument()}$commandSuffix --byId"
        if (console) {
            val row = lines(listOf(line(value(plugin.name), meta("  ${plugin.totalDownloads.format()} downloads"))) +
                choices.map { body("  ${commandFor(it)}") })
            return@mapNotNull message to { row }
        }
        val best = plugin.platforms.bestDownloadable ?: return@mapNotNull null
        message to {
            val hover = lines(value(plugin.name), body(plugin.sanitisedDescription ?: "No description."), meta(commandFor(best)))
            val name = value(plugin.name.shortenToLine(110)).clickEvent(ClickEvent.suggestCommand(commandFor(best)))
                .hoverEvent(HoverEvent.showText(hover))
            val actions = choices.map { entry ->
                val label = if (choices.size == 1) verb else entry.platform.displayName
                action(label, "$verb ${plugin.name} from ${entry.platform.displayName}.", commandFor(entry))
            }
            line(name, *listOfNotNull(author?.let { body(" by $it") }).toTypedArray(), body("  ${plugin.totalDownloads.format()} downloads  "),
                Component.join(JoinConfiguration.separator(Component.text("  ")), actions))
        }
    }
    sendPagedRows(audience, rows, page, false, pageCommand)
}

/** Quotes a command argument so page buttons can rerun the command. */
fun String.quotedArgument() = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

fun sendPluginSearchResultsMessage(audience: Audience, query: String, plugins: List<Plugin>, page: Int? = null, full: Boolean = false, command: String = "/pp search") {
    val duplicateNames = plugins
        .groupingBy { it.name.lowercase() }
        .eachCount()
        .filterValues { it > 1 }
        .keys

    val rows = plugins.mapNotNull { plugin ->
        val viewPlatform = plugin.platforms.best ?: return@mapNotNull null
        val installPlatform = plugin.platforms.bestDownloadable
        val platformSummary = plugin.platforms.available.joinToString(", ") { it.displayName }
        val viewCommand = "/pp view \"${viewPlatform.platformId}\"${viewPlatform.platform.fromArgument()} --byId"
        val installCommand = installPlatform?.let { "/pp install \"${it.platformId}\"${it.platform.fromArgument()} --byId" }

        if (audience.isConsole()) {
            val row = lines(listOfNotNull(
                line(value(plugin.name), meta("  $platformSummary")),
                body("  $viewCommand"),
                installCommand?.let { body("  $it") },
            ))
            return@mapNotNull "Search results for \"$query\"" to { row }
        }

        val hover = lines(
            value(plugin.name),
            body(plugin.sanitisedDescription ?: "No description."),
            meta("${plugin.totalDownloads.format()} downloads · $platformSummary"),
        )
        val parts = mutableListOf<ComponentLike>(value(plugin.name).hoverEvent(HoverEvent.showText(hover)))
        if (plugin.name.lowercase() in duplicateNames) {
            parts += meta("  ${viewPlatform.platform.displayName} ${viewPlatform.platformId}")
        }
        parts += body("  ${plugin.totalDownloads.format()} downloads  ")
        parts += action("View", "Show details for ${plugin.name}.", viewCommand)
        if (installPlatform != null && installCommand != null) {
            parts += Component.text("  ")
            parts += action("Install", "Install ${plugin.name} from ${installPlatform.platform.displayName}.", installCommand)
        }
        "Search results for \"$query\"" to { line(*parts.toTypedArray()) }
    }
    sendPagedRows(audience, rows, page, full, command)
}

/** Tracked plugins to choose from when a name matches several. */
fun sendLocalPluginListMessage(audience: Audience, message: String, plugins: List<LocalPlugin>, command: String, commandSuffix: String = "") {
    val verb = command.replaceFirstChar(Char::uppercaseChar)
    val rows = plugins.map { plugin ->
        val run = "/pp $command \"${plugin.platformId}\"$commandSuffix --byId"
        message to {
            line(value(plugin.name), meta("  ${plugin.version}  ${plugin.platform.displayName}  "),
                audience.action(verb, "$verb ${plugin.name} from ${plugin.platform.displayName}.", run))
        }
    }
    sendPagedRows(audience, rows, null, true, "/pp $command")
}

private const val MAX_LINE_LENGTH = 320

/** Cuts text so that, after [pixelsAlreadyInLine], the line still fits the default chat width. */
fun String.shortenToLine(pixelsAlreadyInLine: Int, bold: Boolean = false) =
    if (pixelsAlreadyInLine + pixelLength(bold) <= MAX_LINE_LENGTH) this
    else AtomicInteger(0).let { i -> takeWhile { i.addAndGet(it.pixelLength(bold)) <= MAX_LINE_LENGTH - pixelsAlreadyInLine - 3 } } + "…"

fun Char.pixelLength(bold: Boolean = false) =
    DefaultFontInfo.getDefaultFontInfo(this).let { if (bold) it.getBoldLength() else it.length }

fun String.pixelLength(bold: Boolean = false) = sumOf { it.pixelLength(bold) }

/** Paginate chat output; console output stays complete unless a page is requested. */
fun sendPagedRows(
    audience: Audience,
    rows: List<Pair<String, () -> Component>>,
    page: Int?,
    full: Boolean,
    command: String,
) {
    val pageSize = 8
    val pages = maxOf(1, (rows.size + pageSize - 1) / pageSize)
    val selectedPage = page ?: 1
    if (selectedPage !in 1..pages) return audience.sendFailure("There is no page $selectedPage. Choose a page from 1 to $pages.")
    val paginated = !full && (!audience.isConsole() || page != null)
    val visible = if (paginated) rows.drop((selectedPage - 1) * pageSize).take(pageSize) else rows
    val result = mutableListOf<Component>()
    var section: String? = null
    for ((heading, render) in visible) {
        if (heading != section) {
            if (section != null) result += Component.empty()
            result += title(heading)
            section = heading
        }
        result += render()
    }
    if (paginated && pages > 1) {
        val footer = mutableListOf<ComponentLike>(body("Page $selectedPage of $pages"))
        if (selectedPage > 1) footer += listOf(Component.text("  "),
            audience.action("Previous", "Show page ${selectedPage - 1}.", "$command --page ${selectedPage - 1}", run = true))
        if (selectedPage < pages) footer += listOf(Component.text("  "),
            audience.action("Next", "Show page ${selectedPage + 1}.", "$command --page ${selectedPage + 1}", run = true))
        footer += meta("  or --full")
        result += line(*footer.toTypedArray())
    }
    audience.sendMessage(lines(result))
}
