package gg.flyte.pluginportal.plugin.commands

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.util.SharedComponents
import gg.flyte.pluginportal.plugin.commands.lamp.PluginJarFilesSuggestionProvider
import gg.flyte.pluginportal.plugin.commands.lamp.SafeFileName
import io.papermc.hangar.scanner.HangarJarScanner
import io.papermc.hangar.scanner.model.Severity
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Named
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.SuggestWith
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import java.io.File

@Command("pp", "pluginportal", "ppm")
class ScanSubCommand {

    @RequiresAuth
    @Subcommand("scan")
    @CommandPermission("pluginportal.manage.scan")
    fun scanCommand(audience: Audience, @Named("file")  @SuggestWith(PluginJarFilesSuggestionProvider ::class) @SafeFileName pluginFileName: String) {
        val pluginFile = runCatching { File(Constants.INSTALL_DIRECTORY, pluginFileName) }.getOrNull()

        if (pluginFile == null) {
            audience.sendFailure("Can't scan $pluginFileName: the file does not exist.")
            return
        }

        val alerts = HangarJarScanner().scanJar(pluginFile.inputStream(), pluginFile.name).results
            .filter { result -> result.severity().ordinal <= Severity.MEDIUM.ordinal }

        if (alerts.isEmpty())
            return audience.sendSuccess("Scanned $pluginFileName. No issues found.")

        val result = mutableListOf<Component>(
            title("${alerts.size} ${if (alerts.size == 1) "finding" else "findings"} in $pluginFileName"),
            body("Most plugins have some. Read each one; ask on Discord if unsure."),
        )
        alerts.forEach { alert ->
            result += line(meta("${alert.severity().name.lowercase()}  "), body(alert.message()))
                .hoverEvent(HoverEvent.showText(hoverText(alert.format())))
        }
        result += line(body("Get help on "), SharedComponents.DISCORD_COMPONENT, body("."))
        return audience.sendMessage(lines(result))

    }
}
