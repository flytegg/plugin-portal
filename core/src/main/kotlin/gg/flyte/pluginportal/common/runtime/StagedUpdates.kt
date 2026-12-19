package gg.flyte.pluginportal.common.runtime

import gg.flyte.pluginportal.common.logging.logText
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.getPluginYML
import gg.flyte.pluginportal.common.util.pluginIdentity
import gg.flyte.pluginportal.common.util.requireCompatibleJar
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Velocity and Sponge have no update folder. Publish staged replacements during graceful shutdown. */
object StagedUpdates {
    fun apply(staging: File, plugins: File, backups: File, serverTypes: List<ServerType> = listOf(ServerType.VELOCITY)): List<String> {
        val failures = mutableListOf<String>()
        staging.listFiles { file -> file.isFile && file.extension == "jar" }.orEmpty().forEach { staged ->
            runCatching {
                require(!Files.isSymbolicLink(staged.toPath())) { "Symbolic-link update" }
                staged.requireCompatibleJar(serverTypes)
                val metadata = requireNotNull(staged.getPluginYML(serverTypes))
                val identity = metadata.pluginIdentity
                // Only the bootstrap may apply its own update, after checking for signed pulls.
                if (identity == "pluginportal") return@forEach
                require(identity != null) { "Missing plugin identity" }
                val candidates = plugins.listFiles { file -> file.isFile && file.extension == "jar" }.orEmpty().filter {
                    val existing = it.getPluginYML(serverTypes)
                    existing?.pluginIdentity == identity
                }
                require(candidates.size <= 1) { "Multiple installed JARs have this identity" }
                val target = candidates.singleOrNull() ?: File(plugins, staged.name)
                require(!Files.isSymbolicLink(target.toPath())) { "Symbolic-link destination" }
                if (target.exists()) {
                    val existing = requireNotNull(target.getPluginYML(serverTypes))
                    require(existing.pluginIdentity == identity) { "Another plugin uses the destination filename" }
                    backups.mkdirs()
                    Files.copy(target.toPath(), File(backups, target.name + ".previous").toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }.onFailure { failures += "Retained ${staged.name} in pending-updates: ${it.logText()}" }
        }
        return failures
    }
}
