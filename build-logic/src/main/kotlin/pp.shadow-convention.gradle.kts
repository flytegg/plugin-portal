import proguard.gradle.ProGuardTask

plugins {
    id("pp.kotlin-common-conventions")
    id("com.gradleup.shadow")
}

// Server and proxy APIs the JAR links against but does not bundle.
val proguardLibraries by configurations.creating

val channel: String? = project.findProperty("channel") as? String
val fullVersion = pluginVersion(project.version as String).let { version ->
    if (channel != null && channel != "stable") "$version-$channel" else version
}
val jarName = "${getJarName()}-$fullVersion.jar"
val outputDirectory = file(project.findProperty("pluginPortalOutputDir") ?: "$rootDir/out")

tasks {
    shadowJar {
        archiveClassifier.set("")
        archiveFileName.set(jarName)
        // Input for shrinkJar; the shipped JAR is written by shrinkJar.
        destinationDirectory.set(layout.buildDirectory.dir("unshrunk"))

        mergeServiceFiles()
        relocate("org.yaml.snakeyaml", "gg.flyte.pluginportal.libs.yaml")
        // Legacy servers bundle Gson versions that cannot parse the current API responses.
        relocate("com.google.gson", "gg.flyte.pluginportal.libs.gson")
        relocate("org.bstats", "gg.flyte.pluginportal.libs.bstats")

        // Compile-time annotations only; nothing loads them at runtime.
        dependencies {
            exclude(dependency("org.jetbrains:annotations"))
            exclude(dependency("com.google.errorprone:error_prone_annotations"))
        }
    }

    // Removes unused library code. Our own code is kept whole; see proguard-rules.pro.
    val shrinkJar by registering(ProGuardTask::class) {
        group = "build"
        description = "Writes the shipped JAR: the shadow JAR without unused library classes."
        dependsOn(shadowJar)
        val jdk = javaToolchains.launcherFor(java.toolchain).map { it.metadata.installationPath.dir("jmods") }
        injars(mapOf("filter" to "!META-INF/versions/**"), shadowJar.flatMap { it.archiveFile })
        outjars(File(outputDirectory, jarName))
        libraryjars(mapOf("jarfilter" to "!**.jar", "filter" to "!module-info.class"), jdk)
        libraryjars(mapOf("filter" to "!module-info.class"), proguardLibraries)
        configuration(project.file("proguard-rules.pro"))
        printusage(layout.buildDirectory.file("proguard/usage.txt"))
    }

    // `shadowJar` stays the documented build entrypoint and now also writes the shipped JAR.
    shadowJar { finalizedBy(shrinkJar) }

    build {
        dependsOn(shrinkJar)
    }

    jar {
        enabled = false
    }
}
