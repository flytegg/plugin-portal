package gg.flyte.pluginportal.common.util

import org.yaml.snakeyaml.Yaml
import java.io.File
import java.util.zip.ZipFile

data class JarPluginMetadata(
    val name: String?,
    val mainClass: String?,
    val version: String?,
)

object JarPluginMetadataReader {
    fun read(file: File): JarPluginMetadata? = runCatching {
        ZipFile(file).use { jar ->
            val descriptor = jar.getEntry("paper-plugin.yml") ?: jar.getEntry("plugin.yml") ?: return null
            val values = jar.getInputStream(descriptor).bufferedReader().use { reader ->
                Yaml().load<Any?>(reader) as? Map<*, *> ?: return null
            }
            JarPluginMetadata(
                name = values["name"]?.toString()?.trim()?.takeIf(String::isNotEmpty),
                mainClass = values["main"]?.toString()?.trim()?.takeIf(String::isNotEmpty),
                version = values["version"]?.toString()?.trim()?.takeIf(String::isNotEmpty),
            )
        }
    }.getOrNull()
}