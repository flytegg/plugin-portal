package gg.flyte.pluginportal.common.chat

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.JoinConfiguration
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor.*

/** Plugin updates shown by name before the rest fold into "+N more". */
private const val SHOWN_PLUGIN_UPDATES = 3

/**
 * The join notice: one [UPDATE] line per update with old → new versions and a button,
 * from the last background check, or the onboarding summary on the first start. Null when there is nothing to say.
 */
fun updateNotice(includePluginPortal: Boolean, includePlugins: Boolean): Component? {
    val lines = mutableListOf<Component>()
    if (includePluginPortal && PluginPortalBase.updateIsAvailable) {
        lines += updateLine("Plugin Portal", PluginPortalBase.plugin.description.version, PluginPortalBase.latestVersion,
            "[Review]", "/pp upgrade", "See what's new, then upgrade.")
    }
    val onboarding = gg.flyte.pluginportal.plugin.Onboarding.summary
    // The first start's summary already counts the updates; it replaces the per-plugin lines for this run.
    if (includePlugins && onboarding != null) {
        lines += onboardingNoticeLines(onboarding, "/pp", PluginPortalBase.info.hasPremiumEntitlement())
    } else if (includePlugins) {
        val configured = Config.getUpdateAllExclusions()
        val updates = LocalPluginCache.filter { it.name != PluginPortalBase.plugin.description.name }
            .mapNotNull { plugin -> MarketplacePluginCache.latestVersionFor(plugin)?.let { plugin to it } }
            .filter { (plugin, _) -> Config.updateAllExclusion(plugin, configured) == null }
            .sortedBy { (plugin, _) -> plugin.name.lowercase() }
        updates.take(SHOWN_PLUGIN_UPDATES).forEach { (plugin, version) ->
            lines += updateLine(plugin.name, plugin.version, version, "[Update]",
                "/pp update ${plugin.platformId.quotedArgument()} --byId", "Update ${plugin.name} to $version.")
        }
        val more = updates.size - SHOWN_PLUGIN_UPDATES
        if (more > 0) lines += Component.empty()
            .append(text("[UPDATE]: ", YELLOW))
            .append(text("+$more more  ", GRAY))
            .append(button("[Show]", "/pp list --outdated", "Show every plugin with an update."))
    }
    return if (lines.isEmpty()) null else Component.join(JoinConfiguration.newlines(), lines).boxed()
}

private fun updateLine(name: String, current: String, latest: String?, label: String, command: String, hover: String): Component =
    Component.empty()
        .append(text("[UPDATE]: ", YELLOW))
        .append(text("$name ", GRAY))
        .append(text(current, RED))
        .append(text(" → ", DARK_GRAY))
        .append(text(latest ?: "new version", GREEN))
        .append(text("  "))
        .append(button(label, command, hover))

private fun button(label: String, command: String, hover: String): Component = text(label, AQUA)
    .clickEvent(ClickEvent.suggestCommand(command))
    .hoverEvent(HoverEvent.showText(text(hover, GRAY)))
