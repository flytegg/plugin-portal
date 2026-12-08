package gg.flyte.pluginportal.common.chat

import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.JoinConfiguration
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor.*

/**
 * What the first start found: [tracked] of the owner's plugins Plugin Portal now tracks, [unrecognized] it
 * doesn't know, and [updates] tracked plugins with an update (null when it could not check).
 */
data class OnboardingSummary(val tracked: Int, val unrecognized: Int, val updates: Int?) {
    val total: Int get() = tracked + unrecognized
}

private fun plugins(n: Int) = if (n == 1) "plugin" else "plugins"

/** The recognition sentence. The console names Plugin Portal; chat is already its message and must fit one line. */
private fun recognizedLine(s: OnboardingSummary, chat: Boolean = false): String {
    val who = if (chat) "" else "Plugin Portal "
    val sentence = when {
        s.tracked == 0 -> "${who}didn't recognize any of your ${s.total} ${plugins(s.total)}."
        s.unrecognized == 0 -> if (s.total == 1) "${who}recognized your plugin." else "${who}recognized all ${s.total} of your plugins."
        chat -> "recognized ${s.tracked} of your ${s.total} plugins. ${s.unrecognized} ${if (s.unrecognized == 1) "is" else "are"} unknown."
        else -> "${who}recognized ${s.tracked} of your ${s.total} plugins. ${s.unrecognized} ${if (s.unrecognized == 1) "wasn't" else "weren't"} recognized."
    }
    return sentence.replaceFirstChar(Char::uppercase)
}

/** The console lines, with full commands. Empty when the plugins folder has no plugins of the owner's. */
fun onboardingLines(s: OnboardingSummary, command: String, premium: Boolean): List<String> {
    if (s.total == 0) return emptyList()
    val second = when {
        s.tracked == 0 -> "Install plugins with $command install <name> to have Plugin Portal update them."
        s.updates == null -> null
        s.updates > 0 -> MarketplacePluginCache.pluginUpdateNotice(s.updates, command, premium)?.first
        else -> "${if (s.tracked == 1) "It is" else "They are all"} up to date. Run $command list to see ${if (s.tracked == 1) "it" else "them"}."
    }
    return listOfNotNull(recognizedLine(s), second)
}

/** The chat version for operators: the same facts in the [INFO]/[UPDATE] house style, boxed. Null when there is nothing to say. */
fun onboardingNotice(s: OnboardingSummary, command: String, premium: Boolean): Component? =
    onboardingNoticeLines(s, command, premium).takeIf { it.isNotEmpty() }?.let { Component.join(JoinConfiguration.newlines(), it).boxed() }

/** The notice's lines, with buttons that fill in each command. */
fun onboardingNoticeLines(s: OnboardingSummary, command: String, premium: Boolean): List<Component> {
    if (s.total == 0) return emptyList()
    val lines = mutableListOf<Component>(status(Status.INFO, recognizedLine(s, chat = true)))
    when {
        s.tracked == 0 -> lines += Component.empty()
            .append(text("[INFO]: ", GRAY))
            .append(text("Install plugins with ", GRAY))
            .append(button("$command install", "$command install ", "Fill in the install command."))
        s.updates == null -> Unit
        s.updates > 0 -> lines += Component.empty()
            .append(text("[UPDATE]: ", YELLOW))
            .append(text(when { s.tracked == 1 -> "It has an update.  "; s.updates == 1 -> "1 has an update.  "; else -> "${s.updates} have updates.  " }, GRAY))
            .append(button("[Show]", "$command list --outdated", "List the plugins with an update."))
            .append(if (premium) text("  ").append(button("[Update all]", "$command updateAll", "Fill in the command that updates them.")) else Component.empty())
        else -> lines += Component.empty()
            .append(text("[INFO]: ", GRAY))
            .append(text(if (s.tracked == 1) "It is up to date.  " else "They are all up to date.  ", GRAY))
            .append(button("[List]", "$command list", "List the plugins Plugin Portal tracks."))
    }
    return lines
}

private fun button(label: String, command: String, hover: String): Component = text(label, AQUA)
    .clickEvent(ClickEvent.suggestCommand(command))
    .hoverEvent(HoverEvent.showText(text(hover, GRAY)))
