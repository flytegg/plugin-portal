import org.gradle.api.Project
import org.gradle.api.file.RegularFile
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.TaskProvider
import org.gradle.jvm.toolchain.JavaLanguageVersion
import java.io.ByteArrayOutputStream

/** Checks the unshrunk JAR, so a retired marketplace client fails the build even when no command calls it. */
fun Project.registerMarketplaceRouteCheck(unshrunkJar: Provider<RegularFile>): TaskProvider<Exec> =
    tasks.register("checkMarketplaceRoutes", Exec::class.java) {
        group = "verification"
        description = "Fails if the JAR calls a marketplace route other than the v4 resolver."
        inputs.file(unshrunkJar)
        workingDir(rootProject.projectDir)
        doFirst { commandLine("python3", "-I", "scripts/check-marketplace-routes.py", unshrunkJar.get().asFile.path) }
    }

fun Project.latestCommitHash(): String {
    return runGitCommand(listOf("rev-parse", "--short", "HEAD"))
}

fun Project.latestCommitMessage(): String {
    return runGitCommand(listOf("log", "-1", "--pretty=%B"))
}

fun Project.branchName(): String {
    return runGitCommand(listOf("rev-parse", "--abbrev-ref", "HEAD"))
}

fun Project.runGitCommand(args: List<String>): String {
    val byteOut = ByteArrayOutputStream()
    exec {
        commandLine = listOf("git") + args
        standardOutput = byteOut
    }
    return byteOut.toString(Charsets.UTF_8.name()).trim()
}

fun JavaPluginExtension.javaTarget(version: Int) {
    toolchain.languageVersion.set(JavaLanguageVersion.of(version))
}

fun getJarName(): String = "PluginPortal"
fun pluginVersion(version: String): String = version
