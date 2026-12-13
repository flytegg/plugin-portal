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
    internal enum class ManualUpdateConfirmationResult { ACCEPTED, REJECTED, NOT_FOUND, AMBIGUOUS, STALE_FILE }

    @Volatile private var pendingManualUpdates = emptyMap<PlatformId, PendingManualUpdate>()

    fun hasPlugin(plugin: Plugin) = any { it.projectId == plugin.id || plugin.isParentOf(it) }
    fun hasPlugin(id: String) = any { it.platformId == id }
    fun hasPlugin(platformId: String, platform: MarketplacePlatform) = any { it.platform == platform && it.platformId == platformId }
    fun hasPluginByHash(sha256: String) = any { it.sha256.equals(sha256, ignoreCase = true) }

    fun awaitingReview(hash: String) = pendingManualUpdates.values.any { match ->
        match.candidates.any { it.sha256.equals(hash, true) }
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
        pendingManualUpdates = emptyMap()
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
            val jars = pluginJars().associateWith { file ->
                if (file.absoluteFile == PluginPortalBase.info.pluginJarFile.absoluteFile) ppLocalPlugin.sha256
                else requireNotNull(PluginPortalBase.plugin.inventory.jarHash(file)) { "Cannot read ${file.name}" }
            }
            val filesByHash = jars.entries.groupBy({ it.value }, { it.key })
            val (present, missing) = plugins.partition { it.sha256.lowercase() in filesByHash }
            val tracked = present.map { plugin ->
                val file = filesByHash.getValue(plugin.sha256.lowercase()).first()
                plugin.copy(descriptorIdentity = plugin.descriptorIdentity ?: file.getPluginYML()?.pluginIdentity,
                    manualUpdateUnresolved = false,
                    // Releases before 4.0 recorded no name; the name they gave every install still marks it as theirs.
                    fileName = file.name.takeIf {
                        it == plugin.fileName || it == JarNameFormatter.format(plugin.name, plugin.platform.name, plugin.version)
                    })
            }.toMutableList()
            tracked.add(ppLocalPlugin)
            if (missing.isNotEmpty()) {
                val known = tracked.map { it.sha256.lowercase() }.toSet() + ExternalPluginManager.managedHashes()
                val external = ExternalPluginManager.managedFileNames()
                val candidates = jars.mapNotNull { (file, hash) ->
                    if (file.parentFile != pluginsFolder || hash in known || file.name.lowercase() in external ||
                        AdapterPluginCache.hasPluginByHash(hash) || Files.isSymbolicLink(file.toPath())) null
                    else manualUpdateJar(file, hash)
                }
                val pending = mutableMapOf<PlatformId, PendingManualUpdate>()
                reconcileManualUpdates(missing, candidates, recovered = { plugin, jar ->
                    tracked += plugin.recoveredWith(jar)
                    logger.info("Linked ${plugin.name} to ${jar.file.name} by its plugin descriptor.")
                }, review = { match ->
                    tracked += match.plugin
                    pending[match.plugin.platformWithId] = match
                    logger.warning("Review the replacement JAR for ${match.plugin.name} with /${PluginPortalBase.plugin.commandName} manual-update list.")
                }, deleted = { plugin ->
                    PortalLogger.info(PortalLogger.Action.NOTICED_DELETE, "of ${plugin.name} (${plugin.platformId}) while Plugin Portal was disabled.")
                })
                pendingManualUpdates = pending
            }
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

    internal fun getPendingManualUpdates(): List<PendingManualUpdate> = pendingManualUpdates.values.toList()

    internal fun confirmManualUpdate(
        identity: PlatformId,
        hashPrefix: String,
        accept: Boolean,
    ): ManualUpdateConfirmationResult = PluginModificationManager.exclusive {
        if (hashPrefix.length < 8) return ManualUpdateConfirmationResult.NOT_FOUND
        val pending = pendingManualUpdates[identity] ?: return ManualUpdateConfirmationResult.NOT_FOUND
        val candidates = pending.candidates.filter { it.sha256.startsWith(hashPrefix, ignoreCase = true) }.distinctBy { it.sha256 }
        if (candidates.isEmpty()) return ManualUpdateConfirmationResult.NOT_FOUND
        if (candidates.size > 1) return ManualUpdateConfirmationResult.AMBIGUOUS

        val candidate = candidates.single()
        val savedPlugin = firstOrNull { it.platformWithId == identity && it.manualUpdateUnresolved }
            ?: return ManualUpdateConfirmationResult.NOT_FOUND
        val updated = if (accept) {
            if (hasPluginByHash(candidate.sha256) || !candidate.file.isFile || Files.isSymbolicLink(candidate.file.toPath()) ||
                !HashType.SHA256.hash(candidate.file).equals(candidate.sha256, ignoreCase = true)) {
                return ManualUpdateConfirmationResult.STALE_FILE
            }
            savedPlugin.recoveredWith(candidate)
        } else null
        remove(savedPlugin)
        if (updated != null) add(updated)
        pendingManualUpdates = pendingManualUpdates - identity
        save()
        return if (accept) ManualUpdateConfirmationResult.ACCEPTED else ManualUpdateConfirmationResult.REJECTED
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
    fun LocalPlugin.managedFiles(hashes: MutableMap<File, String> = mutableMapOf()): List<File> {
        val anchor = findFile(hashes) ?: return emptyList()
        require(!Files.isSymbolicLink(anchor.toPath())) { "Symbolic-link plugin JAR" }
        val metadata = requireNotNull(anchor.getPluginYML()) { "Missing plugin descriptor" }
        val identity = requireNotNull(metadata.pluginIdentity) { "Missing plugin identity" }
        return listOf(pluginsFolder, updateFolder).distinctBy { it.canonicalPath }.flatMap { directory ->
            val matches = directory.listFiles { file -> file.isFile && file.extension == "jar" }.orEmpty().filter { file ->
                val descriptor = file.getPluginYML()
                descriptor?.pluginIdentity == identity
            }
            require(matches.size <= 1) { "Multiple JARs have this plugin identity; inspect them manually" }
            require(matches.none { Files.isSymbolicLink(it.toPath()) }) { "Symbolic-link plugin JAR" }
            matches.toList()
        }
    }

    private fun pluginJars() = listOf(pluginsFolder, updateFolder).distinctBy { it.canonicalPath }
        .flatMap { it.listFiles().orEmpty().filter(File::isJarFile) }

    fun LocalPlugin.findFile(hashes: MutableMap<File, String> = mutableMapOf()) = pluginJars().firstOrNull { file ->
        hashes.getOrPut(file) { HashType.SHA256.hash(file) }.equals(sha256, ignoreCase = true)
    }

    /**
     * Renames the JARs Plugin Portal named to their configured names. Call it only when no plugin runs: a running
     * plugin reopens its own JAR by path to read bundled files, so a rename while it runs breaks those reads.
     * The hash check skips a file whose update is still staged, because the update folder matches it by name.
     */
    fun applyConfiguredNames() {
        if (!Config.jarNames.renameExisting) return
        val owners = mapNotNull { plugin ->
            val file = plugin.fileName?.let { File(pluginsFolder, it) }?.takeIf(File::isFile) ?: return@mapNotNull null
            val current = PluginPortalBase.plugin.inventory.jarHash(file).equals(plugin.sha256, ignoreCase = true)
            plugin.renameRequest(file)?.takeIf { current }?.let { it to plugin }
        }
        val renamed = renameManagedJars(owners.map { it.first })
        renamed.forEach { (source, target) ->
            val plugin = owners.first { it.first.source.canonicalFile == source }.second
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
