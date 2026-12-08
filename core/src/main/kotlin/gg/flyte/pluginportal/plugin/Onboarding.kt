package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.common.Config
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

            // Recognizing installed plugins is Premium (Dawson, 2026-12-08: "a big reason people actually pay").
            // Without Premium it only counts what Premium would track, and says so.
            val premium = PortalApplication.isAuthed()
            val recognition = Recognize.recognize(scan.untracked, channel = null, renameFiles = false, track = premium)
                ?: return runtime.logger.warning("Could not reach the Plugin Portal catalog to recognize your plugins. Plugin Portal tries again on the next start.")
            val tracked = scan.tracked + if (premium) recognition.recognized.size else 0
            val recognizable = if (premium) 0 else recognition.recognized.size
            ServerTelemetryManager.pluginCounts = tracked to recognition.unrecognized.size + recognizable

            val updates = if (tracked > 0 && Features.UPDATE.isEnabled()) MarketplacePluginCache.refreshUpdateCount() else null
            val result = OnboardingSummary(tracked, recognition.unrecognized.size, if (tracked == 0) 0 else updates, recognizable)
            summary = result
            if (updates != null) MarketplacePluginCache.markUpdatesAnnounced()
            onboardingLines(result, "/${runtime.commandName}", premium).forEach(runtime.logger::info)

            runtime.config.set(DONE_PATH, true)
            runtime.saveConfig()
        } catch (e: Exception) {
            runtime.logger.warning("Could not recognize your plugins: ${e.message ?: e::class.simpleName}. Plugin Portal tries again on the next start.")
        }
    }
}
