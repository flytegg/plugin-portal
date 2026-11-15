package gg.flyte.pluginportal.plugin.commands.recognize

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.Hash
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.chat.*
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
import gg.flyte.pluginportal.common.util.isJarFile
import gg.flyte.pluginportal.common.util.isPluginPortal
import gg.flyte.pluginportal.plugin.PortalApplication
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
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

    private val File.hash: Hash get() = Hash(HashType.SHA256.hash(this), HashType.SHA512.hash(this))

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
                ?.ifEmpty { return@async audience.sendInfo("Every JAR is already tracked.") }
                ?: return@async audience.sendFailure("Can't recognize plugins: the plugin folder is missing.")

            audience.infoAndLog("Recognizing ${jars.size} JARs…")

            val polymartPluginDatas = jars.filter { it.polymartData != null }
            val polymartPlugins = if (polymartPluginDatas.isNotEmpty()) {
                log("Fetching polymart plugin data...")
                polymartPluginDatas.map { PlatformId(it.polymartData!!.id, MarketplacePlatform.POLYMART) }.let { API.getAllPluginsByPlatformIds(it) }?.get(MarketplacePlatform.POLYMART)
            } else mapOf()

            val unrecognizedPlugins: MutableList<File> = mutableListOf()
            val recognizedPlugins: MutableList<LocalPlugin> = if (polymartPlugins == null || polymartPlugins.isEmpty()) mutableListOf() else polymartPluginDatas.map { info ->
                val data = info.polymartData!!
                val plugin = polymartPlugins[data.id]?.platform(MarketplacePlatform.POLYMART)
                    if (plugin == null) {
                        log("Could not detect a database entry for recognised polymart plugin ${data.title} (${data.id})")
                        unrecognizedPlugins.add(info.file)
                        return@map null
                    }
                log("Found Polymart plugin - ID: ${data.id}, Title: ${data.title}, Version: ${data.version}")
                data.getNewLocalPlugin(plugin.entryId, HashType.SHA256.hash(info.file), HashType.SHA512.hash(info.file)).also(LocalPluginCache::add)
            }.filterNotNull().toMutableList()

            log("Found ${recognizedPlugins.size} plugins from Polymart")

            val nonPolymart = jars.filter { it.polymartData == null }.map { it.file }.associateBy { it.hash }
            val nonPolymart256 = nonPolymart.mapKeys { it.key.sha256 }

            fun noRecognize(file: File) { unrecognizedPlugins.add(file) }
            API.recognizePlugins(nonPolymart.keys.toList())
                ?.map { (sha256, plugin) -> nonPolymart256[sha256]!! to plugin }
                ?.forEach { (file, recognitionResponse) ->
                    val (sha256, sha512) = file.hash
                    val plugin = recognitionResponse?.plugin
                    val ppl = plugin?.platforms?.best ?: return@forEach noRecognize(file)
                    val version = recognitionResponse.version ?: ppl.newestCompatibleVersion(null, gg.flyte.pluginportal.common.util.currentServerTypePreference(), gg.flyte.pluginportal.common.util.currentMinecraftVersion())?.versionNumber
                    if (version == null) {
                        log("Could not find a compatible version for ${plugin.name} from ${file.name}")
                        return@forEach noRecognize(file)
                    }
                    val local = LocalPlugin(
                        ppl.entryId,
                        ppl.platformId,
                        plugin.name,
                        version,
                        ppl.platform,
                        sha256,
                        sha512,
                        System.currentTimeMillis(),
                        preferredChannel = channel?.takeIf { it.isNotBlank() },
                    )
                    log("Found plugin ${ppl.platform} ${plugin.name} $version from ${file.name}")
                    LocalPluginCache.add(local)
                    recognizedPlugins.add(local)
                    file.renameTo(File(file.parentFile, plugin.getFullDownloadedName(ppl.platform)))
                }

            LocalPluginCache.save()

            async {
                // Load into the marketplace cache.
                MarketplacePluginCache.addRecognizeAllPluginsToCache(recognizedPlugins)
            }

            log("Finished recognizing plugins. Found ${recognizedPlugins.size}/${jars.size}")

            if (recognizedPlugins.isEmpty()) {
                audience.sendInfo("No new plugins recognized.")
            } else {
                val result = mutableListOf<Component>(title("Recognized ${recognizedPlugins.size} of ${jars.size} JARs"))
                recognizedPlugins.forEach { plugin ->
                    result += line(value(plugin.name), body("  ${plugin.version}"), meta("  ${plugin.platform.displayName}"))
                }
                if (unrecognizedPlugins.isNotEmpty()) {
                    result += Component.empty()
                    result += title("Not recognized")
                    unrecognizedPlugins.forEach { file -> result += body(file.name) }
                }
                audience.sendMessage(lines(result))
            }
        }
    }
}
