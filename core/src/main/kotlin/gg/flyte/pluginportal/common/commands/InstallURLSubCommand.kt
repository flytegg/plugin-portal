package gg.flyte.pluginportal.common.commands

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
            audience.sendMessage(progress("Downloading", url))
            
            val request = DownloadRequest(
                url = url,
                targetDirectory = gg.flyte.pluginportal.common.Constants.INSTALL_DIRECTORY,
                audience = audience
            )
            
            val result = DownloadManager.download(request)
            
            if (result.success) {
                audience.send(Status.SUCCESS, line(body("Downloaded "), value(result.file?.name ?: url), body(".")), restartNote("load it"))
            } else {
                audience.sendFailure("Can't download $url: ${result.error?.trimEnd('.') ?: "the download failed"}.")
            }
        }
    }
}