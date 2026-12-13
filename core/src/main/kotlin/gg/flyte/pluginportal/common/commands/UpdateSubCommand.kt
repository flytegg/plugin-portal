package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.InstalledPluginSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.ReleaseChannelSuggestionProvider
import gg.flyte.pluginportal.common.commands.lamp.VersionSuggestionProvider
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.util.SharedComponents
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.v4.ChangeOptions
import gg.flyte.pluginportal.common.v4.ChangeResult
import gg.flyte.pluginportal.common.v4.PluginChanges
import gg.flyte.pluginportal.common.v4.V4Resolve
import gg.flyte.pluginportal.common.v4.changeNotes
import gg.flyte.pluginportal.common.v4.offeredOverride
import gg.flyte.pluginportal.common.v4.refusalParts
import gg.flyte.pluginportal.common.v4.skippedText
import net.kyori.adventure.audience.Audience
import revxrsal.commands.annotation.*
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.plugin.network.ServerTargets
import gg.flyte.pluginportal.plugin.network.ServerTargetSuggestionProvider

@Command("pp", "pluginportal", "ppm")
class UpdateSubCommand {

    @EnabledCommand(Features.UPDATE)
    @Subcommand("update")
    @CommandPermission("pluginportal.maintain.update")
    fun updateCommand(
        audience: Audience,
        actor: PortalCommandActor,
        @Named("name") @SuggestWith(InstalledPluginSuggestionProvider::class) name: String,
        @Switch("byId") byId: Boolean = false, // @Suggest("--byId", "--ignoreOutdated", "-b", "-i", "-bi")
        @Switch("ignoreOutdated") ignoreOutdated: Boolean = false,
        @Switch("refresh") refresh: Boolean = false,
        @Optional @Flag("channel") @SuggestWith(ReleaseChannelSuggestionProvider::class) channel: String? = null,
        @Optional @Flag("version") @Named("version") @SuggestWith(VersionSuggestionProvider::class) versionNumber: String? = null,
        @Optional @Switch(value = "ignoreServerType", shorthand = 'T') ignoreServerType: Boolean = false,
        @Optional @Switch(value = "ignoreMinecraftVersion", shorthand = 'M') ignoreMinecraftVersion: Boolean = false,
        @Optional @Flag("server") @SuggestWith(ServerTargetSuggestionProvider::class) server: String? = null,
        @Optional @Flag(value = "servers", shorthand = 'S') @SuggestWith(ServerTargetSuggestionProvider::class) servers: String? = null,
    ) {
        if (ServerTargets.requested(actor, server, servers) { selection ->
            require(!ignoreOutdated && !refresh) { "Remote updates do not support --ignoreOutdated or --refresh." }
            ServerTargets.change(actor, selection, "update", name, byId, versionNumber, channel, ignoreMinecraftVersion, ignoreServerType)
        }) return

        LocalPluginCache.searchPluginsWithFeedback(
            audience,
            name,
            byId,
            ifSingle = { plugin: LocalPlugin -> handleSinglePlugin(audience, plugin, ignoreOutdated, refresh, channel, versionNumber, ignoreServerType, ignoreMinecraftVersion) }.async(),
            ifMore = { plugins: List<LocalPlugin> ->
                sendLocalPluginListMessage(
                    audience,
                    "Multiple plugins found, click one to prompt update command",
                    plugins,
                    "update",
                    buildUpdateSuggestionSuffix(ignoreOutdated, refresh, channel, versionNumber, ignoreServerType, ignoreMinecraftVersion)
                )
            },

        )
    }

