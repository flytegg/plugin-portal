package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform

data class JarFormatPluginAssignment(
    val platform: MarketplacePlatform,
    val pluginId: String
)

data class JarFormatGroup(
    val format: String,
    val plugins: List<JarFormatPluginAssignment>
)

object JarNameFormatter {
    const val LEGACY_FORMAT = "[PP] {plugin-name} ({source}).jar"

    private val invalidFilenameCharacters = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    private val pluginNamePlaceholder = Regex("\\{plugin-name}", RegexOption.IGNORE_CASE)
    private val sourcePlaceholder = Regex("\\{source}", RegexOption.IGNORE_CASE)
    private val versionPlaceholder = Regex("\\{version}", RegexOption.IGNORE_CASE)

    fun resolveTemplate(
        platform: MarketplacePlatform,
        pluginId: String,
        globalFormat: String,
        groups: List<JarFormatGroup>
    ): String {
        return groups.firstOrNull { group ->
            group.plugins.any { it.platform == platform && it.pluginId == pluginId }
        }
            ?.format
            ?.takeIf(String::isNotBlank)
            ?: globalFormat.takeIf(String::isNotBlank)
            ?: LEGACY_FORMAT
    }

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