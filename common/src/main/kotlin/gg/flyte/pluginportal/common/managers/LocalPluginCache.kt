package gg.flyte.pluginportal.common.managers

import com.google.gson.JsonSyntaxException
import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.Hash
import gg.flyte.pluginportal.common.EntryIdMap
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.sendFailure
import gg.flyte.pluginportal.common.logging.PortalLogger
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform.*
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.util.*
import net.kyori.adventure.audience.Audience
import java.io.File
import java.nio.file.Files

object LocalPluginCache : PluginCache<LocalPlugin>() {
    data class FailedPluginDelete(val file: File, val reason: String)
    internal enum class ManualUpdateConfirmationResult { ACCEPTED, REJECTED, NOT_FOUND, AMBIGUOUS, STALE_FILE }

    private val pendingManualUpdates = mutableMapOf<PlatformId, PendingManualUpdate>()

    fun hasPlugin(plugin: Plugin) = any(plugin::isParentOf)
    fun hasPlugin(id: String) = any { it.platformId == id }
    fun hasPlugin(platformId: String, platform: MarketplacePlatform) = any { it.platform == platform && it.platformId == platformId }
    fun hasPluginByHash(sha256: String) = any { it.sha256.equals(sha256, ignoreCase = true) }
    fun hasManagedDownloadedFile(file: File): Boolean {
        if (!file.isFile) return false
        val hash = runCatching { HashType.SHA256.hash(file) }.getOrNull() ?: return false
        return hasPluginByHash(hash)
    }

    fun fromPlugin(plugin: Plugin): LocalPlugin? = find(plugin::isParentOf)

    fun getAllPluginsAsPlatformIds() = map { PlatformId(it.platformId, it.platform) }
    fun getEntryIdMap(): EntryIdMap = groupBy { it.platform }
        .mapValues { (_, plugins) -> plugins.filter(LocalPlugin::hasResolvedEntryId).map(LocalPlugin::entryId) }
        .let { EntryIdMap(it[MODRINTH] ?: listOf(), it[HANGAR] ?: listOf(), it[SPIGOTMC] ?: listOf(), it[POLYMART] ?: listOf()) }

