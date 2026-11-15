plugins { id("pp.kotlin-library-conventions"); id("pp.test-conventions") }
dependencies {
    api(project(":core"))
    compileOnly(libs.velocity.api)
    testImplementation(libs.velocity.api)
}
tasks.processResources {
    val releaseVersion = project.version.toString() + ((findProperty("channel") as? String)?.takeUnless { it == "stable" }?.let { "-$it" } ?: "")
    inputs.property("releaseVersion", releaseVersion)
    filesMatching("velocity-plugin.json") { expand("version" to releaseVersion) }
}
