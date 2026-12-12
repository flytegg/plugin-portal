package gg.flyte.pluginportal.common.runtime

import gg.flyte.pluginportal.common.logging.PortalLogging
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

    /** Like Velocity 4's Log4j bridge: it prints what it is given and ignores added handlers. */
    private class BridgeLogger(val printed: MutableList<LogRecord>) : Logger("failure-logging-test-bridge", null) {
        override fun addHandler(handler: Handler) {}
        override fun isLoggable(level: Level) = true
        override fun log(record: LogRecord) { printed += record }
    }

    @Test
    fun `recent failures are kept where Plugin Portal logs, even when the platform ignores handlers`() {
        val printed = mutableListOf<LogRecord>()
        val logger = PortalLogging(BridgeLogger(printed))
        logger.info("Loaded 3 plugins")
        logger.warning("Update of Foo failed: HTTP 503")
        logger.log(Level.SEVERE, "Editor websocket failed", java.io.IOException("closed"))

        // The platform still prints every line, at its level.
        assertEquals(listOf("Loaded 3 plugins", "Update of Foo failed: HTTP 503", "Editor websocket failed"), printed.map { it.message })
        assertEquals("failure-logging-test-bridge", printed.first().loggerName)
        val lines = RecentFailures.lines().takeLast(2)
        assertTrue(lines[0].endsWith("WARNING Update of Foo failed: HTTP 503"), lines[0])
        assertTrue(lines[1].endsWith("SEVERE Editor websocket failed (IOException: closed)"), lines[1])
        assertFalse(RecentFailures.lines().any { "Loaded 3 plugins" in it })
    }
}
