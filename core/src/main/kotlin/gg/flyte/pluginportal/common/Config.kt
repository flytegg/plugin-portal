package gg.flyte.pluginportal.common

import gg.flyte.pluginportal.common.util.isPluginPortal

import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import gg.flyte.pluginportal.common.util.JarFormatGroup
import gg.flyte.pluginportal.common.util.JarFormatPluginAssignment
import gg.flyte.pluginportal.common.util.JarNameFormatter
import java.io.File
import java.util.*

object Config {
    private lateinit var plugin: PortalRuntime
    private const val DISABLED_DOWNLOAD_PLATFORMS_PATH = "DownloadPlatforms.Disabled"
    private const val DISCORD_WEBHOOK_URL_PATH = "DiscordWebhook.Url"
    private const val TELEMETRY_ENABLED_PATH = "Telemetry.Enabled"
    private const val REMOTE_CONTROL_PATH = "RemoteControl.AllowWrites"
    private const val UPDATE_ALL_EXCLUDE_PATH = "UpdateAll.Exclude"
    private const val LAST_RUN_VERSION_PATH = "LastRunVersion"
    private val initialized get() = ::plugin.isInitialized
    
    private var ranBefore = false

    fun init(plugin: PortalRuntime) {
        this.plugin = plugin
        // Every release writes plugins.json on its first start. A config alone can be written before the first
        // start, for example to add a key, so it does not show that Plugin Portal ran here.
        ranBefore = File(plugin.dataFolder, "plugins.json").exists()
        plugin.saveDefaultConfig()
        initDiscordWebhook(plugin)
        initPrivacyDefaults(plugin)
        initFeatures(plugin)
    }

    private fun initDiscordWebhook(plugin: PortalRuntime) {
        if (plugin.config.contains(DISCORD_WEBHOOK_URL_PATH)) return

        plugin.config.set(DISCORD_WEBHOOK_URL_PATH, "")
        plugin.saveConfig()
    }

    private fun initPrivacyDefaults(plugin: PortalRuntime) {
        var changed = false
        val config = plugin.config

        if (!config.contains(TELEMETRY_ENABLED_PATH)) {
            config.set(TELEMETRY_ENABLED_PATH, true)
            changed = true
        }
        if (!config.contains(REMOTE_CONTROL_PATH)) {
            config.set(REMOTE_CONTROL_PATH, false)
            changed = true
        }
        // Dashboard-only approval must not silently become network-wide write consent.
        if (config.contains("Dashboard")) {
            config.set("Dashboard", null)
            changed = true
        }
        if (changed) plugin.saveConfig()
    }

    private fun initFeatures(plugin: PortalRuntime) {
        var changed = false
        val config = plugin.config
        val featureStates = EnumMap<Features, Boolean>(Features::class.java)

        Features.entries.forEach {
            val path = "EnabledFeatures.$it"
            if (config.contains(path)) {
                featureStates[it] = config.getBoolean(path, true)
            } else {
                changed = true
                config.set(path, true)
                featureStates[it] = true
            }
        }

        Features.load(featureStates)

        if (changed) plugin.saveConfig()
    }

    
    fun getString(path: String): String? {
        return plugin.config.getString(path)
    }

    /**
     * Gets all current settings as a structured map that can be sent via WebSocket
     * @return Map containing all configuration settings organized by category
     */
    fun getAllSettings(): Map<String, Any> {
        val settings = mutableMapOf<String, Any>()
        
        // Get all enabled features
        val enabledFeatures = mutableMapOf<String, Boolean>()
        Features.entries.forEach { feature ->
            enabledFeatures[feature.name] = plugin.config.getBoolean("EnabledFeatures.${feature.name}", true)
        }
        settings["EnabledFeatures"] = enabledFeatures
        
        // Get Polymart settings if they exist
        if (plugin.config.contains("Polymart")) {
            val polymartSettings = mutableMapOf<String, Any?>()
            polymartSettings["configured"] = !plugin.config.getString("Polymart.token").isNullOrBlank()
            settings["Polymart"] = polymartSettings
        }

        settings["DownloadPlatforms"] = mapOf(
            "Disabled" to getDisabledDownloadPlatforms().map(MarketplacePlatform::name)
        )
        settings["Telemetry"] = mapOf(
            "Enabled" to isTelemetryEnabled()
        )
        
        return settings
    }

