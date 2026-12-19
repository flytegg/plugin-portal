package gg.flyte.pluginportal.plugin.commands.recognize

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.ReleaseChannelSuggestionProvider
import gg.flyte.pluginportal.common.managers.ServerTelemetryManager
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.plugin.PortalApplication
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Flag
import revxrsal.commands.annotation.Optional
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.SuggestWith
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class RecognizeAllSubCommand {

    private val logger get() = PortalApplication.runtime.logger
    private fun log(msg: String) = logger.info("[RECOGNIZE] $msg")
    private fun Audience.infoAndLog(msg: String) = sendInfo(msg).also { log(msg) }


    @EnabledCommand(Features.RECOGNISE)
    @RequiresAuth
    @Subcommand("recognizeAll")
    @CommandPermission("pluginportal.manage.recognize")
    fun recognizeAllCommand(
        audience: Audience,
        @Optional @Flag("channel") @SuggestWith(ReleaseChannelSuggestionProvider::class) channel: String? = null,
    ) {
        async {
            val scan = Recognize.scanFolder() ?: return@async audience.sendFailure("Could not determine a plugin directory")
            if (scan.untracked.isEmpty()) return@async audience.sendSuccess("No plugins are unrecognized")

            audience.infoAndLog("Attempting to recognize ${scan.untracked.size} plugins...")
            val result = Recognize.recognize(scan.untracked, channel, renameFiles = true)
                ?: return@async audience.sendFailure("Could not reach the Plugin Portal catalog. Try again later.")
            ServerTelemetryManager.pluginCounts = scan.tracked + result.recognized.size to result.unrecognized.size
            val recognizedPlugins = result.recognized
            val unrecognizedPlugins = result.unrecognized
            log("Finished recognizing plugins. Found ${recognizedPlugins.size}/${scan.untracked.size}")

            if (recognizedPlugins.isEmpty()) {
                audience.sendInfo("No new plugins were recognised")
            } else {
                var component = textPrimary("Recognition Results:\n")
                recognizedPlugins.forEach { plugin ->
                    component = component.appendDark("  - ").append(text("${plugin.name} ${plugin.version} (${plugin.platform})\n", NamedTextColor.GREEN))
                }
                component = component.appendPrimary("\nUnable to Recognize:\n")
                unrecognizedPlugins.forEach { file ->
                    component = component.appendDark("  - ").append(text("${file.name}\n", NamedTextColor.RED))
                }
                audience.sendMessage(component.boxed())
            }
        }
    }
}
