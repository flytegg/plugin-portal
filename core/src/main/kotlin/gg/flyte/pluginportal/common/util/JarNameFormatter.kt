package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import java.util.TreeMap
import java.io.File

internal class JarNames(
    private val format: String = JarNameFormatter.LEGACY_FORMAT,
    val renameExisting: Boolean = false,
    private val formats: Map<String, String> = emptyMap(),
) {
    fun template(name: String) = formats[name] ?: format

    fun fileName(name: String, source: MarketplacePlatform, version: String): String =
        JarNameFormatter.format(name, source.name, version, template(name))

    companion object {
        fun parse(raw: Any?, warn: (String) -> Unit): JarNames {
            if (raw == null) return JarNames()
            val section = raw as? Map<*, *> ?: return JarNames().also { warn("JarNames must be a section.") }
            val format = (section["Format"] as? String)?.takeIf(String::isNotBlank)
            if ("Format" in section && format == null) warn("JarNames.Format must be a non-empty string. Using the default.")
            val rename = section["RenameExisting"] as? Boolean
            if ("RenameExisting" in section && rename == null) warn("JarNames.RenameExisting must be true or false. Using true.")
            val formats = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
            val groups = section["Groups"] as? Map<*, *>
            if ("Groups" in section && groups == null) warn("JarNames.Groups must be a section.")
            groups?.forEach { (key, value) ->
                val group = value as? Map<*, *>
                val template = (group?.get("Format") as? String)?.takeIf(String::isNotBlank)
                val plugins = group?.get("Plugins") as? List<*>
                val path = "JarNames.Groups.$key"
                if (key !is String || key.isBlank() || template == null || plugins == null) {
                    warn("Ignoring $path. Specify a Format and a Plugins list.")
                    return@forEach
                }
                plugins.forEachIndexed { index, plugin ->
                    val name = (plugin as? String)?.trim()
                    if (name.isNullOrEmpty()) warn("Ignoring $path.Plugins[$index]. Specify a plugin name.")
                    else if (formats.putIfAbsent(name, template) != null) warn("Ignoring duplicate $name in $path. The first group wins.")
                }
            }
            return JarNames(format ?: JarNameFormatter.LEGACY_FORMAT, rename ?: false, formats)
        }
    }
}

object JarNameFormatter {
    const val LEGACY_FORMAT = "[PP] {plugin-name} ({source}).jar"

    private val placeholder = Regex("""\{(plugin-name|source|version)}""", RegexOption.IGNORE_CASE)
    private val windowsDevice = Regex("""CON|PRN|AUX|NUL|(?:COM|LPT)[1-9¹²³]""", RegexOption.IGNORE_CASE)

    fun format(
        pluginName: String,
        source: String,
        version: String,
        template: String = LEGACY_FORMAT,
        windows: Boolean = File.separatorChar == '\\',
    ): String {
        val rendered = placeholder.replace(template) { match ->
            when (match.groupValues[1].lowercase()) {
                "plugin-name" -> pluginName
                "source" -> source
                else -> version
            }
        }
        val safe = rendered.filterNot { it == '/' || it == '\\' || it.isISOControl() || (windows && it in ":*?\"<>|") }
        val stem = (if (safe.endsWith(".jar", true)) safe.dropLast(4) else safe).ifBlank { "plugin" }
        val reserved = windows && windowsDevice.matches(stem.substringBefore('.').trimEnd())
        return "${if (reserved) "_" else ""}$stem.jar"
    }
}
