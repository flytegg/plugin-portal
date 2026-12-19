package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.util.SharedComponents
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.common.adapters.DownloadManager
import gg.flyte.pluginportal.common.adapters.DownloadRequest
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.util.async
import net.kyori.adventure.audience.Audience
import revxrsal.commands.annotation.*
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import java.io.File
import net.kyori.adventure.text.Component

@Command("pp", "pluginportal", "ppm")
class InstallURLSubCommand {

    @EnabledCommand(Features.INSTALL)
    @Subcommand("install-url")
    @CommandPermission("pluginportal.manage.install-url")
    fun installURLCommand(
        sender: PortalCommandActor,
        @Named("url") url: String
    ) {

        val audience = sender.audience
        if (!sender.isConsole) return audience.sendFailure("Run this command from the server console.")

        async {
            audience.sendMessage(
                startLine()
                    .appendSecondary("Downloading plugin from URL: ")
                    .appendPrimary(url)
                    .append(Component.newline())
            )
            
            val request = DownloadRequest(
                url = url,
                targetDirectory = gg.flyte.pluginportal.common.Constants.INSTALL_DIRECTORY,
                audience = audience
            )
            
            val result = DownloadManager.download(request)
            
            if (result.success) {
                audience.sendMessage(
                    status(Status.SUCCESS, "Installed ${result.file?.name}").append(SharedComponents.RESTART_TO_APPLY).boxed()
                )
            } else {
                audience.sendFailure(result.error ?: "Download failed")
            }
        }
    }
}