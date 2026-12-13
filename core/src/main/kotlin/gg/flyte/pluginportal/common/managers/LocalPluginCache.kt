package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.logging.logText
import com.google.gson.JsonSyntaxException
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.v4.JarHashes
import gg.flyte.pluginportal.common.v4.V4Identify
import gg.flyte.pluginportal.common.v4.legacyEntryId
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

    private val pendingManualUpdates = mutableMapOf<PlatformId, PendingManualUpdate>()

    fun hasPlugin(plugin: Plugin) = any { it.projectId == plugin.id || plugin.isParentOf(it) }
    fun hasPlugin(id: String) = any { it.platformId == id }
    fun hasPlugin(platformId: String, platform: MarketplacePlatform) = any { it.platform == platform && it.platformId == platformId }
    fun hasPluginByHash(sha256: String) = any { it.sha256.equals(sha256, ignoreCase = true) }
    fun hasManagedDownloadedFile(file: File): Boolean {
        if (!file.isFile) return false
        val hash = runCatching { HashType.SHA256.hash(file) }.getOrNull() ?: return false
        return hasPluginByHash(hash)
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
        pendingManualUpdates.clear()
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

        val jarsInFolder = (Constants.INSTALL_DIRECTORY.listFiles().orEmpty().toList() + Constants.UPDATE_DIRECTORY.listFiles().orEmpty().toList())
            .filter(File::isJarFile)
            .map { file -> file to HashType.SHA256.hash(file).lowercase() }
            .orEmpty()
        val filesByHash = jarsInFolder.groupBy({ it.second }, { it.first })

        val text = getPluginsFile().readText()
        // If the config is empty, add the local pp plugin
        if (text.isEmpty()) {
            add(ppLocalPlugin)
            return
        }

        try {
            val plugins = readLocalPluginCache(text)

            val stalePlugins = plugins.filter { !it.isPluginPortal && it.sha256.lowercase() !in filesByHash }
            val cachedHashes = plugins.map { it.sha256.lowercase() }.toSet() + ppLocalPlugin.sha256.lowercase()
            val candidateFiles = jarsInFolder
                .filter { (_, hash) -> hash !in cachedHashes }
                .distinctBy { it.second }
            val deletedIdentities = if (candidateFiles.isEmpty()) {
                stalePlugins.map { PlatformId(it.platformId, it.platform) }.toSet()
            } else {
                emptySet()
            }
            val candidateHashes = candidateFiles.map { (file, hash) -> JarHashes(hash, HashType.SHA512.hash(file)) }
            val recognition = if (stalePlugins.isNotEmpty() && candidateFiles.isNotEmpty()) {
                V4Identify.identify(candidateHashes)
            } else null
            val candidateJars = candidateFiles.mapIndexed { index, (file, hash) ->
                val recognized = recognition?.get(candidateHashes[index])?.let {
                    RecognizedJar(it.project.name, it.version, mapOf(it.marketplace to
                        RecognizedPlatformIdentity(it.listingId, legacyEntryId(it.marketplace, it.listingId))))
                }
                ManualUpdateJar(
                    file = file,
                    sha256 = hash,
                    sha512 = candidateHashes[index].sha512,
                    metadata = JarPluginMetadataReader.read(file),
                    recognized = recognized,
                )
            }
            val reconciliation = reconcileManualUpdates(stalePlugins, candidateJars)
            reconciliation.pending.forEach { pending ->
                pendingManualUpdates[PlatformId(pending.plugin.platformId, pending.plugin.platform)] = pending
            }
            reconciliation.unresolved.forEach { plugin ->
                if (candidateFiles.isEmpty()) {
                    PortalLogger.info(
                        PortalLogger.Action.NOTICED_DELETE,
                        "of ${plugin.name} (${plugin.platformId}) after its managed JAR disappeared from the plugins folder."
                    )
                } else {
                    PluginPortalBase.plugin.logger.warning(
                        "Unable to safely reconcile the changed JAR for ${plugin.name} (${plugin.platformId}); " +
                            "keeping its cache entry unresolved."
                    )
                }
            }

            val recovered = reconciliation.recovered.associateBy { PlatformId(it.plugin.platformId, it.plugin.platform) }
            val finalPlugins = plugins.mapNotNull { saved ->
                val identity = PlatformId(saved.platformId, saved.platform)
                if (saved.isPluginPortal || identity in deletedIdentities) return@mapNotNull null

                val currentFile = filesByHash[saved.sha256.lowercase()]?.firstOrNull()
                val enriched = currentFile?.let { saved.withDescriptorMetadata(JarPluginMetadataReader.read(it)) } ?: saved
                val recoveredJar = recovered[PlatformId(saved.platformId, saved.platform)]?.jar
                when {
                    recoveredJar != null -> enriched.recoveredWith(recoveredJar)
                    currentFile != null -> enriched.copy(manualUpdateUnresolved = false)
                    else -> enriched.copy(manualUpdateUnresolved = true)
                }
            }.toMutableList().apply { add(ppLocalPlugin) }

            clear()
            addAll(finalPlugins)
            migrateExistingManagedJarNames(finalPlugins, filesByHash)

            reconciliation.recovered.forEach { recoveredPlugin ->
                PluginPortalBase.plugin.logger.info(
                    "Reconciled manually replaced ${recoveredPlugin.plugin.name} JAR using " +
                        if (recoveredPlugin.jar.recognized != null) "marketplace hash recognition."
                        else "its unique saved plugin descriptor."
                )
            }
            reconciliation.pending.forEach { pending ->
                PluginPortalBase.plugin.logger.warning(
                    "Could not safely match a replacement JAR for ${pending.plugin.name} (${pending.plugin.platformId}). " +
                        "Review candidates with /pp manual-update list."
                )
            }

            save()

            PortalLogger.info(PortalLogger.Action.LOAD_PLUGINS, "Loaded ${finalPlugins.size} plugins from local cache")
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
    ): ManualUpdateConfirmationResult {
        if (hashPrefix.length < 8) return ManualUpdateConfirmationResult.NOT_FOUND
        val pending = pendingManualUpdates[identity] ?: return ManualUpdateConfirmationResult.NOT_FOUND
        val candidates = pending.candidates.filter { it.sha256.startsWith(hashPrefix, ignoreCase = true) }
        if (candidates.isEmpty()) return ManualUpdateConfirmationResult.NOT_FOUND
        if (candidates.size > 1) return ManualUpdateConfirmationResult.AMBIGUOUS

        val candidate = candidates.single()
        if (!candidate.file.isFile || !HashType.SHA256.hash(candidate.file).equals(candidate.sha256, ignoreCase = true)) {
            return ManualUpdateConfirmationResult.STALE_FILE
        }

        val savedPlugin = firstOrNull { it.platform == identity.platform && it.platformId == identity.platformId }
            ?: pending.plugin
        if (accept) {
            remove(savedPlugin)
            add(savedPlugin.recoveredWith(candidate))
        } else {
            remove(savedPlugin)
        }
        pendingManualUpdates.remove(identity)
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
            .filter { file -> file.name.endsWith(".jar", ignoreCase = true) }
            .firstOrNull { file -> HashType.SHA256.hash(file).equals(sha256, ignoreCase = true) }
    }

    private fun LocalPlugin.withDescriptorMetadata(metadata: JarPluginMetadata?): LocalPlugin = copy(
        descriptorName = descriptorName ?: metadata?.name,
        descriptorMainClass = descriptorMainClass ?: metadata?.mainClass,
        descriptorVersion = descriptorVersion ?: metadata?.version,
    )

    private fun migrateExistingManagedJarNames(plugins: List<LocalPlugin>, filesByHash: Map<String, List<File>>) {
        val paperRuntime = isPaperRuntime()
        val renameExisting = Config.shouldRenameExistingJars()
        if (!paperRuntime || !renameExisting) return

        val requests = plugins.mapNotNull { plugin ->
            if (plugin.isPluginPortal || plugin.manualUpdateUnresolved) return@mapNotNull null
            val file = filesByHash[plugin.sha256.lowercase()]?.firstOrNull() ?: return@mapNotNull null
            JarRenameRequest(
                source = file,
                targetName = Config.getJarName(plugin.platform, plugin.platformId, plugin.name, plugin.version),
            )
        }
        if (requests.isEmpty()) return

        val result = migrateManagedJars(Constants.INSTALL_DIRECTORY, requests, paperRuntime, renameExisting)
        result.renamed.forEach { (source, target) ->
            PluginPortalBase.plugin.logger.info("Renamed managed plugin JAR ${source.name} to ${target.name}.")
        }
        result.conflicts.forEach { issue ->
            PluginPortalBase.plugin.logger.warning(
                "Could not rename managed plugin JAR ${issue.source.name} to ${issue.target?.name ?: "its configured name"}: " +
                    "${issue.reason}. The existing file was left unchanged."
            )
        }
        result.failures.forEach { issue ->
            val sourceStatus = if (issue.source.exists()) "The existing file was left unchanged." else "Check the file location manually."
            PluginPortalBase.plugin.logger.warning(
                "Could not process managed plugin JAR ${issue.source.name} for migration: ${issue.reason}. $sourceStatus"
            )
        }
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
