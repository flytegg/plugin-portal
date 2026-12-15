import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import java.util.jar.JarFile
import proguard.gradle.ProGuardTask

// The experimental Sponge JAR, PluginPortal-Sponge-<version>.jar. It is built here, apart from the main JAR,
// so nothing Sponge needs changes the JAR Bukkit-family servers and Velocity use.
plugins {
    id("pp.kotlin-common-conventions")
}
// Shadow comes with build-logic; only its conventions apply it by ID.
apply(plugin = "com.gradleup.shadow")
val shadowJar = tasks.named<ShadowJar>("shadowJar")

dependencies {
    implementation(project(":platforms:sponge"))
}

// Provided by Sponge at runtime. ProGuard reads them, never bundles them. The Sponge API itself is Java 25
// bytecode, newer than this ProGuard reads, so references to it go unchecked (see proguard-rules.pro).
val proguardLibraries by configurations.creating
dependencies { proguardLibraries(libs.bundles.adventure) }

val channel: String? = findProperty("channel") as? String
val releaseVersion = project.version.toString() + (channel?.takeUnless { it == "stable" }?.let { "-$it" } ?: "")
val jarName = "PluginPortal-Sponge-$releaseVersion.jar"
val outputDirectory = file(findProperty("pluginPortalOutputDir") ?: "$rootDir/out")

/**
 * Sponge loads plugins as Java modules: two JARs that contain the same package stop the server before it
 * starts. Everything bundled moves under our own package, so no other plugin or mod can clash with it.
 */
val relocated = mapOf(
    "kotlin" to "kotlin",
    "org.intellij.lang.annotations" to "intellij",
    "revxrsal.commands" to "lamp",
    "com.google.gson" to "gson",
    "org.yaml.snakeyaml" to "yaml",
    "gs.mclo" to "mclogs",
    "io.papermc.hangar.scanner" to "hangarscanner",
    "org.objectweb.asm" to "asm",
)

shadowJar {
    archiveClassifier.set("")
    archiveFileName.set(jarName)
    // Input for shrinkJar; the shipped JAR is written by shrinkJar.
    destinationDirectory.set(layout.buildDirectory.dir("unshrunk"))
    mergeServiceFiles()
    relocated.forEach { (from, to) -> relocate(from, "gg.flyte.pluginportal.sponge.libs.$to") }
    // Compile-time annotations only; nothing loads them at runtime.
    dependencies {
        exclude(dependency("org.jetbrains:annotations"))
        exclude(dependency("com.google.errorprone:error_prone_annotations"))
    }
    // Kotlin's module metadata names the old packages and only kotlin-reflect reads it.
    exclude("META-INF/*.kotlin_module")
}

val shrinkJar by tasks.registering(ProGuardTask::class) {
    group = "build"
    description = "Writes the Sponge JAR: the shadow JAR without unused library classes."
    dependsOn(shadowJar)
    val jdk = javaToolchains.launcherFor(java.toolchain).map { it.metadata.installationPath.dir("jmods") }
    injars(mapOf("filter" to "!META-INF/versions/**"), shadowJar.flatMap { it.archiveFile })
    outjars(File(outputDirectory, jarName))
    libraryjars(mapOf("jarfilter" to "!**.jar", "filter" to "!module-info.class"), jdk)
    libraryjars(mapOf("filter" to "!module-info.class"), proguardLibraries)
    configuration(project.file("proguard-rules.pro"))
    printusage(layout.buildDirectory.file("proguard/usage.txt"))
}
shadowJar { finalizedBy(shrinkJar) }
tasks.named("jar") { enabled = false }

val spongeJar = layout.file(shrinkJar.map { task -> task.outputs.files.filter { it.extension == "jar" }.singleFile })

val checkMarketplaceRoutes = registerMarketplaceRouteCheck(shadowJar.flatMap { it.archiveFile })

val verifySpongeJar by tasks.registering {
    group = "verification"
    description = "Fails if the Sponge JAR misses its entry point, carries another platform, or bundles an unrelocated package."
    dependsOn(shrinkJar, checkMarketplaceRoutes)
    val artifact = spongeJar
    inputs.file(artifact)
    doLast {
        JarFile(artifact.get().asFile).use { jar ->
            listOf("META-INF/sponge_plugins.json", "gg/flyte/pluginportal/sponge/SpongePluginPortal.class").forEach { path ->
                check(jar.getJarEntry(path) != null) { "Missing Sponge JAR entry: $path" }
            }
            // A Bukkit or Velocity server must never load this JAR, so it carries neither descriptor.
            listOf("plugin.yml", "paper-plugin.yml", "velocity-plugin.json", "mclicense.txt", "pluginportal.txt", "network-node.json", "network-operations.json")
                .forEach { path -> check(jar.getJarEntry(path) == null) { "Sponge JAR must not contain $path" } }
            val classes = jar.entries().toList().map { it.name }.filter { it.endsWith(".class") }
            val stray = classes.filterNot { it.startsWith("gg/flyte/pluginportal/") }
            check(stray.isEmpty()) { "Unrelocated classes would clash under Sponge's Java modules: ${stray.take(10)}" }
            check(classes.none { it.startsWith("gg/flyte/pluginportal/plugin/PluginPortal") || it.startsWith("gg/flyte/pluginportal/velocity/") }) {
                "Sponge JAR contains another platform's entry point"
            }
            val sponge = jar.getInputStream(jar.getJarEntry("META-INF/sponge_plugins.json")).bufferedReader().use { it.readText() }
            check(Regex("\"version\"\\s*:\\s*\"${Regex.escape(releaseVersion)}\"").containsMatchIn(sponge)) { "Sponge descriptor version mismatch" }
            check(artifact.get().asFile.name == "PluginPortal-Sponge-$releaseVersion.jar") { "Sponge JAR filename version mismatch" }
        }
    }
}

tasks.named("build") { dependsOn(shrinkJar) }
tasks.named("check") { dependsOn(verifySpongeJar) }
