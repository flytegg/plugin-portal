package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.chat.sendFailure
import gg.flyte.pluginportal.common.chat.sendInfo
import gg.flyte.pluginportal.common.chat.sendSuccess
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import net.kyori.adventure.audience.Audience
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Named
import revxrsal.commands.annotation.Subcommand
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class ConfirmManualUpdateSubCommand {
    @Subcommand("manual-update list")
    @CommandPermission("pluginportal.manage.config")
    fun list(audience: Audience) {
        val pending = LocalPluginCache.getPendingManualUpdates()
        if (pending.isEmpty()) return audience.sendInfo("There are no pending manual JAR matches.")

        audience.sendInfo("Manual JAR matches need administrator review:")
        pending.forEach { match ->
            match.candidates.forEach { candidate ->
                val hashPrefix = candidate.sha256.take(12)
                val descriptorVersion = candidate.metadata?.version?.let { " v$it" }.orEmpty()
                audience.sendInfo(
                    "${match.plugin.name} (${match.plugin.platform} ${match.plugin.platformId}) may match " +
                        "${candidate.file.name} (${candidate.metadata?.name ?: "unknown"}$descriptorVersion, sha256 $hashPrefix). " +
                        "Accept: /pp manual-update accept ${match.plugin.platform} ${match.plugin.platformId} $hashPrefix; " +
                        "reject: /pp manual-update reject ${match.plugin.platform} ${match.plugin.platformId} $hashPrefix"
                )
            }
        }
    }

    @Subcommand("manual-update accept")
    @CommandPermission("pluginportal.manage.config")
    fun accept(
        audience: Audience,
        @Named("platform") platform: MarketplacePlatform,
        @Named("plugin-id") pluginId: String,
        @Named("hash-prefix") hashPrefix: String,
    ) = decide(audience, platform, pluginId, hashPrefix, accept = true)

    @Subcommand("manual-update reject")
    @CommandPermission("pluginportal.manage.config")
    fun reject(
        audience: Audience,
        @Named("platform") platform: MarketplacePlatform,
        @Named("plugin-id") pluginId: String,
        @Named("hash-prefix") hashPrefix: String,
    ) = decide(audience, platform, pluginId, hashPrefix, accept = false)

    private fun decide(
        audience: Audience,
        platform: MarketplacePlatform,
        pluginId: String,
        hashPrefix: String,
        accept: Boolean,
    ) {
        if (hashPrefix.length < 8) return audience.sendFailure("Use at least the 8-character hash prefix shown by /pp manual-update list.")

        when (LocalPluginCache.confirmManualUpdate(PlatformId(pluginId, platform), hashPrefix, accept)) {
            LocalPluginCache.ManualUpdateConfirmationResult.ACCEPTED ->
                audience.sendSuccess("Accepted the replacement JAR for $pluginId on $platform; future update checks will use its recovered version.")
            LocalPluginCache.ManualUpdateConfirmationResult.REJECTED ->
                audience.sendSuccess("Rejected the replacement match for $pluginId on $platform; the JAR was left untouched and is no longer tracked.")
            LocalPluginCache.ManualUpdateConfirmationResult.AMBIGUOUS ->
                audience.sendFailure("That hash prefix matches multiple candidates. Use a longer prefix from /pp manual-update list.")
            LocalPluginCache.ManualUpdateConfirmationResult.STALE_FILE ->
                audience.sendFailure("The candidate JAR changed or disappeared. Reload the server cache and review /pp manual-update list again.")
            LocalPluginCache.ManualUpdateConfirmationResult.NOT_FOUND ->
                audience.sendFailure("No pending candidate matches that marketplace identity and hash prefix.")
        }
    }
}