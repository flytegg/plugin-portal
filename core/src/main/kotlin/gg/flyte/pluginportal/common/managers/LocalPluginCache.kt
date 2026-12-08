package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.logging.logText
import com.google.gson.JsonSyntaxException
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.sendFailure
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.util.*
import net.kyori.adventure.audience.Audience
import java.io.File
import java.nio.file.Files

object LocalPluginCache : PluginCache<LocalPlugin>() {
    data class FailedPluginDelete(val file: File, val reason: String)
    private val unsafeDownloadNameChars = Regex("[/\\\\]")

    fun hasPlugin(plugin: Plugin) = any { it.projectId == plugin.id || plugin.isParentOf(it) }
    fun hasPlugin(id: String) = any { it.platformId == id }
    fun hasPlugin(platformId: String, platform: MarketplacePlatform) = any { it.platform == platform && it.platformId == platformId }
    fun hasPluginByHash(sha256: String) = any { it.sha256 == sha256 }
    fun hasManagedDownloadedFile(file: File) = any { plugin ->
        val downloadedName = plugin.name.replace(unsafeDownloadNameChars, "")
        file.name == "[PP] $downloadedName (${plugin.platform}).jar"
    }

    fun fromPlugin(plugin: Plugin): LocalPlugin? = find { it.projectId == plugin.id || plugin.isParentOf(it) }

    fun getAllPluginsAsPlatformIds() = map { PlatformId(it.platformId, it.platform) }

    fun reloadCache() {
        val text = getPluginsFile().readText()
        if (text.isEmpty()) return

        try {
            val plugins = readLocalPluginCache(text)
            clear()
            addAll(plugins)

        } catch (error: JsonSyntaxException) {
            PluginPortalBase.plugin.logger.warning("Reloading plugins.json failed (${error.logText()}); kept the plugins already loaded.")
        }
    }



    fun load() {
        val ppLocalPlugin = LocalPlugin(
            entryId = "68813756d1528bfc8a6782f6",
            platformId = "5qkQnnWO",
            name = "PluginPortal",
            version = PluginPortalBase.plugin.description.version,
            platform = MarketplacePlatform.MODRINTH,
            sha256 = HashType.SHA256.hash(PluginPortalBase.info.pluginJarFile),
            sha512 = HashType.SHA512.hash(PluginPortalBase.info.pluginJarFile),
            installedAt = System.currentTimeMillis(),
        )

        val pluginsInFolder: Map<String, File> = (Constants.INSTALL_DIRECTORY.listFiles().orEmpty().toList() + Constants.UPDATE_DIRECTORY.listFiles().orEmpty().toList())
            .filter(File::isJarFile)
            .associateBy { HashType.SHA256.hash(it) }

        val text = getPluginsFile().readText()
        // If the config is empty, add the local pp plugin
        if (text.isEmpty()) {
            add(ppLocalPlugin)
            return
        }

        try {
            val plugins = readLocalPluginCache(text)

            plugins.forEach { plugin ->
                // Update Plugin Portal's own local cache entry.
                if (plugin.isPluginPortal) {
                    add(ppLocalPlugin)
                // Plugin no longer present in plugins folder upon opening server
                } else if (!pluginsInFolder.containsKey(plugin.sha256)) {
                    PortalLogger.info(PortalLogger.Action.NOTICED_DELETE, "of ${plugin.name} (${plugin.platformId}) while Plugin Portal was Disabled.")
                // BAU
                } else {
                    add(plugin)
                }
            }

            if (none(LocalPlugin::isPluginPortal)) add(ppLocalPlugin)

            save()

            PortalLogger.info(PortalLogger.Action.LOAD_PLUGINS, "Loaded ${plugins.size} plugins from local cache")
        } catch (error: JsonSyntaxException) {
            // Keep the unreadable file for recovery before anything saves over it.
            val file = getPluginsFile()
            val copy = File(file.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}")
            val kept = runCatching { file.copyTo(copy) }.fold({ "Kept a copy as ${copy.name}" }) { "Could not keep a copy (${it.logText()})" }
            PluginPortalBase.plugin.logger.severe("plugins.json could not be read (${error.message}). $kept; run /${PluginPortalBase.plugin.commandName} recognizeAll to rebuild it.")
            if (none(LocalPlugin::isPluginPortal)) add(ppLocalPlugin)
        }
    }

