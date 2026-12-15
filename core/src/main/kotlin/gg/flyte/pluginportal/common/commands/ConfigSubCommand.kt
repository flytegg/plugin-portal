package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.chat.sendFailure
import gg.flyte.pluginportal.common.chat.sendSuccess
import gg.flyte.pluginportal.common.managers.ExternalPluginManager
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.PluginModificationManager
import net.kyori.adventure.audience.Audience
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.SecretCommand
import revxrsal.commands.annotation.Subcommand
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class ConfigSubCommand {

    /** Older names for reload. They keep working but stay out of help and completion. */
    @SecretCommand
    @Subcommand("config refresh", "config reload")
    @CommandPermission("pluginportal.manage.config")
    fun configReload(audience: Audience) = reload(audience)

    @Subcommand("reload")
    @CommandPermission("pluginportal.manage.config")
    fun reload(audience: Audience) {
        if (!PluginModificationManager.tryExclusive { reloadFiles(audience) }) {
            audience.sendFailure("A plugin change is in progress.", "When it finishes, run ", "/pp reload")
        }
    }

    private fun reloadFiles(audience: Audience) {
        Config.reload()
        LocalPluginCache.reloadCache()
        val externalErrors = ExternalPluginManager.reload()
        if (externalErrors.isEmpty()) {
            audience.sendSuccess("Reloaded config.yml, plugins.json, and external-plugins.yml")
        } else {
            audience.sendFailure(
                "Reloaded config.yml and plugins.json, but external-plugins.yml has errors: ${externalErrors.joinToString("; ")}"
            )
        }
    }

}
