package gg.flyte.pluginportal.common.logging

import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

private val URL = Regex("""\b(https?|wss?)://([^/\s"'<>?#]+)[^\s"'<>]*""")

/** A URL's query or path can carry a token; a log keeps only its scheme and host. */
internal fun String.withoutUrlSecrets(): String = URL.replace(this) { "${it.groupValues[1]}://${it.groupValues[2]}/…" }

/** "Type: message" for a log line, with URLs cut to their host. */
fun Throwable.logText(): String =
    "${this::class.simpleName ?: "Error"}${message?.takeIf { it.isNotBlank() }?.let { ": " + it.withoutUrlSecrets() } ?: ""}"

/** The last warnings and errors Plugin Portal logged this run, for `/pp dump` and support bundles. */
object RecentFailures {
    private const val MAX = 15
    private val lines = ArrayDeque<String>()

    @Synchronized fun lines(): List<String> = lines.toList()

    @Synchronized fun record(record: LogRecord) {
        if (record.level.intValue() < Level.WARNING.intValue()) return
        val text = record.message.orEmpty() + (record.thrown?.let { " (${it.logText()})" } ?: "")
        lines.addLast("${java.time.Instant.ofEpochMilli(record.millis)} ${record.level} $text")
        while (lines.size > MAX) lines.removeFirst()
    }
}

/**
 * Plugin Portal's logger on every platform. It keeps each warning and error for [RecentFailures], then hands the
 * record to the platform's logger. Velocity 4 bridges JUL to Log4j and ignores added handlers, so the failures are
 * kept here, where Plugin Portal logs them.
 */
class PortalLogging(private val platform: Logger) : Logger(platform.name, null) {
    override fun isLoggable(level: Level) = platform.isLoggable(level)

    override fun log(record: LogRecord) {
        RecentFailures.record(record)
        platform.log(record)
    }
}
