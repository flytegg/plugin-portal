package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.util.HashType
import gg.flyte.pluginportal.common.util.getPluginYML
import gg.flyte.pluginportal.common.util.pluginIdentity
import java.io.File

internal data class ManualUpdateJar(
    val file: File,
    val sha256: String,
    val identity: String,
    val name: String?,
    val version: String?,
)

/** A plugin with more than one JAR in the plugins folder. Updates wait until a restart finds one. */
internal data class DuplicateJars(val plugin: LocalPlugin, val files: List<ManualUpdateJar>) {
    val fileNames get() = files.map { it.file.name }.sorted().joinToString()
    val reason get() = "${plugin.name} has ${files.size} JARs. Remove one and restart.\n$fileNames"
}

internal fun manualUpdateJar(file: File, sha256: String): ManualUpdateJar? {
    val descriptor = file.getPluginYML() ?: return null
    val identity = descriptor.pluginIdentity ?: return null
    return ManualUpdateJar(file, sha256, identity, descriptor["name"]?.toString(), descriptor["version"]?.toString())
}

/**
 * Holds a tracked plugin when the plugins folder has more than one JAR with its hash or its ID, tracked or not:
 * a server loads only one.
 */
internal fun copiesBeside(plugin: LocalPlugin, jars: List<ManualUpdateJar>): DuplicateJars? {
    val files = jars.filter { it.sha256.equals(plugin.sha256, ignoreCase = true) ||
        (plugin.descriptorIdentity != null && it.identity == plugin.descriptorIdentity) }
    return if (files.size > 1) DuplicateJars(plugin.copy(manualUpdateUnresolved = true), files) else null
}

/**
 * Links each tracked plugin whose JAR is gone to the untracked JAR that replaced it: the one with its plugin ID,
 * or its name for entries saved before IDs were recorded (a server loads one plugin per name). A JAR that matches
 * several entries belongs to one with its ID before one matched by name, then to the newest; the others were
 * duplicates. A JAR that only titles of different projects match belongs to none. Two JARs for one plugin hold it.
 */
internal fun reconcileManualUpdates(
    missing: List<LocalPlugin>,
    jars: List<ManualUpdateJar>,
    recovered: (LocalPlugin, ManualUpdateJar) -> Unit,
    duplicates: (DuplicateJars) -> Unit,
    deleted: (LocalPlugin) -> Unit,
) {
    val matches = missing.associateWith { plugin ->
        jars.filter { jar ->
            if (plugin.descriptorIdentity != null) jar.identity == plugin.descriptorIdentity
            else (jar.name ?: jar.identity).equals(plugin.name, ignoreCase = true)
        }
    }
    val owners = jars.associateWith { jar ->
        val claims = matches.filterValues { jar in it }.keys
        // A title can't tell two projects apart, so such a JAR stays untracked for the owner to recognize.
        claims.filter { it.descriptorIdentity == jar.identity }
            .ifEmpty { claims.takeIf { entries -> entries.distinctBy(LocalPlugin::ref).size == 1 }.orEmpty() }
            .maxByOrNull(LocalPlugin::installedAt)
    }
    matches.forEach { (plugin, candidates) ->
        val owned = candidates.filter { owners[it] == plugin }
        when (owned.size) {
            0 -> deleted(plugin)
            1 -> recovered(plugin, owned.single())
            else -> duplicates(DuplicateJars(plugin.copy(manualUpdateUnresolved = true), owned))
        }
    }
}

internal fun LocalPlugin.recoveredWith(jar: ManualUpdateJar) = copy(
    version = jar.version?.takeIf(String::isNotBlank) ?: "Unknown",
    versionId = null,
    sha256 = jar.sha256,
    sha512 = HashType.SHA512.hash(jar.file),
    descriptorIdentity = jar.identity,
    manualUpdateUnresolved = false,
    fileName = null,
)