    fun reloadCache() {
        val text = getPluginsFile().readText()
        if (text.isEmpty()) return

        try {
            clear()
            val migration = readPlugins(text)
            addAll(migration.plugins)
            if (migration.migratedCount > 0) save()

        } catch (_: JsonSyntaxException) {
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

        val jarsInFolder = Constants.INSTALL_DIRECTORY
            .listFiles()
            ?.filter(File::isJarFile)
            ?.map { file -> file to HashType.SHA256.hash(file).lowercase() }
            .orEmpty()
        val filesByHash = jarsInFolder.groupBy({ it.second }, { it.first })

        val text = getPluginsFile().readText()
        // If the config is empty, add the local pp plugin
        if (text.isEmpty()) {
            add(ppLocalPlugin)
            return
        }

        try {
            val migration = readPlugins(text)
            val plugins = migration.plugins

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
            val candidateHashes = candidateFiles.map { (file, hash) -> Hash(hash, HashType.SHA512.hash(file)) }
            val recognition = if (stalePlugins.isNotEmpty() && candidateFiles.isNotEmpty()) {
                API.recognizePlugins(candidateHashes)
            } else null
            val candidateJars = candidateFiles.mapIndexed { index, (file, hash) ->
                val response = recognition?.entries
                    ?.firstOrNull { (key, _) -> key.equals(hash, ignoreCase = true) }
                    ?.value
                val responseMatchesHash = response?.matchedSha256.isNullOrBlank() ||
                    response?.matchedSha256.equals(hash, ignoreCase = true)
                val recognized = response
                    ?.takeIf { responseMatchesHash }
                    ?.asRecognizedJar()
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
        } catch (_: JsonSyntaxException) {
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

    private fun readPlugins(text: String): LocalPluginCacheMigrationResult {
        val migration = migrateLocalPluginCache(text) { platformIds ->
            val pluginsByPlatform = API.getAllPluginsByPlatformIds(platformIds) ?: return@migrateLocalPluginCache emptyMap()
            platformIds.mapNotNull { identity ->
                val entryId = pluginsByPlatform[identity.platform]
                    ?.get(identity.platformId)
                    ?.platform(identity.platform)
                    ?.entryId
                entryId?.let { identity to it }
            }.toMap()
        }

        if (migration.migratedCount > 0) {
            PluginPortalBase.plugin.logger.info("Migrated ${migration.migratedCount} legacy Plugin Portal cache entries.")
        }
        if (migration.unresolvedCount > 0) {
            PluginPortalBase.plugin.logger.warning(
                "Could not resolve ${migration.unresolvedCount} legacy cache entry IDs; retained those plugins and will retry later."
            )
        }
        return migration
    }

    fun save() {
        async {
            val text = GSON.toJson(toTypedArray().distinctBy { plugin -> plugin.entryId })
            getPluginsFile().writeText(text)
        }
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

    fun LocalPlugin.installUpdate(
        initiator: Audience,
        ignoreOutdated: Boolean = false,
        marketplacePlugin: Plugin? = null,
        targetVersionOverride: Version? = null,
        preferredChannelOverride: String? = null,
        excludedFromUpdatesOverride: Boolean = excludedFromUpdates,
    ): ActionResponse<LocalPlugin> {
        if (manualUpdateUnresolved) {
            return ActionResponseString(false, "Cannot update $name until its manually replaced JAR is identified or rejected by an administrator.")
        }

        val target = "$name with ID $platformId on $platform"
        val marketplacePlugin: Plugin = marketplacePlugin
            ?: MarketplacePluginCache.getCachedPluginById(platform, platformId)
            ?: return run { // They possibly manually changed ID or our database down?
                ServerTelemetryManager.recordManagedPluginUpdateFailed()
                PortalLogger.log(initiator, PortalLogger.Action.FAILED_UPDATE, target)
                ActionResponseString(false, "Could not find plugin in marketplace ($target)")
            }

        val targetVersion = targetVersionOverride ?: targetUpdateVersion(marketplacePlugin, includeCurrent = ignoreOutdated)
            ?: return ActionResponseString(false, "No compatible version found for ${preferredChannel ?: "the default channel"}")

        if (!ignoreOutdated && matchesVersion(targetVersion)) return ActionResponseString(false, "Plugin is already up to date")

        val newPlugin = marketplacePlugin.download(
            update = true,
            marketplacePlatform = platform,
            audience = initiator,
            version = targetVersion,
            preferredChannel = preferredChannelOverride ?: preferredChannel ?: targetVersion.releaseChannel,
            excludedFromUpdates = excludedFromUpdatesOverride,
        )
//        val response = MarketplacePluginCache.installPlugin(initiator, marketplacePlugin, platform, Constants.UPDATE_DIRECTORY)

        if (newPlugin != null) {
            remove(this) // From local plugin cache, as install adds the new version
            addToUpdatedPluginMap(newPlugin, this)
            save()
            PortalLogger.log(initiator, PortalLogger.Action.UPDATE, target)
            DiscordWebhookNotifier.managedPluginUpdated(
                this,
                newPlugin,
                targetVersion,
                marketplacePlugin.platform(platform)?.webpageURL,
            )
            return ActionResponseString<LocalPlugin>(true, null, newPlugin)
        } else {
            ServerTelemetryManager.recordManagedPluginUpdateFailed()
            PortalLogger.log(initiator, PortalLogger.Action.FAILED_UPDATE, target)
            return ActionResponseString<LocalPlugin>(false, "Plugin failed to update", null)
        }

    }

    private val updatedPluginMap: HashMap<LocalPlugin, File?> = hashMapOf()
    fun addToUpdatedPluginMap(newPlugin: LocalPlugin, oldPlugin: LocalPlugin) { updatedPluginMap[newPlugin] = oldPlugin.findFile() }
    /**
     * @return The file for the currently installed version of this plugin, if this [LocalPlugin] was installed via an update,
     *             otherwise null
     */
    fun LocalPlugin.popCurrentVersionFile() = updatedPluginMap.remove(this)

    private val pluginsFolder = File("plugins")
    private val updateFolder = File(pluginsFolder, "update").apply { if (!exists()) mkdirs() }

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

    private fun API.PluginRecognitionResponse.asRecognizedJar(): RecognizedJar? {
        val plugin = plugin ?: return null
        val version = version?.takeIf(String::isNotBlank) ?: return null
        return RecognizedJar(
            pluginName = plugin.name,
            version = version,
            platforms = plugin.platforms.asList().associate { platform ->
                platform.platform to RecognizedPlatformIdentity(platform.platformId, platform.entryId)
            },
        )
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

        plugins.ifEmpty { return audience.sendFailure("No plugins found") }

        if (plugins.size == 1) ifSingle.invoke(plugins.first())
        else ifMore.invoke(plugins)
    }
}
