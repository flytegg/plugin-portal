package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.Status
import gg.flyte.pluginportal.common.chat.accountKeysLine
import gg.flyte.pluginportal.common.chat.boxed
import gg.flyte.pluginportal.common.chat.status
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import gg.flyte.pluginportal.plugin.commands.*
import gg.flyte.pluginportal.plugin.commands.lamp.SafeFileNameValidator
import gg.flyte.pluginportal.plugin.commands.recognize.RecognizeAllSubCommand
import gg.flyte.pluginportal.plugin.commands.recognize.RecognizeSubCommand
import gg.flyte.pluginportal.plugin.websocket.TypedSocketManager
import gg.flyte.pluginportal.plugin.network.NetworkClient
import gg.flyte.pluginportal.plugin.network.ServerCommands
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration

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
        entitlement.refreshInBackground()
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
    fun awaitAuthed() = entitlement.awaitPremiumAccess()
    fun planLabel() = entitlement.planLabel()
    fun refreshEntitlement() = entitlement.refresh() is EntitlementState.Valid
    fun refreshEntitlementInBackground() = entitlement.refreshInBackground()
    fun needsKey() = entitlement.needsKey()

    /** A Premium command's refusal: why, and the account page when the owner needs a key. */
    fun lockedPremiumMessage(): Component = Component.join(JoinConfiguration.newlines(), listOfNotNull(
        status(Status.FAILURE, entitlement.lockedMessage()),
        accountKeysLine().takeIf { needsKey() },
    )).boxed()
    val networkStopped get() = !::network.isInitialized || network.isStopped

    fun stop() {
        if (!::runtime.isInitialized) return
        if (::network.isInitialized) network.close()
        TypedSocketManager.stop()
        PluginPortalBase.onDisable()
        runtime.close()
        // After Velocity and Sponge apply staged updates, and only once no plugin task can still change files.
        if (!Config.jarNames.renameExisting) return
        when {
            !runtime.serverStopping -> runtime.logger.info("Kept JAR names: the server did not report a full stop. Names change when the whole server stops.")
            !runtime.executor.isTerminated || !networkStopped -> runtime.logger.info("Kept JAR names for now: a Plugin Portal task was still running.")
            else -> LocalPluginCache.applyConfiguredNames()
        }
    }
}