    private fun handleSinglePlugin(
        audience: Audience,
        localPlugin: LocalPlugin,
        ignoreOutdated: Boolean,
        refresh: Boolean,
        channel: String?,
        versionNumber: String?,
        ignoreServerType: Boolean,
        ignoreMinecraftVersion: Boolean,
    ) {
        // --refresh is kept for 3.x scripts: every update asks the API, whose catalog checks the marketplaces for new versions every 15 minutes.
        val options = ChangeOptions(
            channel = channel?.takeIf { it.isNotBlank() },
            version = versionNumber?.takeIf { it.isNotBlank() },
            ignoreServerType = ignoreServerType,
            ignoreMinecraftVersion = ignoreMinecraftVersion,
        )
        val targetMessage = "${localPlugin.name} from ${localPlugin.platform} with ID ${localPlugin.platformId}"
        val result = PluginChanges.update(localPlugin, options, reinstall = ignoreOutdated) {
            audience.sendMessage(progress("Updating", localPlugin.name))
            PortalLogger.log(audience, PortalLogger.Action.INITIATED_UPDATE, targetMessage)
        }
        when (result) {
            is ChangeResult.Done -> {
                PortalLogger.log(audience, PortalLogger.Action.UPDATE, targetMessage)
                audience.sendMessage(SharedComponents.successfullyUpdatedPlugin(localPlugin.name, localPlugin.version, result.plugin.version))
                changeNotes(localPlugin.name, result.pick, result.answer, options).forEach { audience.sendNote(it) }
                if (options.version != null) audience.sendInfo("${localPlugin.name} is excluded from updateAll because you installed a specific version.")
            }
            is ChangeResult.UpToDate -> {
                audience.sendSuccess("Plugin is already up to date")
                // Newer versions the API skipped for this server, and the opt-in for one when the API names it.
                if (!result.answer.skipped.isNullOrEmpty()) sendSkippedNewer(audience, localPlugin, result.answer)
            }
            is ChangeResult.AlreadyOn -> {
                localPlugin.preferredChannel = result.pick.channel
                localPlugin.excludedFromUpdates = true
                LocalPluginCache.save()
                audience.sendSuccess("${localPlugin.name} is already on ${options.version} and is excluded from updateAll.")
            }
            is ChangeResult.Refused -> sendNoCompatibleUpdate(audience, localPlugin, result.answer)
            is ChangeResult.Failed -> {
                if (localPlugin.manualUpdateUnresolved) {
                    return audience.sendFailure("${localPlugin.name} needs review.", "Run ", "/pp manual-update list")
                }
                PortalLogger.log(audience, PortalLogger.Action.FAILED_UPDATE, targetMessage)
                audience.sendFailure("Plugin failed to update: ${result.reason}")
            }
        }
    }

    /** The installed build stays. Offers the API's override, as a plugin flag, when it has one. */
    private fun sendNoCompatibleUpdate(audience: Audience, localPlugin: LocalPlugin, answer: V4Resolve) {
        val flag = answer.offeredOverride()?.second
        audience.sendRefusal(answer.refusalParts(stays = localPlugin.version),
            offer = flag?.let { commandLine(overrideLead(it), "/pp update ${localPlugin.platformId.quotedArgument()} --byId $it") })
    }

    private fun sendSkippedNewer(audience: Audience, localPlugin: LocalPlugin, answer: V4Resolve) {
        val message = "Newer versions don't fit this server. ${answer.skippedText()}"
        val flag = answer.offeredOverride()?.second ?: return audience.sendInfo(message)
        audience.sendInfo(message, overrideLead(flag), "/pp update ${localPlugin.platformId.quotedArgument()} --byId $flag")
    }

    private fun overrideLead(flag: String) = if (flag == "--ignoreMinecraftVersion") "To update anyway, run: " else "To switch to that channel, run: "

    private fun buildUpdateSuggestionSuffix(ignoreOutdated: Boolean, refresh: Boolean, channel: String?, versionNumber: String?, ignoreServerType: Boolean, ignoreMinecraftVersion: Boolean): String {
        val parts = mutableListOf<String>()
        if (ignoreOutdated) parts += "--ignoreOutdated"
        if (refresh) parts += "--refresh"
        channel?.takeIf { it.isNotBlank() }?.let { parts += "--channel \"$it\"" }
        versionNumber?.takeIf { it.isNotBlank() }?.let { parts += "--version \"$it\"" }
        if (ignoreServerType) parts += "--ignoreServerType"
        if (ignoreMinecraftVersion) parts += "--ignoreMinecraftVersion"
        return if (parts.isEmpty()) "" else " ${parts.joinToString(" ")}"
    }
}
