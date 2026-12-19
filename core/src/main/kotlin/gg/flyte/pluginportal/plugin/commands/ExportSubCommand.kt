package gg.flyte.pluginportal.plugin.commands

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.chat.Status
import gg.flyte.pluginportal.common.chat.boxed
import gg.flyte.pluginportal.common.chat.status
import gg.flyte.pluginportal.common.chat.textSecondary
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.logging.Paste
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.util.GSON
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.event.ClickEvent
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Subcommand
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class ExportSubCommand {

    @EnabledCommand(Features.EXPORT)
    @RequiresAuth
    @Subcommand("export")
    @CommandPermission("pluginportal.manage.export")
    fun exportCommand(audience: Audience) {
        val entries = LocalPluginCache.map(ExportEntry::of)
        val exportJson = GSON.toJson(entries)

        // Upload to MCLogs
        Paste.upload(exportJson).let { url ->
            audience.sendMessage(
                status(Status.SUCCESS, "Exported ${entries.size} plugins to")
                    .append(textSecondary(" $url").clickEvent(ClickEvent.openUrl(url)))
                    .boxed()
            )
        }
    }
}

/**
 * One plugin in an export. `platformId` and `platform` are the 3.x format, so older imports still read it.
 * The rest replicates the server: the channel it follows, and for a held plugin (excluded from updates) the
 * exact version it is held at. A plugin that isn't held gets the newest version on its channel instead.
 */
data class ExportEntry(
    val platformId: String,
    val platform: MarketplacePlatform,
    val ref: String? = null,
    val version: String? = null,
    val channel: String? = null,
    val excluded: Boolean? = null,
) {
    val platformWithId get() = PlatformId(platformId, platform)

    companion object {
        fun of(p: LocalPlugin) = ExportEntry(p.platformId, p.platform, p.ref, p.version, p.preferredChannel, p.excludedFromUpdates)
    }
}
