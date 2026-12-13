package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import java.util.TreeMap

internal class JarNames(
    private val format: String = JarNameFormatter.LEGACY_FORMAT,
    val renameExisting: Boolean = true,
    private val formats: Map<String, String> = emptyMap(),
) {
    fun template(name: String) = formats[name] ?: format

    fun fileName(name: String, source: MarketplacePlatform, version: String): String =
        JarNameFormatter.format(name, source.name, version, template(name), isPaperRuntime())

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
            return JarNames(format ?: JarNameFormatter.LEGACY_FORMAT, rename ?: true, formats)
        }
    }
}

object JarNameFormatter {
    const val LEGACY_FORMAT = "[PP] {plugin-name} ({source}).jar"

    private val invalidFilenameCharacters = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    private val pluginNamePlaceholder = Regex("\\{plugin-name}", RegexOption.IGNORE_CASE)
    private val sourcePlaceholder = Regex("\\{source}", RegexOption.IGNORE_CASE)
    private val versionPlaceholder = Regex("\\{version}", RegexOption.IGNORE_CASE)

    fun format(
        pluginName: String,
        source: String,
        version: String,
        template: String = LEGACY_FORMAT,
        paperRuntime: Boolean = true
    ): String {
        val effectiveTemplate = if (paperRuntime) template.takeIf(String::isNotBlank) ?: LEGACY_FORMAT else LEGACY_FORMAT
        val rendered = effectiveTemplate
            .replace(pluginNamePlaceholder) { pluginName }
            .replace(sourcePlaceholder) { source }
            .replace(versionPlaceholder) { version }
        return sanitize(rendered, pluginName)
    }

    fun managedDownloadFileName(
        pluginName: String,
        source: String,
        version: String,
        template: String,
        legacyFileName: String,
        paperRuntime: Boolean,
    ): String = if (paperRuntime) {
        format(pluginName, source, version, template, paperRuntime = true)
    } else {
        legacyFileName
    }

    private fun sanitize(value: String, fallbackName: String): String {
        val safeName = value
            .replace(invalidFilenameCharacters, "_")
            .trim()
            .trimEnd('.', ' ')
            .take(240)
            .ifBlank { fallbackName.replace(invalidFilenameCharacters, "_").trim().trimEnd('.', ' ').take(240) }
            .ifBlank { "plugin" }

        val normalizedName = if (safeName.endsWith(".jar", ignoreCase = true)) {
            safeName.dropLast(4)
        } else {
            safeName
        }.trimEnd('.', ' ').ifBlank { "plugin" }

        val windowsReservedName = normalizedName.substringBefore('.').uppercase() in setOf(
            "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
        )
        return "${if (windowsReservedName) "_" else ""}$normalizedName.jar"
    }
}