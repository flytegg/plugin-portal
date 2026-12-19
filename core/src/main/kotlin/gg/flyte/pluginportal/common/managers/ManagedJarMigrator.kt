package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.util.isPluginPortal
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal data class JarRenameRequest(
    val source: File,
    val targetName: String,
)

internal data class JarRenameIssue(
    val source: File,
    val target: File?,
    val reason: String,
)

internal data class JarMigrationResult(
    val renamed: List<Pair<File, File>>,
    val unchanged: List<File>,
    val conflicts: List<JarRenameIssue>,
    val failures: List<JarRenameIssue>,
)

/**
 * [reservedNames] are lowercase names something else claims: a staged update replaces the plugin JAR with its
 * name at the next start, and an external source owns its configured file. Neither side of a rename may use one.
 */
internal fun migrateManagedJars(
    pluginDirectory: File,
    requests: List<JarRenameRequest>,
    reservedNames: Set<String> = emptySet(),
): JarMigrationResult {
    data class Plan(val source: File, val target: File)

    val root = pluginDirectory.canonicalFile
    val plans = mutableListOf<Plan>()
    val unchanged = mutableListOf<File>()
    val conflicts = mutableListOf<JarRenameIssue>()
    val failures = mutableListOf<JarRenameIssue>()

    requests.forEach { request ->
        if (Files.isSymbolicLink(request.source.toPath())) {
            failures += JarRenameIssue(request.source, null, "The source is a symbolic link")
            return@forEach
        }
        val source = request.source.canonicalFile
        if (!source.isFile || source.parentFile != root) {
            failures += JarRenameIssue(request.source, null, "The source is missing or is outside the plugins directory")
            return@forEach
        }
        if (
            request.targetName.isBlank() || File(request.targetName).name != request.targetName ||
            '\\' in request.targetName
        ) {
            failures += JarRenameIssue(source, null, "The resolved filename is not a single safe path component")
            return@forEach
        }
        if (!request.targetName.endsWith(".jar", ignoreCase = true)) {
            failures += JarRenameIssue(source, null, "The resolved filename does not end in .jar")
            return@forEach
        }

        val target = File(root, request.targetName)
        if (target == source) {
            unchanged += source
            return@forEach
        }
        plans += Plan(source, target)
    }

    val duplicateTargets = plans
        .groupBy { it.target.path.lowercase(Locale.ROOT) }
        .filterValues { it.size > 1 }
        .keys
    val duplicateSources = plans
        .groupBy { it.source.path.lowercase(Locale.ROOT) }
        .filterValues { it.size > 1 }
        .keys
    plans.forEach { plan ->
        when {
            plan.source.path.lowercase(Locale.ROOT) in duplicateSources ->
                conflicts += JarRenameIssue(plan.source, plan.target, "The same managed JAR is assigned more than one destination")
            plan.target.path.lowercase(Locale.ROOT) in duplicateTargets ->
                conflicts += JarRenameIssue(plan.source, plan.target, "Multiple managed JARs resolve to this destination")
            plan.source.name.lowercase(Locale.ROOT) in reservedNames ->
                conflicts += JarRenameIssue(plan.source, plan.target, "An update for it is staged; it is renamed at a later stop")
            plan.target.name.lowercase(Locale.ROOT) in reservedNames ->
                conflicts += JarRenameIssue(plan.source, plan.target, "A staged update or an external source uses that name")
            Files.exists(plan.target.toPath(), NOFOLLOW_LINKS) ->
                conflicts += JarRenameIssue(plan.source, plan.target, "The destination already exists; it will not be overwritten")
        }
    }

    val blockedSources = conflicts.map { it.source }.toSet()
    val renamed = mutableListOf<Pair<File, File>>()
    plans.filterNot { it.source in blockedSources }.forEach { plan ->
        try {
            Files.move(plan.source.toPath(), plan.target.toPath())
            renamed += plan.source to plan.target
        } catch (error: java.io.IOException) {
            if (Files.exists(plan.target.toPath(), NOFOLLOW_LINKS)) {
                conflicts += JarRenameIssue(
                    plan.source,
                    plan.target,
                    "The destination appeared during migration; it was not overwritten",
                )
            } else {
                failures += JarRenameIssue(
                    plan.source,
                    plan.target,
                    error.message ?: error::class.simpleName ?: "Unknown filesystem error",
                )
            }
        }
    }

    return JarMigrationResult(renamed, unchanged, conflicts, failures)
}

internal fun LocalPlugin.renameRequest(file: File): JarRenameRequest? {
    if (isPluginPortal || manualUpdateUnresolved || file.parentFile != Constants.INSTALL_DIRECTORY) return null
    return JarRenameRequest(file, Config.jarNames.fileName(name, platform, version))
}

/** Renames what it can, logs the rest, and returns each renamed source with its new file. */
internal fun renameManagedJars(requests: List<JarRenameRequest>): List<Pair<File, File>> {
    if (requests.isEmpty()) return emptyList()
    val logger = PluginPortalBase.plugin.logger
    val reserved = Constants.UPDATE_DIRECTORY.list().orEmpty().map { it.lowercase(Locale.ROOT) }.toSet() +
        ExternalPluginManager.managedFileNames()
    val result = migrateManagedJars(Constants.INSTALL_DIRECTORY, requests, reserved)
    result.renamed.forEach { (source, target) -> logger.info("Renamed ${source.name} to ${target.name}.") }
    (result.conflicts + result.failures).forEach { issue ->
        val destination = issue.target?.let { " to ${it.name}" }.orEmpty()
        logger.warning("Could not rename ${issue.source.name}$destination. ${issue.reason}.")
    }
    return result.renamed
}
