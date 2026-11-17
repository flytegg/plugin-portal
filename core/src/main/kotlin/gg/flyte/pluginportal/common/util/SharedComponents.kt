package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.commands.lamp.fromArgument
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.Plugin
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor

object SharedComponents {

    val DISCORD_COMPONENT = Component.text("Discord", NamedTextColor.AQUA)
        .showOnHover("Click here to join our Discord", NamedTextColor.AQUA)
        .clickEvent(ClickEvent.openUrl("https://flyte.gg/discord"))
        .hyperlink()

    /** The tag the other result rows use: the change is on disk and loads at the next restart. */
    val RESTART_TO_APPLY: Component = Component.text(" (restart to apply)", NamedTextColor.YELLOW)

    /** `[SUCCESS]: Installed LuckPerms 5.5.0 from Modrinth (restart to apply)` */
    fun successfullyInstalledPlugin(pluginName: String, version: String?, platform: MarketplacePlatform, restart: Boolean = true): Component {
        val message = status(Status.SUCCESS, "Installed ").append(textPrimary(pluginName))
            .append(textSecondary("${version?.let { " $it" } ?: ""} from ${platform.displayName}"))
        return (if (restart) message.append(RESTART_TO_APPLY) else message).boxed()
    }

    /** `[SUCCESS]: Updated PlaceholderAPI 2.11.5 → 2.11.6 (restart to apply)`, coloured like /pp list. An update keeps its marketplace. */
    fun successfullyUpdatedPlugin(
        pluginName: String,
        previousVersion: String,
        installedVersion: String,
    ) = status(Status.SUCCESS, "Updated ").append(textPrimary(pluginName))
        .append(Component.text(" $previousVersion", NamedTextColor.RED)).append(textDark(" → "))
        .append(Component.text(installedVersion, NamedTextColor.GREEN))
        .append(RESTART_TO_APPLY)
        .boxed()

    /** `[SUCCESS]: Uninstalled LuckPerms (restart to apply)`; no tag when the server never loaded it. */
    fun successfullyUninstalledPlugin(pluginName: String, restart: Boolean = true): Component {
        val message = status(Status.SUCCESS, "Uninstalled ").append(textPrimary(pluginName))
        return (if (restart) message.append(RESTART_TO_APPLY) else message).boxed()
    }

    fun getUpdateBeforeAndAfterComponent(plugin: LocalPlugin, new: Plugin) = Component.text(
        "(",
        NamedTextColor.DARK_GRAY
    )
        .append(Component.text(plugin.version, NamedTextColor.RED))
        .append(Component.text(" → ", NamedTextColor.DARK_GRAY))
        .append(Component.text(plugin.targetUpdateVersion(new)?.versionNumber ?: "", NamedTextColor.GREEN))
        .append(Component.text(")", NamedTextColor.DARK_GRAY))

    private fun getInstallButton(name: String, id: String, platform: MarketplacePlatform, installed: Boolean): Component {
        val install = if (installed) "uninstall" else "install"
        val color = if (installed) NamedTextColor.RED else NamedTextColor.AQUA

        return button(install.capitaliseFirst(),
            "",
            "/pp $install \"$id\"${if (installed) "" else platform.fromArgument()} --byId", // no platform for uninstall
            color)
            .showOnHover("Click here to $install $name", color)
    }

    fun getInstallButton(plugin: LocalPlugin, installed: Boolean) =
        getInstallButton(plugin.name, plugin.platformId, plugin.platform, installed)

    fun getInstallButton(plugin: Plugin, installed: Boolean): Component {
        val platform = plugin.platforms.bestDownloadable
            ?: return textDark("[")
                .append(Component.text("Unavailable", NamedTextColor.GRAY))
                .appendDark("]")
                .showOnHover("No enabled downloadable platform is available for ${plugin.name}", NamedTextColor.GRAY)

        return getInstallButton(plugin.name, platform.platformId, platform.platform, installed)
    }

    fun getUpdateButton(plugin: LocalPlugin): TextComponent {
        if (plugin.isUpToDate) return getUpToDateButton(plugin)
        val marketplace = MarketplacePluginCache.getCachedPluginById(plugin.platform, plugin.platformId) ?: return getUpToDateButton(plugin)
        return button("Update",
            getUpdateBeforeAndAfterComponent(plugin, marketplace).append(
                Component.text(
                    "\nClick here to update ${plugin.name}",
                    NamedTextColor.GRAY
                )
            ),
            "/pp update \"${plugin.platformId}\" --byId",
            NamedTextColor.AQUA)
    }

    private fun getUpToDateButton(plugin: LocalPlugin) = button(
        "Up to date",
        Component.text("(", NamedTextColor.DARK_GRAY)
            .append(Component.text(plugin.version, NamedTextColor.GREEN))
            .append(Component.text(")", NamedTextColor.DARK_GRAY))
            .append(
                Component.text(
                    "\nThis plugin is already up to date. Click here to force an update anyway.",
                    NamedTextColor.GRAY
                )
            ),
        "/pp update \"${plugin.platformId}\" --byId --ignoreOutdated",
        NamedTextColor.GRAY)

    private fun button(buttonName: String, hoverText: TextComponent, clickSuggest: String, color: NamedTextColor) = textDark("[")
        .append(Component.text(buttonName, color)).appendDark("]")
        .hoverEvent(HoverEvent.showText(Component.text("", color).append(hoverText)))
        .suggestCommand(clickSuggest)

    private fun button(buttonName: String, hoverText: String, clickSuggest: String, color: NamedTextColor) =
        button(buttonName, Component.text(hoverText, color), clickSuggest, color)
}
