package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.bootstrap.SelfUpdate
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.notifications.DiscordWebhookNotifier
import gg.flyte.pluginportal.common.util.async
import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.function.BooleanSupplier
import kotlin.concurrent.thread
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
            updater.recheck(it)?.let(::report)
        }.also { it.start() }
    }

    fun stopPeriodicCheck() {
        updater()?.stop()
        periodic?.stop()
        periodic = null
    }

    /** A manual check can learn about a pull before the next scheduled check. */
    fun checkForUpgrade(updater: SelfUpdate, channel: String): SelfUpdate.Decision? {
        val decision = updater.check(channel, true) ?: return null
        if (PluginPortalBase.latestVersion?.let(updater::isPulled) == true) {
            PluginPortalBase.updateIsAvailable = false
            PluginPortalBase.latestVersion = null
        }
        return decision
    }

    /** Telemetry and the Discord webhook for a staged update; the join notice for one that isn't staged. */
    private fun report(decision: SelfUpdate.Decision?) {
        val target = decision?.target
        val staged = decision?.staged != null
        PluginPortalBase.updateIsAvailable = target != null && !staged
        PluginPortalBase.latestVersion = target?.version?.takeIf { PluginPortalBase.updateIsAvailable }
        when {
            target != null && decision.newlyStaged -> {
                val current = PluginPortalBase.plugin.description.version
                ServerTelemetryManager.recordSucceeded(ServerTelemetryManager.Change.SELF_UPDATE)
                async {
                    ServerTelemetryManager.recordUpdateQueued(target.version)
                    DiscordWebhookNotifier.pluginPortalUpdated(current, target.version, automatic = true)
                }
            }
            target != null && !staged && decision.action == SelfUpdate.Action.STAGE ->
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
    // HttpURLConnection reads can outlive cancellation. Keep them off the pool that shutdown drains.
    private val worker: Executor = Executor { task -> thread(isDaemon = true, name = "PluginPortal-self-update") { task.run() } },
    private val check: (BooleanSupplier) -> Unit,
) : BooleanSupplier {
    private var next: Future<*>? = null
    @Volatile private var stopped = false

    fun start() = scheduleNext()

    @Synchronized fun stop() {
        stopped = true
        next?.cancel(false)
    }

    @Synchronized private fun scheduleNext() {
        if (stopped) return
        next = schedule(INTERVAL_MS - JITTER_MS + random.nextLong(2 * JITTER_MS)) {
            worker.execute {
                try {
                    if (!stopped) check(this)
                } finally {
                    scheduleNext()
                }
            }
        }
    }

    override fun getAsBoolean() = stopped

    companion object {
        val INTERVAL_MS = TimeUnit.HOURS.toMillis(12)
        val JITTER_MS = TimeUnit.HOURS.toMillis(1)
    }
}

internal fun comparePluginPortalVersions(left: String, right: String): Int = SelfUpdate.compareVersions(left, right)
