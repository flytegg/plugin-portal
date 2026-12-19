package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.logging.logText
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.OnboardingSummary
import gg.flyte.pluginportal.common.chat.onboardingLines
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.managers.ServerTelemetryManager
import gg.flyte.pluginportal.plugin.commands.recognize.Recognize

/**
 * The first start: track the plugins the catalog knows by their exact files, check them for updates, and say
 * what was found. It reports only; nothing is installed or updated.
 */
object Onboarding {
    private const val DONE_PATH = "Onboarding.Done"

    /** This run's summary, shown to operators who join. Null when onboarding did not run this start. */
    @Volatile var summary: OnboardingSummary? = null
        private set

    /** Runs off the main thread at every start: onboards once, and counts the folder's plugins for telemetry. */
    fun runAtStartup() {
        val runtime = PortalApplication.runtime
        try {
            val done = runtime.config.getBoolean(DONE_PATH, false)
            if (done && !Config.isTelemetryEnabled()) return
            val scan = Recognize.scanFolder() ?: return
            ServerTelemetryManager.pluginCounts = scan.tracked to scan.untracked.size
            if (done || !Features.RECOGNISE.isEnabled()) return
            // Recognition is Premium, and onboarding never advertises it (Dawson, 2026-12-08). Without a key it
            // stays silent and runs on the first start after a key is added. The startup key check may still be running.
            if (!PortalApplication.awaitAuthed()) return

            val recognition = Recognize.recognize(scan.untracked, channel = null, renameFiles = false)
                ?: return runtime.logger.warning("Could not reach the Plugin Portal catalog to recognize your plugins. Plugin Portal tries again on the next start.")
            val tracked = scan.tracked + recognition.recognized.size
            ServerTelemetryManager.pluginCounts = tracked to recognition.unrecognized.size

            val updates = if (tracked > 0 && Features.UPDATE.isEnabled()) MarketplacePluginCache.refreshUpdateCount() else null
            val result = OnboardingSummary(tracked, recognition.unrecognized.size, if (tracked == 0) 0 else updates)
            summary = result
            if (updates != null) MarketplacePluginCache.markUpdatesAnnounced()
            onboardingLines(result, "/${runtime.commandName}", PluginPortalBase.info.hasPremiumEntitlement()).forEach(runtime.logger::info)

            runtime.config.set(DONE_PATH, true)
            runtime.saveConfig()
        } catch (e: Exception) {
            runtime.logger.log(java.util.logging.Level.WARNING, "Could not recognize your plugins (${e.logText()}). Plugin Portal tries again on the next start.", e)
        }
    }
}
