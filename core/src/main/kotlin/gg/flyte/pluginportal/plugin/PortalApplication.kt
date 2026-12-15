package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import gg.flyte.pluginportal.plugin.commands.*
import gg.flyte.pluginportal.plugin.commands.lamp.SafeFileNameValidator
import gg.flyte.pluginportal.plugin.commands.recognize.RecognizeAllSubCommand
import gg.flyte.pluginportal.plugin.commands.recognize.RecognizeSubCommand
import gg.flyte.pluginportal.plugin.websocket.TypedSocketManager
import gg.flyte.pluginportal.plugin.network.NetworkClient
import gg.flyte.pluginportal.plugin.network.ServerCommands

object PortalApplication {
    lateinit var runtime: PortalRuntime
        private set
    private lateinit var entitlement: EntitlementManager
    lateinit var network: NetworkClient
        private set

    fun start(runtime: PortalRuntime) {
        this.runtime = runtime
        Config.init(runtime)
        entitlement = EntitlementManager(runtime)
        entitlement.loadConfiguredKey()
        entitlement.refresh()
        PluginPortalBase.load(runtime, PluginPortalBase.PluginPortalInfo(
            runtime.jarFile, ::isAuthed, ::refreshEntitlement,
        ), arrayOf(
            ImportSubCommand(), ExportSubCommand(), UpdateAllSubCommand(), ScanSubCommand(),
            RecognizeSubCommand(), RecognizeAllSubCommand(), EditorSubCommand(), ExternalSubCommand(), ServerCommands(),
        )) { it.parameterValidator(String::class.java, SafeFileNameValidator()) }
        network = NetworkClient(runtime)
        network.start()
    }

    fun isAuthed() = entitlement.hasPremiumAccess()
    fun planLabel() = entitlement.planLabel()
    fun refreshEntitlement() = entitlement.refresh() is EntitlementState.Valid
    fun lockedPremiumMessage() = entitlement.lockedMessage()
    val networkStopped get() = !::network.isInitialized || network.isStopped

    fun stop() {
        if (!::runtime.isInitialized) return
        if (::network.isInitialized) network.close()
        TypedSocketManager.stop()
        PluginPortalBase.onDisable()
        runtime.close()
        // After Velocity and Sponge apply staged updates, and only once no plugin task can still change files.
        if (runtime.serverStopping && runtime.executor.isTerminated && networkStopped) {
            LocalPluginCache.applyConfiguredNames()
        }
    }
}
