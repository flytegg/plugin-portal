package gg.flyte.pluginportal.plugin.commands.recognize

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.Hash
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.chat.sendFailure
import gg.flyte.pluginportal.common.chat.sendInfo
import gg.flyte.pluginportal.common.chat.sendSuccess
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.ReleaseChannelSuggestionProvider
import gg.flyte.pluginportal.common.managers.ExternalPluginManager
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.HashType
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.util.isPluginPortal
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
                    audience.sendInfo("Using ${pluginFile.name}, the only JAR that matches \"$pluginFileName\".")
                } else {
                    return@async audience.sendFailure("Can't recognize $pluginFileName: no JAR in the plugins folder matches.")
                }
            }

            if (pluginFile.isPluginPortal) {
                return@async audience.sendInfo("That JAR is Plugin Portal itself.")
            }

            val sha256 = HashType.SHA256.hash(pluginFile)
            val sha512 = HashType.SHA512.hash(pluginFile)

            // Check if already installed
            if (LocalPluginCache.hasPluginByHash(sha256)) {
                return@async audience.sendInfo("${pluginFile.name} is already tracked.")
            }

            if (
                sha256.lowercase() in ExternalPluginManager.managedHashes() ||
                pluginFile.name.lowercase() in ExternalPluginManager.managedFileNames()
            ) {
                return@async audience.sendInfo("${pluginFile.name} is already tracked as an external plugin.")
            }

            // Check for polymart.yml file in the jar
            val polymartData = Recognize.getPolymartData(pluginFile)

            // If polymart.yml exists, handle it locally
            if (polymartData != null) {
                val (productId, title, version) = polymartData
                logger.info("Found associated polymart data, fetching additional info...")
                val plugin = API.getPluginByPlatformId(PlatformId(productId, MarketplacePlatform.POLYMART))?.platform(MarketplacePlatform.POLYMART)

                if (plugin == null) {
                    logger.info("Lookup failed for polymart plugin $title ($productId). Did not receive a valid response.")
                    return@async audience.sendFailure("Can't recognize $pluginFileName: Polymart has no product $productId.")
                }

                logger.info("Adding Polymart plugin to cache - ID: $productId, Title: $title, Version: $version")

                LocalPluginCache.add(polymartData.getNewLocalPlugin(plugin.entryId, sha256, sha512))
                LocalPluginCache.save()

                return@async audience.sendSuccess("Recognized $title $version from Polymart.")
            }

            val recognized = API.recognizePlugins(listOf(Hash(sha256, sha512)))?.get(sha256)
            val recognizedPlugin = recognized?.plugin

            if (recognized == null || recognizedPlugin == null) {
                logger.info("Unable to find a match for '$pluginFileName'")
                return@async audience.sendFailure("Can't recognize $pluginFileName: no marketplace plugin matches it.")
            }

            val platformPlugin = recognizedPlugin.platforms.best ?: return@async audience.sendFailure("Can't recognize $pluginFileName: no marketplace lists ${recognizedPlugin.name}.")
            val version = recognized.version
                ?: platformPlugin.newestCompatibleVersion(null, gg.flyte.pluginportal.common.util.currentServerTypePreference(), gg.flyte.pluginportal.common.util.currentMinecraftVersion())?.versionNumber
                ?: return@async audience.sendFailure("Can't recognize $pluginFileName: ${recognizedPlugin.name} has no build for this server.")

            logger.info("Adding $platformPlugin plugin to cache ${platformPlugin.platformId} ${recognizedPlugin.name}")

            LocalPluginCache.add(
                LocalPlugin(
                    platformPlugin.entryId,
                    platformPlugin.platformId,
                    recognizedPlugin.name,
                    version,
                    platformPlugin.platform,
                    sha256,
                    sha512,
                    System.currentTimeMillis(),
                    preferredChannel = channel?.takeIf { it.isNotBlank() },
                )
            )

            LocalPluginCache.save()
            // instantly rename file
            pluginFile.renameTo(File(pluginFile.parentFile, recognizedPlugin.getFullDownloadedName(platformPlugin.platform)))

            async {
                // Load into the marketplace cache.
                MarketplacePluginCache.getOrFetchPluginById(platformPlugin.platform, platformPlugin.platformId)
            }

            audience.sendSuccess("Recognized ${recognizedPlugin.name} $version from ${platformPlugin.platform.displayName}.")
        }
    }
}
