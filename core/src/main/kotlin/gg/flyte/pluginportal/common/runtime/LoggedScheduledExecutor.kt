package gg.flyte.pluginportal.common.runtime

import gg.flyte.pluginportal.common.logging.logText
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.logging.Level
import java.util.logging.Logger

/**
 * A scheduled pool that logs a task's uncaught failure. The JDK's keeps it inside a Future nobody reads,
 * so a failed background task (or a timer it stops) would otherwise leave no trace.
 */
class LoggedScheduledExecutor(threads: Int, private val threadName: String, private val logger: () -> Logger) :
    ScheduledThreadPoolExecutor(threads, { work -> Thread(work, threadName).apply { isDaemon = true } }) {

    override fun afterExecute(task: Runnable, thrown: Throwable?) {
        super.afterExecute(task, thrown)
        val failure = thrown ?: (task as? Future<*>)?.takeIf { it.isDone }?.let { future ->
            try { future.get(); null }
            catch (_: CancellationException) { null }
            catch (e: ExecutionException) { e.cause ?: e }
            catch (_: InterruptedException) { Thread.currentThread().interrupt(); null }
        } ?: return
        logger().log(Level.SEVERE, "Background task on $threadName failed: ${failure.logText()}", failure)
    }
}