    /**
     * Updates a specific setting dynamically
     * @param path The configuration path (e.g., "EnabledFeatures.INSTALL" or "Polymart.apiKey")
     * @param value The new value for the setting
     * @return true if the update was successful, false otherwise
     */
    fun updateSetting(path: String, value: Any?): Boolean {
        // Only local console/configuration can grant persistent remote control.
        if (path.substringBefore('.') in setOf("RemoteControl", "Dashboard")) return false
        return try {
            // Parse the path to handle nested settings
            val parts = path.split(".")
            
            // Handle feature toggles
            if (parts.size == 2 && parts[0] == "EnabledFeatures") {
                val featureName = parts[1]
                val feature = try {
                    Features.valueOf(featureName)
                } catch (e: IllegalArgumentException) {
                    plugin.logger.warning("Invalid feature name: $featureName")
                    return false
                }
                
                if (value is Boolean) {
                    plugin.config.set(path, value)
                    plugin.saveConfig()
                    
                    // Reload the feature states
                    val featureStates = EnumMap<Features, Boolean>(Features::class.java)
                    Features.entries.forEach {
                        featureStates[it] = plugin.config.getBoolean("EnabledFeatures.$it", true)
                    }
                    Features.load(featureStates)
                    
                    return true
                }
            }
            
            // Handle other settings
            if (path == DISABLED_DOWNLOAD_PLATFORMS_PATH && value is List<*>) {
                val platforms = value.mapNotNull { item ->
                    item?.toString()?.let(MarketplacePlatform::of)?.name
                }
                plugin.config.set(path, platforms)
                plugin.saveConfig()
                return true
            }

            if (path in setOf(
                    TELEMETRY_ENABLED_PATH
                ) && value is Boolean
            ) {
                plugin.config.set(path, value)
                plugin.saveConfig()
                return true
            }

            // Special handling for Polymart token removal
            if (path == "Polymart.token" && value == null) {
                // Remove the entire Polymart section if token is being cleared
                plugin.config.set("Polymart", null)
                plugin.saveConfig()
                return true
            }
            
            // Generic handler for simple values
            plugin.config.set(path, value)
            plugin.saveConfig()
            return true
            
            false
        } catch (e: Exception) {
            plugin.logger.warning("Error updating setting $path: ${e.message}")
            false
        }
    }

    /**
     * Validates a setting value before applying it
     * @param path The configuration path
     * @param value The value to validate
     * @return true if the value is valid for the given path
     */
    fun validateSetting(path: String, value: Any?): Boolean {
        val parts = path.split(".")
        
        // Validate feature toggles
        if (parts.size == 2 && parts[0] == "EnabledFeatures") {
            return value is Boolean && Features.entries.any { it.name == parts[1] }
        }

        if (path == DISABLED_DOWNLOAD_PLATFORMS_PATH) {
            return value is List<*> && value.all { item ->
                item is String && MarketplacePlatform.of(item) != null
            }
        }

        if (path in setOf(
                TELEMETRY_ENABLED_PATH
            )
        ) {
            return value is Boolean
        }
        
        // Validate other settings
        return path == "Polymart.token" && (value == null || value is String)
    }

    fun getDisabledDownloadPlatforms(): Set<MarketplacePlatform> =
        if (!initialized) emptySet() else
        plugin.config.getStringList(DISABLED_DOWNLOAD_PLATFORMS_PATH)
            .mapNotNull(MarketplacePlatform::of)
            .toSet()

