package gg.flyte.pluginportal.common.logging

import java.util.logging.Handler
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
object RecentFailures : Handler() {
    private const val MAX = 15
    private val lines = ArrayDeque<String>()

    fun install(logger: Logger) {
        if (this !in logger.handlers) logger.addHandler(this)
    }

    @Synchronized fun lines(): List<String> = lines.toList()

    @Synchronized override fun publish(record: LogRecord) {
        if (record.level.intValue() < Level.WARNING.intValue()) return
        val text = record.message.orEmpty() + (record.thrown?.let { " (${it.logText()})" } ?: "")
        lines.addLast("${java.time.Instant.ofEpochMilli(record.millis)} ${record.level} $text")
        while (lines.size > MAX) lines.removeFirst()
    }

    override fun flush() {}
    override fun close() {}
}
