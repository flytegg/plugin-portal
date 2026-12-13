package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerPlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.types.Plugin
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.text.DecimalFormat
import java.util.jar.JarEntry
import java.util.jar.JarFile

fun Int.format(): String = DecimalFormat.getIntegerInstance().format(this)

fun File.appendLine(text: String) = appendText(text + "\n")
fun File.createIfNotExists() = apply {
    parentFile?.mkdirs()
    if (!exists()) createNewFile()
}
const val SPONGE_DESCRIPTOR = "META-INF/sponge_plugins.json"
private val descriptorEntries = listOf("plugin.yml", "paper-plugin.yml", "velocity-plugin.json", SPONGE_DESCRIPTOR)

/** The descriptor the running server loads comes first. Paper and Folia load paper-plugin.yml before plugin.yml. */
private fun descriptorOrder(serverTypes: List<ServerType>) = when {
    ServerType.SPONGE in serverTypes -> listOf(SPONGE_DESCRIPTOR) + descriptorEntries.dropLast(1)
    ServerType.VELOCITY in serverTypes -> listOf("velocity-plugin.json") + (descriptorEntries - "velocity-plugin.json")
    serverTypes.any { it == ServerType.FOLIA || it.platform == ServerPlatform.PAPER } ->
        listOf("paper-plugin.yml") + (descriptorEntries - "paper-plugin.yml")
    else -> descriptorEntries
}

fun File.getPluginYML(serverTypes: List<ServerType> = currentServerTypePreference()): Map<String, Any>? = runCatching {
    JarFile(this).use { jar ->
        val descriptor = descriptorOrder(serverTypes).firstNotNullOfOrNull { jar.getJarEntry(it) } ?: return null
        jar.readDescriptor(descriptor)
    }
}.getOrNull()

internal val Map<String, Any>.pluginIdentity: String?
    get() = (get("id") ?: get("name"))?.toString()?.takeIf(String::isNotBlank)

/** Every descriptor in the JAR by entry name; unreadable ones are left out. */
fun File.getPluginDescriptors(): Map<String, Map<String, Any>> = runCatching {
    JarFile(this).use { jar ->
        descriptorEntries.mapNotNull { name ->
            val entry = jar.getJarEntry(name) ?: return@mapNotNull null
            runCatching { jar.readDescriptor(entry) }.getOrNull()?.let { name to it }
        }.toMap()
    }
}.getOrDefault(emptyMap())

private fun JarFile.readDescriptor(descriptor: JarEntry): Map<String, Any> = getInputStream(descriptor).use { stream ->
    val text = stream.readNBytes(256 * 1024 + 1)
    require(text.size <= 256 * 1024) { "Plugin descriptor is too large" }
    if (descriptor.name == SPONGE_DESCRIPTOR) {
        // One JAR can hold several Sponge plugins; the first is the one Plugin Portal installs and names.
        @Suppress("UNCHECKED_CAST")
        val metadata = GSON.fromJson(String(text, Charsets.UTF_8), Map::class.java) as Map<String, Any>
        @Suppress("UNCHECKED_CAST")
        requireNotNull((metadata["plugins"] as? List<*>)?.firstOrNull() as? Map<String, Any>) { "Sponge descriptor lists no plugins" }
    } else if (descriptor.name.endsWith(".json")) {
        @Suppress("UNCHECKED_CAST")
        GSON.fromJson(String(text, Charsets.UTF_8), Map::class.java) as Map<String, Any>
    } else {
        Yaml(org.yaml.snakeyaml.constructor.SafeConstructor(org.yaml.snakeyaml.LoaderOptions()))
            .load<Map<String, Any>>(String(text, Charsets.UTF_8))
    }
}

fun File.requireCompatibleJar(serverTypes: List<ServerType>) {
    JarFile(this).use { jar ->
        val velocity = ServerType.VELOCITY in serverTypes
        val folia = serverTypes.firstOrNull() == ServerType.FOLIA
        val compatible = if (velocity) jar.getJarEntry("velocity-plugin.json") != null
        else if (ServerType.SPONGE in serverTypes) jar.getJarEntry(SPONGE_DESCRIPTOR) != null
        else jar.getJarEntry("plugin.yml") != null ||
            ((folia || serverTypes.any { it.platform == ServerPlatform.PAPER }) && jar.getJarEntry("paper-plugin.yml") != null)
        require(compatible) { "Downloaded JAR is incompatible with ${serverTypes.first().name.capitaliseFirst()}" }
        val descriptor = getPluginYML(serverTypes)
        require(descriptor?.get("version") != null) { "Downloaded JAR has no valid plugin descriptor" }
        require(!folia || descriptor?.get("folia-supported") == true) { "Downloaded JAR is not marked as supporting Folia, so Folia would not load it" }
        val needs = (descriptor?.get("main") as? String)?.let { jar.getJarEntry(it.replace('.', '/') + ".class") }?.let(jar::javaVersionOf)
        val runs = Runtime.version().feature()
        require(needs == null || needs <= runs) { "Downloaded JAR needs Java $needs, but this server runs Java $runs, so it would not load" }
    }
}

/** The Java release a class file needs (class file major version - 44), or null when the entry is not a class file. */
private fun JarFile.javaVersionOf(entry: JarEntry): Int? = getInputStream(entry).use { it.readNBytes(8) }
    .takeIf { it.size == 8 && it[0] == 0xCA.toByte() && it[1] == 0xFE.toByte() && it[2] == 0xBA.toByte() && it[3] == 0xBE.toByte() }
    ?.let { (((it[6].toInt() and 0xFF) shl 8) or (it[7].toInt() and 0xFF)) - 44 }
/** @return true if the plugin.yml name is a Plugin Portal artifact. */
val File.isPluginPortal: Boolean get() = (getPluginYML()?.get("name") as? String)?.contains("PluginPortal") == true


fun String.capitaliseFirst() = lowercase().replaceFirstChar(Char::uppercaseChar)


internal val PP_MODRINTH_ID = "5qkQnnWO"
internal val PP_PLUGIN_ID = "6881375644543c82da481311"
private val PP_PLATFORM_IDS = setOf(
    MarketplacePlatform.MODRINTH to PP_MODRINTH_ID,
    MarketplacePlatform.HANGAR to "PluginPortal",
    MarketplacePlatform.SPIGOTMC to "108700",
)
internal val Plugin.isPluginPortalMarketplaceEntry: Boolean get() =
    id == PP_PLUGIN_ID || PP_PLATFORM_IDS.any { (platform, platformId) -> platform(platform)?.platformId == platformId }
internal val LocalPlugin.isPluginPortal: Boolean get() = PP_PLATFORM_IDS.contains(platform to platformId)

internal val logger get() = PluginPortalBase.plugin.logger
