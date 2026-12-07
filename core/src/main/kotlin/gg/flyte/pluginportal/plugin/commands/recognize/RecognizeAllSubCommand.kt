package gg.flyte.pluginportal.plugin.commands.recognize

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.ReleaseChannelSuggestionProvider
import gg.flyte.pluginportal.common.managers.ExternalPluginManager
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.util.HashType
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.util.isJarFile
import gg.flyte.pluginportal.common.util.isPluginPortal
import gg.flyte.pluginportal.common.v4.JarHashes
import gg.flyte.pluginportal.common.v4.V4Api
import gg.flyte.pluginportal.common.v4.V4Identify
import gg.flyte.pluginportal.common.v4.toLocalPlugin
import gg.flyte.pluginportal.plugin.PortalApplication
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Flag
import revxrsal.commands.annotation.Optional
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.SuggestWith
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import java.io.File

@Command("pp", "pluginportal", "ppm")
class RecognizeAllSubCommand {

    private val logger get() = PortalApplication.runtime.logger
    private fun log(msg: String) = logger.info("[RECOGNIZE] $msg")
    private fun Audience.infoAndLog(msg: String) = sendInfo(msg).also { log(msg) }


    private class RecognitionInfo(val file: File, val polymartData: PolymartFileData?)


    @EnabledCommand(Features.RECOGNISE)
    @RequiresAuth
    @Subcommand("recognizeAll")
    @CommandPermission("pluginportal.manage.recognize")
    fun recognizeAllCommand(
        audience: Audience,
        @Optional @Flag("channel") @SuggestWith(ReleaseChannelSuggestionProvider::class) channel: String? = null,
    ) {
        async {
            val externalHashes = ExternalPluginManager.managedHashes()
            val externalFileNames = ExternalPluginManager.managedFileNames()
            val jars = Constants.INSTALL_DIRECTORY.listFiles()
                ?.filter(File::isJarFile)
                ?.associateBy(HashType.SHA256.hash)
                ?.filter {
                    !LocalPluginCache.hasPluginByHash(it.key) &&
                        it.key.lowercase() !in externalHashes &&
                        it.value.name.lowercase() !in externalFileNames &&
                        !it.value.isPluginPortal &&
                        !LocalPluginCache.hasManagedDownloadedFile(it.value)
                }
                ?.map { RecognitionInfo(it.value, Recognize.getPolymartData(it.value)) }
                ?.ifEmpty { return@async audience.sendSuccess("No plugins are unrecognized") }
                ?: return@async audience.sendFailure("Could not determine a plugin directory")

            audience.infoAndLog("Attempting to recognize ${jars.size} plugins...")

            val unrecognizedPlugins: MutableList<File> = mutableListOf()
            val recognizedPlugins: MutableList<LocalPlugin> = mutableListOf()

            jars.filter { it.polymartData != null }.forEach { info ->
                val data = info.polymartData!!
                val project = V4Api.project("polymart:${data.id}").orNull()
                if (project == null) {
                    log("Could not detect a database entry for recognised polymart plugin ${data.title} (${data.id})")
                    unrecognizedPlugins.add(info.file)
                    return@forEach
                }
                log("Found Polymart plugin - ID: ${data.id}, Title: ${data.title}, Version: ${data.version}")
                recognizedPlugins += data.getNewLocalPlugin(project.id, HashType.SHA256.hash(info.file), HashType.SHA512.hash(info.file)).also(LocalPluginCache::add)
            }

            log("Found ${recognizedPlugins.size} plugins from Polymart")

            // One POST /v4/identify for every other JAR.
            val byHash = jars.filter { it.polymartData == null }.map { it.file }.associateBy { JarHashes(HashType.SHA256.hash(it), HashType.SHA512.hash(it)) }
            val identified = V4Identify.identify(byHash.keys.toList())
                ?: return@async audience.sendFailure("Could not reach the Plugin Portal catalog. Try again later.")
            byHash.forEach { (hashes, file) ->
                val local = identified[hashes]?.toLocalPlugin(hashes, channel?.takeIf { it.isNotBlank() })
                if (local == null) {
                    unrecognizedPlugins.add(file)
                    return@forEach
                }
                log("Found plugin ${local.platform} ${local.name} ${local.version} from ${file.name}")
                LocalPluginCache.add(local)
                recognizedPlugins.add(local)
                // Never replace another JAR that already has this name; the plugin is tracked by hash either way.
                File(file.parentFile, "[PP] ${local.name.replace(Regex("[/\\\\]"), "")} (${local.platform}).jar").takeUnless(File::exists)?.let(file::renameTo)
            }

            LocalPluginCache.save()

            log("Finished recognizing plugins. Found ${recognizedPlugins.size}/${jars.size}")

            if (recognizedPlugins.isEmpty()) {
                audience.sendInfo("No new plugins were recognised")
            } else {
                var component = textPrimary("Recognition Results:\n")
                recognizedPlugins.forEach { plugin ->
                    component = component.appendDark("  - ").append(text("${plugin.name} ${plugin.version} (${plugin.platform})\n", NamedTextColor.GREEN))
                }
                component = component.appendPrimary("\nUnable to Recognize:\n")
                unrecognizedPlugins.forEach { file ->
                    component = component.appendDark("  - ").append(text("${file.name}\n", NamedTextColor.RED))
                }
                audience.sendMessage(component.boxed())
            }
        }
    }
}
