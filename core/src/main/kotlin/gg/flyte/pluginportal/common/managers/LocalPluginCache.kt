package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.logging.logText
import com.google.gson.JsonSyntaxException
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.plugin.adapters.AdapterPluginCache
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

    @Volatile private var duplicateJars = emptyMap<PlatformId, DuplicateJars>()

    fun hasPlugin(plugin: Plugin) = any { it.projectId == plugin.id || plugin.isParentOf(it) }
    fun hasPlugin(id: String) = any { it.platformId == id }
    fun hasPlugin(platformId: String, platform: MarketplacePlatform) = any { it.platform == platform && it.platformId == platformId }
    fun hasPluginByHash(sha256: String) = any { it.sha256.equals(sha256, ignoreCase = true) }

    /**
     * Whether a JAR in the plugins folder is tracked: by its hash, or as the installed side of a tracked update
     * staged under its name, which replaces it at the next start.
     */
    fun isTracked(file: File, sha256: String) = hasPluginByHash(sha256) || (file.parentFile == pluginsFolder &&
        File(updateFolder, file.name).takeIf(File::isFile)?.let(PluginPortalBase.plugin.inventory::jarHash)?.let(::hasPluginByHash) == true)

    /** The held plugin whose duplicate JARs include this file. */
    internal fun duplicateJar(hash: String) = duplicateJars.values.firstOrNull { held -> held.files.any { it.sha256.equals(hash, true) } }

    internal fun duplicatesOf(plugin: LocalPlugin) = duplicateJars[plugin.platformWithId]

    /** Why a held plugin is not updated. */
    fun heldReason(plugin: LocalPlugin) = duplicatesOf(plugin)?.reason ?: "${plugin.name} has more than one JAR. Remove one and restart."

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
        duplicateJars = emptyMap()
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

        val text = getPluginsFile().readText()
        // If the config is empty, add the local pp plugin
        if (text.isEmpty()) {
            add(ppLocalPlugin)
            return
        }

        try {
            val plugins = readLocalPluginCache(text).filterNot { it.isPluginPortal }
            val files = pluginJars() ?: run {
                clear()
                addAll(plugins)
                add(ppLocalPlugin)
                return
            }
            val unreadable = mutableSetOf<String>()
            val jars = buildMap {
                for (file in files) {
                    val hash = if (file.absoluteFile == PluginPortalBase.info.pluginJarFile.absoluteFile) ppLocalPlugin.sha256
                        else PluginPortalBase.plugin.inventory.jarHash(file)
                    if (hash != null) put(file, hash) else {
                        unreadable += file.name
                        logger.warning("Could not read ${file.name}. Check file permissions and restart.")
                    }
                }
            }
            val filesByHash = jars.entries.groupBy({ it.value }, { it.key })
            val (present, missing) = plugins.partition { it.sha256.lowercase() in filesByHash }
            val known = present.map { it.sha256.lowercase() }.toSet()
            val externalHashes = ExternalPluginManager.managedHashes()
            val externalNames = ExternalPluginManager.managedFileNames()
            // The plugins this folder loads, less Plugin Portal, other managers' JARs, and the installed side of a
            // tracked update staged under its name (the next start replaces it).
            val loaded = jars.mapNotNull { (file, hash) ->
                if (file.parentFile != pluginsFolder || hash == ppLocalPlugin.sha256 || hash in externalHashes ||
                    file.name.lowercase() in externalNames || AdapterPluginCache.hasPluginByHash(hash) ||
                    Files.isSymbolicLink(file.toPath()) || file.name in unreadable || jars[File(updateFolder, file.name)] in known) null
                else manualUpdateJar(file, hash)
            }
            val untracked = loaded.filterNot { it.sha256 in known }
            val held = mutableMapOf<PlatformId, DuplicateJars>()
            fun hold(match: DuplicateJars): LocalPlugin {
                held[match.plugin.platformWithId] = match
                logger.warning(match.reason)
                return match.plugin
            }
            val tracked = present.map { plugin ->
                val hash = plugin.sha256.lowercase()
                val files = filesByHash.getValue(hash)
                val file = files.first()
                val kept = plugin.copy(descriptorIdentity = plugin.descriptorIdentity ?: file.getPluginYML()?.pluginIdentity,
                    manualUpdateUnresolved = false,
                    // Releases before 4.0 recorded no name; the name they gave every install still marks it as theirs.
                    fileName = file.name.takeIf {
                        it == plugin.fileName || it == JarNameFormatter.format(plugin.name, plugin.platform.name, plugin.version)
                    })
                copiesBeside(kept, loaded)?.let(::hold) ?: kept
            }.toMutableList()
            tracked.add(ppLocalPlugin)
            val claimed = held.values.flatMap { it.files }.toSet()
            reconcileManualUpdates(missing, untracked - claimed, recovered = { plugin, jar ->
                tracked += plugin.recoveredWith(jar)
                logger.info("Linked ${plugin.name} to ${jar.file.name} by its plugin descriptor.")
            }, duplicates = { tracked += hold(it) }, deleted = { plugin ->
                // Even a named JAR may have been renamed while the server was stopped.
                if (unreadable.isNotEmpty()) tracked += plugin
                else PortalLogger.info(PortalLogger.Action.NOTICED_DELETE, "of ${plugin.name} (${plugin.platformId}) while Plugin Portal was disabled.")
            })
            duplicateJars = held
            clear()
            addAll(tracked)
            save()
            PortalLogger.info(PortalLogger.Action.LOAD_PLUGINS, "Loaded ${tracked.size} plugins from local cache")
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
        // Every writer saves here, so the file and the dashboard never get a channel only 4.0 understands.
        forEach { it.preferredChannel = it.channelFor3x() }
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
    private val updateFolder get() = Constants.UPDATE_DIRECTORY

    /** Resolve installed and staged copies from the verified managed JAR, including after a crash. */
    fun LocalPlugin.managedFiles(hashes: MutableMap<File, String> = mutableMapOf()): List<File> {
        val jars = requirePluginJars()
        val anchor = findFile(jars, hashes) ?: return emptyList()
        require(!Files.isSymbolicLink(anchor.toPath())) { "Symbolic-link plugin JAR" }
        val metadata = requireNotNull(anchor.getPluginYML()) { "Missing plugin descriptor" }
        val identity = requireNotNull(metadata.pluginIdentity) { "Missing plugin identity" }
        return jars.groupBy { it.parentFile }.values.flatMap { files ->
            val matches = files.filter { file ->
                val descriptor = if (file == anchor) metadata else file.getPluginYML()
                // Never remove just one half of an installed/staged pair.
                require(file.name != anchor.name || descriptor != null) { readFailure() }
                descriptor?.pluginIdentity == identity
            }
            require(matches.size <= 1) { "Multiple JARs have this plugin identity; inspect them manually" }
            require(matches.none { Files.isSymbolicLink(it.toPath()) }) { "Symbolic-link plugin JAR" }
            matches
        }
    }

    private fun pluginJars(): List<File>? {
        val installed = pluginsFolder.listPluginJars() ?: return null
        // A server with no staged updates need not have an update folder yet.
        if (Files.notExists(updateFolder.toPath()) || updateFolder.canonicalFile == pluginsFolder.canonicalFile) return installed
        return installed + (updateFolder.listPluginJars() ?: return null)
    }

    private fun LocalPlugin.readFailure() = "Could not verify $name's JAR. Check file permissions and try again."

    private fun LocalPlugin.requirePluginJars() = requireNotNull(pluginJars()) {
        "Could not list JARs for $name. Check folder permissions and try again."
    }

    fun LocalPlugin.findFile(hashes: MutableMap<File, String> = mutableMapOf()) = findFile(requirePluginJars(), hashes)

    private fun LocalPlugin.findFile(files: List<File>, hashes: MutableMap<File, String>): File? {
        val unreadable = mutableListOf<String>()
        for (file in files) {
            // Verify current bytes before overwriting or deleting, even if size and modification time are unchanged.
            val hash = HashType.SHA256.hashOrNull(file)
            if (hash == null) {
                unreadable += file.name
                continue
            }
            hashes[file] = hash
            if (hash.equals(sha256, ignoreCase = true)) return file
        }
        // The JAR may be one of the files that can't be read, so name them.
        require(unreadable.isEmpty()) {
            "Could not verify $name's JAR: ${unreadable.joinToString()} can't be read. Check file permissions and try again."
        }
        return null
    }

    /**
     * With RenameExisting on, renames every JAR Plugin Portal tracks to its configured name, however it got there.
     * It is off by default because it renames files owners named. Call it only as the server stops. Plugins that
     * stop after Plugin Portal keep reading classes from the JAR they already opened; only one that reopens its JAR
     * by path while it stops misses it. Untested on Windows, which can refuse to rename an open file.
     * A rename is a plugin change that never waits for another: if one is still running, the names change at a later stop.
     */
    fun applyConfiguredNames() {
        if (!Config.jarNames.renameExisting) return
        val ran = PluginModificationManager.tryExclusive(::renameTrackedJars)
        if (!ran) logger.info("Kept JAR names for now: a plugin change was still running.")
    }

    private fun renameTrackedJars() {
        // Hashed now, not from the startup cache: a file may have been replaced by hand since. Each JAR is hashed at
        // most once, and only when a plugin's recorded file doesn't settle it.
        val byHash by lazy { pluginsFolder.listPluginJars().orEmpty().groupBy { HashType.SHA256.hashOrNull(it)?.lowercase() } }
        val requests = mapNotNull { plugin ->
            if (plugin.isPluginPortal || plugin.manualUpdateUnresolved) return@mapNotNull null
            val recorded = plugin.fileName?.let { File(pluginsFolder, it) }?.takeIf(File::isFile)
            if (recorded?.name == Config.jarNames.fileName(plugin.name, plugin.platform, plugin.version)) return@mapNotNull null
            val file = recorded?.takeIf { HashType.SHA256.hashOrNull(it).equals(plugin.sha256, ignoreCase = true) }
                ?: byHash[plugin.sha256.lowercase()]?.firstOrNull()
            if (file == null) {
                logger.info("Kept ${plugin.name}'s JAR name: no file in the plugins folder matches the JAR Plugin Portal tracks.")
                return@mapNotNull null
            }
            plugin.renameRequest(file)?.takeIf { it.targetName != file.name }?.let { it to plugin }
        }
        val renamed = renameManagedJars(requests.map { it.first })
        renamed.forEach { (source, target) ->
            val plugin = requests.first { it.first.source.canonicalFile == source }.second
            remove(plugin)
            add(plugin.copy(fileName = target.name))
        }
        if (renamed.isNotEmpty()) save()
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
