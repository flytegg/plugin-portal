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

internal data class PendingManualUpdate(val plugin: LocalPlugin, val candidates: List<ManualUpdateJar>)

internal fun manualUpdateJar(file: File, sha256: String): ManualUpdateJar? {
    val descriptor = file.getPluginYML() ?: return null
    val identity = descriptor.pluginIdentity ?: return null
    return ManualUpdateJar(file, sha256, identity, descriptor["name"]?.toString(), descriptor["version"]?.toString())
}

/** An automatic match must be unique in both directions, even when two files have identical bytes. */
internal fun reconcileManualUpdates(
    missing: List<LocalPlugin>,
    jars: List<ManualUpdateJar>,
    recovered: (LocalPlugin, ManualUpdateJar) -> Unit,
    review: (PendingManualUpdate) -> Unit,
    deleted: (LocalPlugin) -> Unit,
) {
    val matches = missing.associateWith { plugin ->
        jars.filter { jar ->
            if (plugin.descriptorIdentity != null) jar.identity == plugin.descriptorIdentity
            else (jar.name ?: jar.identity).equals(plugin.name, ignoreCase = true)
        }
    }
    val owners = matches.values.flatten().groupingBy { it }.eachCount()
    matches.forEach { (plugin, candidates) ->
        val only = candidates.singleOrNull()
        when {
            candidates.isEmpty() -> deleted(plugin)
            only != null && owners[only] == 1 && plugin.descriptorIdentity != null -> recovered(plugin, only)
            else -> review(PendingManualUpdate(plugin.copy(manualUpdateUnresolved = true), candidates))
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
