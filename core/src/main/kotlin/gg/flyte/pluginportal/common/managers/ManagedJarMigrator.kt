package gg.flyte.pluginportal.common.managers

import java.io.File
import java.nio.file.Files
import java.util.Locale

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

internal fun migrateManagedJars(
    pluginDirectory: File,
    requests: List<JarRenameRequest>,
    paperRuntime: Boolean = true,
    renameExisting: Boolean = true,
): JarMigrationResult {
    if (!paperRuntime || !renameExisting) {
        return JarMigrationResult(emptyList(), requests.map(JarRenameRequest::source), emptyList(), emptyList())
    }

    data class Plan(val source: File, val target: File)

    val root = pluginDirectory.canonicalFile
    val plans = mutableListOf<Plan>()
    val unchanged = mutableListOf<File>()
    val conflicts = mutableListOf<JarRenameIssue>()
    val failures = mutableListOf<JarRenameIssue>()

    requests.forEach { request ->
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

        val target = File(root, request.targetName).canonicalFile
        if (target.parentFile != root) {
            failures += JarRenameIssue(source, target, "The resolved destination is outside the plugins directory")
            return@forEach
        }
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
            plan.target.exists() ->
                conflicts += JarRenameIssue(plan.source, plan.target, "The destination already exists; it will not be overwritten")
        }
    }

    val blockedSources = conflicts.map { it.source }.toSet()
    val renamed = mutableListOf<Pair<File, File>>()
    plans.filterNot { it.source in blockedSources }.forEach { plan ->
        try {
            Files.move(plan.source.toPath(), plan.target.toPath())
            renamed += plan.source to plan.target
        } catch (error: Exception) {
            if (plan.target.exists()) {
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