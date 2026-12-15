package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.bootstrap.SelfUpdate
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import gg.flyte.pluginportal.common.util.async
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Plugin Portal's own updates. The signed release manifest is the only source, read by the plain-Java
 * [SelfUpdate] bootstrap: at startup before anything else loads, every 12 hours after that, and here for
 * `/pp upgrade`.
 */
object PluginPortalSelfUpdateManager {
    const val DEFAULT_CHANNEL = "stable"
    private var periodic: PeriodicCheck? = null

    /** Null when the platform main class didn't start the updater. */
    fun updater(): SelfUpdate? = SelfUpdate.installed()

    /** Reports the startup check, then checks again every 12 hours on [executor] until [stopPeriodicCheck]. */
    fun start(executor: ScheduledExecutorService) {
        val updater = updater() ?: return
        report(updater.last())
        periodic?.stop()
        periodic = PeriodicCheck({ delay, task -> executor.schedule(task, delay, TimeUnit.MILLISECONDS) }) {
            updater.recheck()?.let(::report)
        }.also { it.start() }
    }

    fun stopPeriodicCheck() {
        periodic?.stop()
        periodic = null
    }

    /** Telemetry and the Discord webhook for a staged update; the join notice for one that isn't staged. */
    private fun report(decision: SelfUpdate.Decision?) {
        val current = PluginPortalBase.plugin.description.version
        val target = decision?.target
        val staged = decision?.staged != null
        PluginPortalBase.updateIsAvailable = target != null && !staged
        PluginPortalBase.latestVersion = target?.version?.takeIf { PluginPortalBase.updateIsAvailable }
        when {
            target != null && staged -> {
                ServerTelemetryManager.recordSucceeded(ServerTelemetryManager.Change.SELF_UPDATE)
                async {
                    ServerTelemetryManager.recordUpdateQueued(target.version)
                    DiscordWebhookNotifier.pluginPortalUpdated(current, target.version, automatic = true)
                }
            }
            target != null && decision.action == SelfUpdate.Action.STAGE ->
                ServerTelemetryManager.recordFailed(ServerTelemetryManager.Change.SELF_UPDATE, "download_failed")
        }
    }

    /** The manifest knows `stable` and `beta`; `release` is the old name for stable. */
    fun normalizeChannel(channel: String?): String? =
        when (channel?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }) {
            null -> null
            "stable", "release" -> "stable"
            "beta" -> "beta"
            else -> "unknown"
        }

    /** Stable for stable installs; a prerelease install follows beta. */
    fun installedChannel(version: String) = if ('-' in version) "beta" else DEFAULT_CHANNEL
}

/**
 * Runs [check] every 12 hours, give or take up to an hour at random so servers started together don't all
 * ask at once, until [stop]. [schedule] runs a task after a delay in milliseconds: the runtime's executor,
 * or a fake clock in tests. A run that throws still schedules the next one.
 */
internal class PeriodicCheck(
    private val schedule: (Long, Runnable) -> Future<*>,
    private val random: Random = Random.Default,
    private val check: () -> Unit,
) {
    private var next: Future<*>? = null
    private var stopped = false

    fun start() = scheduleNext()

    @Synchronized fun stop() {
        stopped = true
        next?.cancel(false)
    }

    @Synchronized private fun scheduleNext() {
        if (stopped) return
        next = schedule(INTERVAL_MS - JITTER_MS + random.nextLong(2 * JITTER_MS)) {
            try {
                if (!isStopped()) check()
            } finally {
                scheduleNext()
            }
        }
    }

    @Synchronized private fun isStopped() = stopped

    companion object {
        val INTERVAL_MS = TimeUnit.HOURS.toMillis(12)
        val JITTER_MS = TimeUnit.HOURS.toMillis(1)
    }
}

internal fun comparePluginPortalVersions(left: String, right: String): Int = SelfUpdate.compareVersions(left, right)
