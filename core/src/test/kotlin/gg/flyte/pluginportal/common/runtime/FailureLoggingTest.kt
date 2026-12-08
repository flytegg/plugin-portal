package gg.flyte.pluginportal.common.runtime

import gg.flyte.pluginportal.common.logging.RecentFailures
import gg.flyte.pluginportal.common.logging.logText
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FailureLoggingTest {
    private fun captureLogger(name: String, records: MutableList<LogRecord>, latch: CountDownLatch? = null) =
        Logger.getLogger(name).apply {
            useParentHandlers = false
            addHandler(object : Handler() {
                override fun publish(record: LogRecord) { synchronized(records) { records += record }; latch?.countDown() }
                override fun flush() {}
                override fun close() {}
            })
        }

    @Test
    fun `a background task that throws is logged with its cause`() {
        val records = mutableListOf<LogRecord>()
        val latch = CountDownLatch(1)
        val logger = captureLogger("failure-logging-test-executor", records, latch)
        val executor = LoggedScheduledExecutor(1, "test-worker") { logger }
        executor.execute { error("plugins.json is locked") }
        executor.execute { } // A task that succeeds logs nothing.
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        executor.shutdown()
        executor.awaitTermination(5, TimeUnit.SECONDS)

        val record = records.single()
        assertEquals(Level.SEVERE, record.level)
        assertEquals("Background task on test-worker failed: IllegalStateException: plugins.json is locked", record.message)
        assertEquals("plugins.json is locked", record.thrown.message)
    }

    @Test
    fun `a repeating task that throws is logged and keeps running`() {
        val records = mutableListOf<LogRecord>()
        val runs = CountDownLatch(3)
        val logger = captureLogger("failure-logging-test-timer", records)
        val executor = LoggedScheduledExecutor(1, "test-timer") { logger }
        executor.scheduleAtFixedRate({ runs.countDown(); error("heartbeat failed") }, 0, 10, TimeUnit.MILLISECONDS)
        assertTrue(runs.await(5, TimeUnit.SECONDS), "the timer stopped after its first failure")
        executor.shutdownNow()
        assertTrue(synchronized(records) { records.first().message }.startsWith("Repeating task on test-timer failed"))
    }

    @Test
    fun `log text keeps a URL's host and drops its path and query`() {
        val failure = java.io.IOException("Server returned HTTP response code: 403 for URL: https://api.polymart.org/v1/download?token=abc123")
        val text = failure.logText()
        assertEquals("IOException: Server returned HTTP response code: 403 for URL: https://api.polymart.org/…", text)
        assertFalse("abc123" in text)
    }

    @Test
    fun `recent failures keep the last warnings only`() {
        val logger = Logger.getLogger("failure-logging-test-recent").apply { useParentHandlers = false }
        RecentFailures.install(logger)
        logger.info("Loaded 3 plugins")
        logger.warning("Update of Foo failed: HTTP 503")
        val lines = RecentFailures.lines()
        assertTrue(lines.last().endsWith("WARNING Update of Foo failed: HTTP 503"))
        assertFalse(lines.any { "Loaded 3 plugins" in it })
    }
}
