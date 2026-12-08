plugins { id("pp.kotlin-library-conventions"); id("pp.test-conventions") }
dependencies {
    api(project(":core"))
    compileOnly(libs.sponge.api)
}

// Sponge API 22 is published for Java 25 only. The adapter still compiles to Java 17 bytecode like every
// other module, so it reads the API with a Java 25 compiler and keeps its own output at release 17.
configurations.named("compileClasspath") {
    attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
}
tasks.named<JavaCompile>("compileJava") {
    javaCompiler.set(javaToolchains.compilerFor { languageVersion.set(JavaLanguageVersion.of(25)) })
    options.release.set(17)
}

tasks.processResources {
    val releaseVersion = project.version.toString() + ((findProperty("channel") as? String)?.takeUnless { it == "stable" }?.let { "-$it" } ?: "")
    inputs.property("releaseVersion", releaseVersion)
    filesMatching("META-INF/sponge_plugins.json") { expand("version" to releaseVersion) }
}
