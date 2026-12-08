import java.util.jar.JarFile

plugins {
    id("pp.plugin-conventions")
    id("io.papermc.hangar-publish-plugin")
    id("com.modrinth.minotaur")
}

dependencies {
    implementation(project(":platforms:bukkit"))
    implementation(project(":platforms:velocity"))
    implementation(project(":platforms:sponge"))

    // Provided at runtime by the server, proxy or plugin.yml libraries. ProGuard reads them, never bundles them.
    proguardLibraries(libs.spigot.api)
    proguardLibraries(libs.velocity.api)
    proguardLibraries(libs.bundles.adventure)
}

// The shipped JAR, written by shrinkJar (see pp.shadow-convention).
val shrinkJar = tasks.named("shrinkJar")
val universalJar = layout.file(shrinkJar.map { task -> task.outputs.files.filter { it.extension == "jar" }.singleFile })

tasks.runServer { pluginJars.setFrom(universalJar) }

val supportedMinecraftVersions = (property("mcVersions") as String)
    .split(",")
    .map { it.trim() }
    .filter { it.isNotEmpty() }

val marketplaceChangelog = (findProperty("marketplaceChangelog") as? String) ?: "Release ${project.version}"
val prereleaseChannel = when {
    project.version.toString().contains("-beta.") -> "beta"
    project.version.toString().contains("-alpha.") -> "alpha"
    else -> "release"
}
val modrinthVersionType = (findProperty("modrinthVersionType") as? String) ?: prereleaseChannel
val hangarReleaseChannel = (findProperty("hangarChannel") as? String)
    ?: if (prereleaseChannel == "release") "Release" else "Snapshot"
check(prereleaseChannel == "release" || (modrinthVersionType != "release" && !hangarReleaseChannel.equals("Release", ignoreCase = true))) {
    "Prerelease versions cannot be published to a stable channel"
}

modrinth {
    token.set(System.getenv("MODRINTH_TOKEN"))
    projectId.set((findProperty("modrinthProjectId") as? String) ?: "pluginportal")
    versionName.set("PluginPortal ${project.version}")
    versionNumber.set(project.version as String)
    versionType.set(modrinthVersionType)
    uploadFile.set(universalJar)
    gameVersions.addAll(supportedMinecraftVersions)
    loaders.addAll("bukkit", "folia", "paper", "purpur", "spigot", "velocity")
    changelog.set(marketplaceChangelog)
    debugMode.set((findProperty("modrinthDebugMode") as? String)?.toBoolean() ?: false)
}

hangarPublish {
    publications.register("plugin") {
        version = project.version as String
        id = (findProperty("hangarProjectId") as? String) ?: "PluginPortal"
        channel = hangarReleaseChannel
        changelog = marketplaceChangelog
        apiKey = System.getenv("HANGAR_API_TOKEN")

        platforms {
            velocity {
                jar = universalJar
                platformVersions = listOf("3.4")
            }
            paper {
                jar = universalJar
                platformVersions = supportedMinecraftVersions
            }
        }
    }
}

val verifyUniversalJar by tasks.registering {
    group = "verification"
    dependsOn(shrinkJar)
    val artifact = universalJar
    inputs.file(artifact)
    doLast {
        JarFile(artifact.get().asFile).use { jar ->
            listOf(
                "plugin.yml", "velocity-plugin.json", "META-INF/sponge_plugins.json",
                "gg/flyte/pluginportal/plugin/PluginPortal.class",
                "gg/flyte/pluginportal/velocity/VelocityPluginPortal.class",
                "gg/flyte/pluginportal/sponge/SpongePluginPortal.class",
            ).forEach { path -> check(jar.getJarEntry(path) != null) { "Missing universal JAR entry: $path" } }
            val bukkit = jar.getInputStream(jar.getJarEntry("plugin.yml")).bufferedReader().use { it.readText() }
            val velocity = jar.getInputStream(jar.getJarEntry("velocity-plugin.json")).bufferedReader().use { it.readText() }
            check(Regex("(?m)^version: ['\"]?${Regex.escape(project.version.toString())}['\"]?\\s*$").containsMatchIn(bukkit)) { "Bukkit descriptor version mismatch" }
            check(Regex("\"version\"\\s*:\\s*\"${Regex.escape(project.version.toString())}\"").containsMatchIn(velocity)) { "Velocity descriptor version mismatch" }
            val sponge = jar.getInputStream(jar.getJarEntry("META-INF/sponge_plugins.json")).bufferedReader().use { it.readText() }
            check(Regex("\"version\"\\s*:\\s*\"${Regex.escape(project.version.toString())}\"").containsMatchIn(sponge)) { "Sponge descriptor version mismatch" }
            check(artifact.get().asFile.name == "PluginPortal-${project.version}.jar") { "Universal filename version mismatch" }
            listOf("mclicense.txt", "pluginportal.txt", "network-node.json", "network-operations.json").forEach { path ->
                check(jar.getJarEntry(path) == null) { "Runtime identity or buyer key present in universal JAR: $path" }
            }
        }
    }
}
// Paper, Folia and Velocity give the plugin their own Adventure, so the JAR must link
// against every version they ship: 4.11.0 (Paper 1.18.2) through the newest 5.x.
val adventureVersions = listOf("4.11.0", "4.26.1", "5.1.1", "5.2.0")
val verifyAdventureAbi by tasks.registering(Exec::class) {
    group = "verification"
    description = "Fails if the JAR uses Adventure members missing from a supported server's Adventure."
    dependsOn(shrinkJar)
    val artifact = universalJar
    inputs.file(artifact)
    workingDir(rootProject.projectDir)
    doFirst { commandLine(listOf("python3", "scripts/check-adventure-abi.py", artifact.get().asFile.path) + adventureVersions) }
}

tasks.check { dependsOn(verifyUniversalJar, verifyAdventureAbi) }
tasks.matching { it.name == "modrinth" || it.name.startsWith("publish") && it.name.endsWith("Hangar") }.configureEach { dependsOn(shrinkJar) }
