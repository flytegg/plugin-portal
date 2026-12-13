package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.LocalPluginCache.ManualUpdateConfirmationResult
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.async
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Named
import revxrsal.commands.annotation.Subcommand

@Command("pp", "pluginportal", "ppm")
class ConfirmManualUpdateSubCommand {
    @Subcommand("manual-update list")
    @CommandPermission("pluginportal.maintain.update")
    fun list(audience: Audience) {
        val pending = LocalPluginCache.getPendingManualUpdates()
        if (pending.isEmpty()) return audience.sendInfo("No replacement JARs need review.")

        pending.forEach { (plugin, candidates) ->
            val hashes = candidates.map { it.sha256 }.distinct()
            candidates.forEach { jar ->
                val prefix = jar.sha256.take((12..64).first { length ->
                    hashes.count { it.startsWith(jar.sha256.take(length)) } == 1
                })
                val args = "${plugin.platform.commandName} ${plugin.platformId.quotedArgument()} $prefix"
                val accept = "/pp manual-update accept $args"
                val reject = "/pp manual-update reject $args"
                val actions = if (audience.isConsole()) {
                    textPrimary(accept).append(Component.newline()).appendPrimary(reject)
                } else {
                    Component.empty()
                        .append(textPrimary("[Accept]").showOnHover("Track this JAR and resume updates").suggestCommand(accept))
                        .appendSecondary("  ")
                        .append(textPrimary("[Reject]").showOnHover("Stop tracking this plugin and keep the JAR").suggestCommand(reject))
                }
                audience.sendMessage(status(Status.INFO, "Review ").appendPrimary(plugin.name)
                    .appendSecondary(" (${plugin.platform.displayName})")
                    .append(Component.newline()).appendPrimary(jar.file.name)
                    .appendSecondary(jar.version?.let { "  $it" }.orEmpty())
                    .append(Component.newline()).appendSecondary("SHA-256  $prefix")
                    .append(Component.newline()).append(actions).boxed())
            }
        }
    }

    @Subcommand("manual-update accept")
    @CommandPermission("pluginportal.maintain.update")
    fun accept(audience: Audience, @Named("platform") platform: MarketplacePlatform,
               @Named("plugin-id") pluginId: String, @Named("hash-prefix") hashPrefix: String) {
        decide(audience, PlatformId(pluginId, platform), hashPrefix, accept = true)
    }

    @Subcommand("manual-update reject")
    @CommandPermission("pluginportal.maintain.update")
    fun reject(audience: Audience, @Named("platform") platform: MarketplacePlatform,
               @Named("plugin-id") pluginId: String, @Named("hash-prefix") hashPrefix: String) {
        decide(audience, PlatformId(pluginId, platform), hashPrefix, accept = false)
    }

    private fun decide(audience: Audience, id: PlatformId, prefix: String, accept: Boolean) {
        async {
            val name = LocalPluginCache.firstOrNull { it.platformWithId == id }?.name ?: id.platformId
            when (LocalPluginCache.confirmManualUpdate(id, prefix, accept)) {
                ManualUpdateConfirmationResult.ACCEPTED -> audience.sendSuccess("Tracking the replacement JAR for $name.")
                ManualUpdateConfirmationResult.REJECTED -> audience.sendSuccess("Stopped tracking $name. Kept the JAR.")
                ManualUpdateConfirmationResult.STALE_FILE ->
                    audience.sendFailure("$name changed. Restart to check the JAR.")
                ManualUpdateConfirmationResult.NOT_FOUND, ManualUpdateConfirmationResult.AMBIGUOUS ->
                    audience.sendFailure("No unique match for $name.", "Use the hash from ", "/pp manual-update list")
            }
        }
    }
}