    @Synchronized fun save() {
        val file = getPluginsFile()
        val temporary = Files.createTempFile(file.parentFile.toPath(), ".plugins-", ".json")
        try {
            Files.writeString(temporary, GSON.toJson(toTypedArray().distinctBy { plugin -> plugin.entryId }))
            Files.move(temporary, file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temporary) }
    }


    fun deletePlugin(plugin: LocalPlugin, toDelete: List<File?>): List<FailedPluginDelete> {
        val failedDeletes = toDelete
            .filterNotNull()
            .mapNotNull { file ->
                try {
                    Files.deleteIfExists(file.toPath())
                    null
                } catch (e: Exception) {
                    FailedPluginDelete(file, e.message ?: e.javaClass.simpleName)
                }
            }

        if (failedDeletes.isNotEmpty()) return failedDeletes

        remove(plugin)
        save()
        return emptyList()
    }

    private val pluginsFolder get() = Constants.INSTALL_DIRECTORY
    private val updateFolder get() = Constants.UPDATE_DIRECTORY.apply { mkdirs() }

    /** Resolve installed and staged copies from the verified managed JAR, including after a crash. */
    fun LocalPlugin.managedFiles(): List<File> {
        val anchor = findFile() ?: return emptyList()
        require(!Files.isSymbolicLink(anchor.toPath())) { "Symbolic-link plugin JAR" }
        val metadata = requireNotNull(anchor.getPluginYML()) { "Missing plugin descriptor" }
        val identity = requireNotNull(metadata["id"] ?: metadata["name"]) { "Missing plugin identity" }
        return listOf(pluginsFolder, updateFolder).distinctBy { it.canonicalPath }.flatMap { directory ->
            val matches = directory.listFiles { file -> file.isFile && file.extension == "jar" }.orEmpty().filter { file ->
                val descriptor = file.getPluginYML()
                descriptor != null && (descriptor["id"] ?: descriptor["name"]) == identity
            }
            require(matches.size <= 1) { "Multiple JARs have this plugin identity; inspect them manually" }
            require(matches.none { Files.isSymbolicLink(it.toPath()) }) { "Symbolic-link plugin JAR" }
            matches.toList()
        }
    }

    fun LocalPlugin.findFile(): File? {
        val files = mutableListOf<File>().apply {
            addAll(pluginsFolder.listFiles() ?: emptyArray())
            addAll(updateFolder.listFiles() ?: emptyArray())
        }

        return files.filter { file -> file.isFile }
            .filter { file -> file.name.endsWith(".jar") }
            .firstOrNull { file -> HashType.SHA256.hash(file) == sha256 }
    }

    private fun getPluginsFile() = File(PluginPortalBase.plugin.dataFolder, "plugins.json").createIfNotExists()

    fun searchPluginsWithFeedback(
        audience: Audience,
        name: String,
        nameIsId: Boolean,
        ifSingle: (LocalPlugin) -> Unit, // Sync
        ifMore: (List<LocalPlugin>) -> Unit // Sync
    ) {
        val prefix = if (nameIsId) null else name
        val platformId = if (nameIsId) name else null

        val plugins = if (platformId != null) LocalPluginCache.find { it.platformId == platformId }?.let { listOf(it) }
            ?: listOf()
        else LocalPluginCache.filter { plugin -> plugin.name.startsWith(prefix ?: "", ignoreCase = true) }

        plugins.ifEmpty { return audience.sendFailure("No installed plugin matches \"$name\". See /${PluginPortalBase.plugin.commandName} list.") }

        if (plugins.size == 1) ifSingle.invoke(plugins.first())
        else ifMore.invoke(plugins)
    }
}