    fun getJarFormatTemplate(platform: MarketplacePlatform, pluginId: String): String {
        if (!initialized) return JarNameFormatter.LEGACY_FORMAT

        val globalFormat = plugin.config.getString("jar-format")
            ?.takeIf(String::isNotBlank)
            ?: JarNameFormatter.LEGACY_FORMAT
        val groupSection = plugin.config.getConfigurationSection("jar-format-groups")
        val groups = groupSection?.getKeys(false)?.mapNotNull { groupName ->
            val section = groupSection.getConfigurationSection(groupName)
            if (section == null) {
                plugin.logger.warning("Ignoring invalid jar-format-groups.$groupName: expected a configuration section")
                return@mapNotNull null
            }

            val format = section.getString("format")?.takeIf(String::isNotBlank)
            if (format == null) {
                plugin.logger.warning("Ignoring jar-format-groups.$groupName: a non-blank format is required")
                return@mapNotNull null
            }

            val assignments = (section.get("plugins") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull assignment@{ values ->
                val assignmentPlatform = values["platform"]?.toString()?.let(MarketplacePlatform::of)
                val assignedPluginId = values["plugin-id"]?.toString()?.takeIf(String::isNotBlank)
                if (assignmentPlatform == null || assignedPluginId == null) {
                    plugin.logger.warning(
                        "Ignoring invalid plugin assignment in jar-format-groups.$groupName: " +
                            "both platform and plugin-id are required"
                    )
                    return@assignment null
                }
                JarFormatPluginAssignment(assignmentPlatform, assignedPluginId)
            }
            groupName to JarFormatGroup(format, assignments)
        }.orEmpty()

        val assignmentOwners = mutableMapOf<Pair<MarketplacePlatform, String>, String>()
        groups.forEach { (groupName, group) ->
            group.plugins.forEach { assignment ->
                val identity = assignment.platform to assignment.pluginId
                val previousGroup = assignmentOwners.putIfAbsent(identity, groupName)
                if (previousGroup != null) {
                    plugin.logger.warning(
                        "Plugin ${assignment.platform} ${assignment.pluginId} is assigned to both " +
                            "jar-format-groups.$previousGroup and jar-format-groups.$groupName; " +
                            "the first group will be used"
                    )
                }
            }
        }

        return JarNameFormatter.resolveTemplate(platform, pluginId, globalFormat, groups.map { it.second })
    }

    fun shouldRenameExistingJars(): Boolean =
        !initialized || plugin.config.getBoolean("rename-existing-jars", true)

    fun getJarName(platform: MarketplacePlatform, pluginId: String, pluginName: String, version: String): String =
        JarNameFormatter.format(
            pluginName = pluginName,
            source = platform.name,
            version = version,
            template = getJarFormatTemplate(platform, pluginId),
            paperRuntime = gg.flyte.pluginportal.common.util.isPaperRuntime()
        )

    fun isDownloadPlatformEnabled(platform: MarketplacePlatform): Boolean =
        platform !in getDisabledDownloadPlatforms()

    /** Plugin names that updateAll skips. A missing key means none, so 3.x configs need no change. */
    fun getUpdateAllExclusions(): List<String> =
        if (!initialized) emptyList() else plugin.config.getStringList(UPDATE_ALL_EXCLUDE_PATH)

    /** Why updateAll skips this plugin, or null when it is eligible. */
    fun updateAllExclusion(plugin: LocalPlugin, configured: List<String> = getUpdateAllExclusions()): String? = when {
        // The marketplace path would stage a second Plugin Portal JAR beside the running one.
        plugin.isPluginPortal -> "update Plugin Portal with /${PluginPortalBase.plugin.commandName} upgrade"
        plugin.excludedFromUpdates -> "excluded with /pp blacklist"
        configured.any { it.trim().equals(plugin.name, ignoreCase = true) } -> "listed in $UPDATE_ALL_EXCLUDE_PATH"
        else -> null
    }

    /**
     * Saves [current] as the last version that ran. Returns the version it replaced when this start is an
     * upgrade, or null for a fresh install or an unchanged version.
     */
    fun recordRunVersion(current: String): String? {
        val stored = plugin.config.getString(LAST_RUN_VERSION_PATH)
        if (stored == current) return null
        plugin.config.set(LAST_RUN_VERSION_PATH, current)
        plugin.saveConfig()
        return previousRunVersion(stored, current, ranBefore)
    }

    /** 3.x and early 4.0 betas did not store a version, so an earlier run without one is an upgrade. */
    internal fun previousRunVersion(stored: String?, current: String, ranBefore: Boolean): String? = when {
        stored == current -> null
        stored != null -> stored
        ranBefore -> "an earlier version"
        else -> null
    }

    fun getDiscordWebhookUrl(): String? =
        getString(DISCORD_WEBHOOK_URL_PATH)?.trim()?.takeIf { it.isNotEmpty() }

    fun isTelemetryEnabled(): Boolean =
        initialized && plugin.config.getBoolean(TELEMETRY_ENABLED_PATH, true)

    fun allowsRemoteWrites(): Boolean =
        initialized && plugin.config.getBoolean(REMOTE_CONTROL_PATH, false)

    fun setRemoteWrites(enabled: Boolean) {
        plugin.config.set(REMOTE_CONTROL_PATH, enabled)
        plugin.saveConfig()
    }

    /**
     * Reloads all configuration from disk
     */
    fun reload() {
        plugin.reloadConfig()
        initDiscordWebhook(plugin)
        initPrivacyDefaults(plugin)
        initFeatures(plugin)
    }

    // Authentication key management
    
    /**
     * Sets the API key (any valid authentication key)
     */
    fun setApiKey(key: String): Boolean {
        return if (key.isNotEmpty()) {
            plugin.config.set("Authentication.ApiKey", key)
            plugin.saveConfig()
            true
        } else {
            false
        }
    }
    
    /**
     * Gets the API key
     */
    fun getApiKey(): String? {
        return plugin.config.getString("Authentication.ApiKey")
    }
    
    /**
     * Removes the authentication key
     */
    fun clearAuthenticationKey() {
        plugin.config.set("Authentication", null)
        plugin.saveConfig()
    }

}
