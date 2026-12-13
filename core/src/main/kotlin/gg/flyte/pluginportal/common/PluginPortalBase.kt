package gg.flyte.pluginportal.common

import gg.flyte.pluginportal.common.commands.*
import gg.flyte.pluginportal.common.commands.lamp.AudienceResolver
import gg.flyte.pluginportal.common.commands.lamp.CommandEnabledConditionValidator
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.commands.lamp.LampExceptionHandler
import gg.flyte.pluginportal.common.commands.lamp.MarketplacePlatformType
import gg.flyte.pluginportal.common.managers.ExternalPluginManager
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.managers.PluginPortalSelfUpdateManager
import gg.flyte.pluginportal.common.managers.ServerTelemetryManager
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import revxrsal.commands.Lamp
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import java.io.File

object PluginPortalBase {
    lateinit var plugin: PortalRuntime private set
    lateinit var info: PluginPortalInfo private set
    class PluginPortalInfo(
        val pluginJarFile: File,
        val hasPremiumEntitlement: () -> Boolean,
        val refreshPremiumEntitlement: () -> Boolean = hasPremiumEntitlement,
    )

    lateinit var lamp: Lamp<PortalCommandActor> private set

    // State
    var updateIsAvailable = false
    /** The newer Plugin Portal version from the last check, when known. */
    @Volatile var latestVersion: String? = null

    fun load(plugin: PortalRuntime, info: PluginPortalInfo, commands: Array<Any>, lampConfiguration: (Lamp.Builder<PortalCommandActor>) -> Unit) {
        this.plugin = plugin
        this.info = PluginPortalInfo(
            pluginJarFile = info.pluginJarFile,
            hasPremiumEntitlement = info.hasPremiumEntitlement,
            refreshPremiumEntitlement = info.refreshPremiumEntitlement,
        )

        // Load API and attach an auth key for endpoints that require it.
        API

        try {
            val apiKey = Config.getApiKey()
            if (apiKey != null) {
                // The Premium check reports whether the key is valid; attaching it proves nothing.
                API.enableAuthenticatedClient(apiKey)
            } else {
                plugin.logger.info("No API key found in config - authenticated API requests not enabled")
                plugin.logger.info("Use '/${plugin.commandName} key set <key>' to add authentication")
            }
        } catch (e: Exception) {
            plugin.logger.warning("Failed to enable authenticated API requests: ${e.message}")
        }
        
        Config.recordRunVersion(plugin.description.version)?.let { previous ->
            WhatsNew.lines(previous, plugin.description.version, "/${plugin.commandName}").forEach(plugin.logger::info)
        }

        ExternalPluginManager.load().forEach { plugin.logger.warning("Invalid external plugin config: $it") }
        gg.flyte.pluginportal.plugin.adapters.AdapterPluginCache.load()
        LocalPluginCache.load()
        ExternalPluginManager.executeAsync {
            runCatching { ExternalPluginManager.verifyInstalledPluginStates() }.onFailure {
                plugin.logger.warning("Could not verify external plugin state: ${it.message ?: it::class.simpleName}")
            }
        }
        run {
            ExternalPluginManager.executeAsync {
                runCatching { ExternalPluginManager.updateAll(includeManual = false) }.onSuccess { results ->
                    results.forEach { result ->
                        if (result.success) plugin.logger.info(result.message)
                        else plugin.logger.warning(result.message)
                    }
                }.onFailure {
                    plugin.logger.warning("Could not update external plugins: ${it.message ?: it::class.simpleName}")
                }
            }
        }


        // Plugin Portal's own update already ran in the bootstrap, before anything else loaded. Report it.
        PluginPortalSelfUpdateManager.updater()?.let { updater ->
            val current = plugin.description.version
            val decision = updater.last()
            val target = decision?.target
            val staged = decision?.staged != null
            updateIsAvailable = target != null && !staged
            latestVersion = target?.version?.takeIf { updateIsAvailable }
            when {
                target != null && staged -> {
                    ServerTelemetryManager.recordSucceeded(ServerTelemetryManager.Change.SELF_UPDATE)
                    async {
                        ServerTelemetryManager.recordUpdateQueued(target.version)
                        DiscordWebhookNotifier.pluginPortalUpdated(current, target.version, automatic = true)
                    }
                }
                target != null && decision.action == gg.flyte.pluginportal.bootstrap.SelfUpdate.Action.STAGE ->
                    ServerTelemetryManager.recordFailed(ServerTelemetryManager.Change.SELF_UPDATE, "download_failed")
            }
        }

        // Onboarding, then the update checks it may have added plugins to, then telemetry with this start's counts.
        async {
            gg.flyte.pluginportal.plugin.Onboarding.runAtStartup()
            MarketplacePluginCache.startCacheLoader()
            ServerTelemetryManager.recordStartup()
        }

        // Register Commands, etc.
        lamp = Lamp.builder<PortalCommandActor>()
            .senderResolver(AudienceResolver())
            .permissionForAnnotation(gg.flyte.pluginportal.common.commands.lamp.CommandPermission::class.java) { permission ->
                revxrsal.commands.command.CommandPermission { actor -> actor.hasPermission(permission.value) }
            }
            .commandCondition(CommandEnabledConditionValidator())
            .commandCondition(gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuthValidator())
            .exceptionHandler(LampExceptionHandler())
            .parameterTypes {
                it.addParameterType(MarketplacePlatform::class.java, MarketplacePlatformType())
            }
            .apply(lampConfiguration)
            .build()

        lamp.register(
            // Shared Commands
            InstallSubCommand(),
            InstallURLSubCommand(),
            UpdateSubCommand(),
            BlacklistSubCommand(),
            PlatformSubCommand(),
            DeleteSubCommand(),
            HelpSubCommand(),
            ViewSubCommand(),
            SearchSubCommand(),
            ListSubCommand(),
            DumpSubCommand(),
            SupportSubCommand(),
            ConfigSubCommand(),
            ConfirmManualUpdateSubCommand(),
            VersionSubCommand(),
            AuthSubCommand(),  // Authentication key management
            UpgradeSubCommand(), // Self-Upgrade
            // Additional Commands
            *commands
        )

    }

    fun onDisable() {
        ExternalPluginManager.close()
        MarketplacePluginCache.stopCacheLoader()
    }

}
