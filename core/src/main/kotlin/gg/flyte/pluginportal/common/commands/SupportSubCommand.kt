package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.Status
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.chat.sendFailure
import gg.flyte.pluginportal.common.support.SupportDiagnosticsBundle
import gg.flyte.pluginportal.common.support.SupportDiagnosticsUploader
import gg.flyte.pluginportal.common.util.async
import net.kyori.adventure.audience.Audience
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Named
import revxrsal.commands.annotation.Subcommand
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class SupportSubCommand {
    @Subcommand("support")
    @CommandPermission("pluginportal.admin")
    fun supportCommand(audience: Audience, @Named("code") code: String) {
        if (!Regex("""^\d{8}$""").matches(code)) {
            audience.sendFailure("Can't use support code $code: it must be 8 digits.")
            return
        }

        audience.sendInfo("Preparing a support bundle…")

        async {
            try {
                val payload = SupportDiagnosticsBundle.build()
                val result = SupportDiagnosticsUploader.upload(code, payload)

                if (result.success) {
                    audience.send(Status.SUCCESS, line(body("Uploaded support bundle"),
                        *listOfNotNull(result.bundleId?.let { value(" $it") }).toTypedArray(), body(".")), body("It expires in 24 hours."))
                } else {
                    audience.sendFailure("Can't upload the support bundle: ${result.message?.trimEnd('.') ?: "the upload failed"}.")
                }
            } catch (e: Exception) {
                audience.sendFailure("Can't upload the support bundle: ${e.message ?: e::class.simpleName}.")
            }
        }
    }
}
