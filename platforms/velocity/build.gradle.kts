plugins { id("pp.kotlin-library-conventions"); id("pp.test-conventions") }
dependencies {
    api(project(":core"))
    compileOnly(libs.velocity.api)
    testImplementation(libs.velocity.api)
    testImplementation(libs.adventure.gson)
}
tasks.processResources {
    val releaseVersion = project.version.toString() + ((findProperty("channel") as? String)?.takeUnless { it == "stable" }?.let { "-$it" } ?: "")
    inputs.property("releaseVersion", releaseVersion)
    filesMatching("velocity-plugin.json") { expand("version" to releaseVersion) }
}

// The proxy chat gallery reuses the Bukkit gallery's loopback API and network fixtures; MockBukkit stays out.
sourceSets.test {
    kotlin.srcDir(project(":platforms:bukkit").file("src/test/kotlin/gg/flyte/pluginportal/plugin/gallery"))
    kotlin.exclude("**/ChatGalleryCapture.kt")
}
tasks.named<Test>("test") { useJUnitPlatform { excludeTags("chat-gallery") } }

// Runs `ppv` through the real command tree on a stubbed proxy, then renders the chat as Minecraft-style PNGs.
val chatGalleryDir = layout.buildDirectory.dir("chat-gallery")
val chatGalleryCapture = tasks.register<Test>("chatGalleryCapture") {
    group = "verification"
    description = "Runs proxy gallery scenarios and writes chat components to build/chat-gallery."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("chat-gallery") }
    val workDir = layout.buildDirectory.dir("chat-gallery-work").get().asFile
    workingDir = workDir
    doFirst { workDir.deleteRecursively(); workDir.mkdirs() }
    systemProperty("chatGallery.out", chatGalleryDir.get().asFile.absolutePath)
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}

tasks.register<Exec>("chatGallery") {
    group = "verification"
    description = "Captures the proxy chat gallery and renders build/chat-gallery/png."
    dependsOn(chatGalleryCapture)
    workingDir(rootProject.projectDir)
    commandLine("python3", "scripts/render-chat.py", chatGalleryDir.get().asFile.absolutePath)
}
