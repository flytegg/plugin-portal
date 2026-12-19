package gg.flyte.pluginportal.plugin.commands.recognize

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.chat.sendFailure
import gg.flyte.pluginportal.common.chat.sendInfo
import gg.flyte.pluginportal.common.chat.sendSuccess
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.ReleaseChannelSuggestionProvider
import gg.flyte.pluginportal.common.managers.ExternalPluginManager
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.util.getPluginYML
import gg.flyte.pluginportal.common.util.pluginIdentity
import gg.flyte.pluginportal.common.util.HashType
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.util.isPluginPortal
import gg.flyte.pluginportal.common.v4.JarHashes
import gg.flyte.pluginportal.common.v4.V4Api
import gg.flyte.pluginportal.common.v4.V4Identify
import gg.flyte.pluginportal.common.v4.toLocalPlugin
import gg.flyte.pluginportal.plugin.PortalApplication
import gg.flyte.pluginportal.plugin.commands.lamp.PluginJarFilesUnrecognisedSP
import gg.flyte.pluginportal.plugin.commands.lamp.SafeFileName
import net.kyori.adventure.audience.Audience
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Flag
import revxrsal.commands.annotation.Named
import revxrsal.commands.annotation.Optional
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.SuggestWith
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import java.io.File

@Command("pp", "pluginportal", "ppm")
class RecognizeSubCommand {

    private val logger get() = PortalApplication.runtime.logger

    @EnabledCommand(Features.RECOGNISE)
    @RequiresAuth
    @Subcommand("recognize")
    @CommandPermission("pluginportal.manage.recognize")
    fun recognizeCommand(
        audience: Audience,
        @Named("file") @SuggestWith(PluginJarFilesUnrecognisedSP::class) @SafeFileName pluginFileName: String,
        @Optional @Flag("channel") @SuggestWith(ReleaseChannelSuggestionProvider::class) channel: String? = null,
    ) {
        async {
            logger.info("[ RECOGNITION ] - Attempting to recognize $pluginFileName")
            var pluginFile: File = File(Constants.INSTALL_DIRECTORY, pluginFileName)

            if (!pluginFile.exists() || pluginFile.isDirectory) {
                // Search for a partial match
                val matching = Constants.INSTALL_DIRECTORY.listFiles().filter { it.extension == "jar" && it.name.contains(pluginFileName, true) }
                if (matching.size == 1) {
                    pluginFile = matching[0]
                    audience.sendInfo("Found partial match of '${pluginFile.name}' from '$pluginFileName'")
                } else {
                    return@async audience.sendFailure("Plugin file not found: $pluginFileName")
                }
            }

            if (pluginFile.isPluginPortal) {
                return@async audience.sendFailure("This plugin looks familiar!") // Easter egg??
            }

            val sha256 = HashType.SHA256.hashOrNull(pluginFile)
            val sha512 = HashType.SHA512.hashOrNull(pluginFile)
            if (sha256 == null || sha512 == null) {
                return@async audience.sendFailure("Could not read ${pluginFile.name}. Check file permissions and try again.")
            }

            LocalPluginCache.duplicateJar(sha256)?.let { return@async audience.sendFailure(it.reason) }
            val identity = pluginFile.getPluginYML()?.pluginIdentity

            // Check if already installed
            if (LocalPluginCache.isTracked(pluginFile, sha256)) {
                return@async audience.sendInfo("Plugin already installed")
            }

            if (
                sha256.lowercase() in ExternalPluginManager.managedHashes() ||
                pluginFile.name.lowercase() in ExternalPluginManager.managedFileNames()
            ) {
                return@async audience.sendInfo("Plugin is already managed as an external plugin")
            }

            // Check for polymart.yml file in the jar
            val polymartData = Recognize.getPolymartData(pluginFile)

            // If polymart.yml exists, handle it locally
            if (polymartData != null) {
                val (productId, title, version) = polymartData
                logger.info("Found associated polymart data, fetching additional info...")
                val project = V4Api.project("polymart:$productId").orNull()

                if (project == null) {
                    logger.info("Lookup failed for polymart plugin $title ($productId). Did not receive a valid response.")
                    return@async audience.sendFailure("No plugin found for $pluginFileName (polymart)")
                }

                logger.info("Adding Polymart plugin to cache - ID: $productId, Title: $title, Version: $version")

                LocalPluginCache.add(polymartData.getNewLocalPlugin(project.id, sha256, sha512)
                    .copy(descriptorIdentity = identity, fileName = pluginFile.name))
                LocalPluginCache.save()

                return@async audience.sendSuccess("Found Polymart plugin: $title v$version")
            }

            val hashes = JarHashes(sha256, sha512)
            val identified = V4Identify.identify(listOf(hashes))
                ?: return@async audience.sendFailure("Could not reach the Plugin Portal catalog. Try again later.")
            val local = identified[hashes]?.toLocalPlugin(hashes, channel?.takeIf { it.isNotBlank() })

            if (local == null) {
                logger.info("Unable to find a match for '$pluginFileName'")
                return@async audience.sendFailure("No plugin found for $pluginFileName")
            }

            logger.info("Adding ${local.platform} plugin to cache ${local.platformId} ${local.name}")
            // The configured name applies when the server stops, because the plugin may be running from this file.
            LocalPluginCache.add(local.copy(descriptorIdentity = identity, fileName = pluginFile.name))

            LocalPluginCache.save()

            audience.sendSuccess("Found plugin: ${local.name} from ${local.platform}.")
        }
    }
}
