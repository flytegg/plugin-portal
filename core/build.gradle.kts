plugins {
    id("pp.kotlin-library-conventions")
    id("pp.test-conventions")
}
dependencies {
    api(libs.lamp.common)
    // Paper and Velocity ship Adventure; Spigot downloads it from plugin.yml libraries.
    compileOnlyApi(libs.adventure.api)
    compileOnlyApi(libs.adventure.minimessage)
    compileOnlyApi(libs.adventure.plain)
    testImplementation(libs.adventure.api)
    testImplementation(libs.adventure.minimessage)
    testImplementation(libs.adventure.plain)
    api("com.google.code.gson:gson:2.11.0")
    implementation("org.yaml:snakeyaml:2.2")
    implementation("gs.mclo:api:4.0.3")
    implementation("com.github.HangarMC:HangarJarScanner:906710dc36")
}
