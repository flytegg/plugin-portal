package gg.flyte.pluginportal.plugin.commands.recognize

import gg.flyte.pluginportal.common.managers.renameManagedJars
import gg.flyte.pluginportal.common.managers.renameRequest
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.managers.ExternalPluginManager
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.util.getPluginYML
import gg.flyte.pluginportal.common.util.pluginIdentity
import gg.flyte.pluginportal.common.util.HashType
import gg.flyte.pluginportal.common.util.isJarFile
import gg.flyte.pluginportal.common.util.isPluginPortal
import gg.flyte.pluginportal.common.v4.JarHashes
import gg.flyte.pluginportal.common.v4.V4Api
import gg.flyte.pluginportal.common.v4.V4Identify
import gg.flyte.pluginportal.common.v4.toLocalPlugin
import gg.flyte.pluginportal.plugin.PortalApplication
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarFile

/** The owner's plugin JARs: [tracked] already has a record; [untracked] has none. Plugin Portal and external plugins are left out. */
data class FolderScan(val tracked: Int, val untracked: Map<File, String>)

/** What one recognition found: plugins now tracked, and JARs the catalog doesn't know. */
data class Recognition(val recognized: List<LocalPlugin>, val unrecognized: List<File>)

object Recognize {

    private val logger get() = PortalApplication.runtime.logger
    private fun log(msg: String) = logger.info("[RECOGNIZE] $msg")

    /** Hashes the plugins folder. Null when there is no plugins folder. */
    fun scanFolder(): FolderScan? {
        val externalHashes = ExternalPluginManager.managedHashes()
        val externalFileNames = ExternalPluginManager.managedFileNames()
        val jars = Constants.INSTALL_DIRECTORY.listFiles()?.filter(File::isJarFile) ?: return null
        var tracked = 0
        val untracked = mutableMapOf<File, String>()
        for (file in jars) {
            val sha256 = PortalApplication.runtime.inventory.jarHash(file) ?: continue
            when {
                sha256.lowercase() in externalHashes || file.name.lowercase() in externalFileNames || file.isPluginPortal -> Unit
                LocalPluginCache.awaitingReview(sha256) -> Unit
                LocalPluginCache.hasPluginByHash(sha256) -> tracked++
                else -> untracked[file] = sha256
            }
        }
        return FolderScan(tracked, untracked)
    }

    /**
     * Tracks every JAR in [files] the catalog knows by its exact file: Polymart's embedded product data, or one
     * `POST /v4/identify` by hash. Never by name. Null when the catalog could not be asked.
     * [renameFiles] renames recognized JARs to Plugin Portal's file names, as `/pp recognizeAll` always has.
     */
    fun recognize(files: Map<File, String>, channel: String?, renameFiles: Boolean): Recognition? {
        val unrecognized = mutableListOf<File>()
        val recognized = mutableListOf<LocalPlugin>()
        val withPolymart = files.keys.associateWith(::getPolymartData)

        withPolymart.forEach { (file, data) ->
            if (data == null) return@forEach
            val project = V4Api.project("polymart:${data.id}").orNull()
            if (project == null) {
                log("Could not detect a database entry for recognised polymart plugin ${data.title} (${data.id})")
                unrecognized += file
                return@forEach
            }
            log("Found Polymart plugin - ID: ${data.id}, Title: ${data.title}, Version: ${data.version}")
            recognized += data.getNewLocalPlugin(project.id, files.getValue(file), HashType.SHA512.hash(file))
                .copy(descriptorIdentity = file.getPluginYML()?.pluginIdentity).also(LocalPluginCache::add)
        }

        val byHash = withPolymart.filterValues { it == null }.keys.associateBy { JarHashes(files.getValue(it), HashType.SHA512.hash(it)) }
        val identified = V4Identify.identify(byHash.keys.toList()) ?: run {
            if (recognized.isNotEmpty()) LocalPluginCache.save()
            return null
        }
        byHash.forEach { (hashes, file) ->
            val local = identified[hashes]?.toLocalPlugin(hashes, channel?.takeIf { it.isNotBlank() })
                ?.copy(descriptorIdentity = file.getPluginYML()?.pluginIdentity)
            if (local == null) {
                unrecognized += file
                return@forEach
            }
            log("Found plugin ${local.platform} ${local.name} ${local.version} from ${file.name}")
            LocalPluginCache.add(local)
            recognized += local
            if (renameFiles) renameManagedJars(listOfNotNull(local.renameRequest(file)))
        }
        LocalPluginCache.save()
        log("Finished recognizing plugins. Found ${recognized.size}/${files.size}")
        return Recognition(recognized, unrecognized)
    }

    /** @return the processed content of the polymart.yml inside a jar, if it exists or null */
    fun getPolymartData(file: File): PolymartFileData? = runCatching {
        JarFile(file).use { jar ->
            val polymartEntry: JarEntry = jar.getJarEntry("polymart.yml") ?: return null
            jar.getInputStream(polymartEntry).use { stream ->
                Yaml().load<Map<String, Any>>(stream.reader())
            }
        }
    }.onFailure {
        logger.warning("Failed to read potential Polymart data from ${file.name}: ${it.message ?: it::class.simpleName}")
    }.getOrNull()?.let { raw ->
        val parsed = parsePolymartData(raw)
        if (parsed == null) logger.severe("Found polymart.yml inside of the jar (${file.name}) but could not read it, please report this as a bug")
        return@let parsed
    }


    private fun parsePolymartData(raw: Map<String, Any>): PolymartFileData? = runCatching {
        val polymartSection = raw["polymart"] as? Map<String, Any>

        val product = polymartSection?.get("product") as? Map<String, Any> ?: return null
        val upload = polymartSection["upload"] as? Map<String, Any>

        val productId = product["id"]?.toString() ?: return null
        val title = product["title"]?.toString() ?: return null
        val version = upload?.get("version")?.toString() ?: "Unknown"

        return@runCatching PolymartFileData(productId, title, version)
    }.onFailure {
        logger.warning("Failed to parse polymart.yml: ${it.message ?: it::class.simpleName}")
    }.getOrNull()

}
