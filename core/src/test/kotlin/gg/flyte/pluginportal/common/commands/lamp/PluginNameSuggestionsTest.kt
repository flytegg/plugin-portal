package gg.flyte.pluginportal.common.commands.lamp

import gg.flyte.pluginportal.common.types.Platforms
import gg.flyte.pluginportal.common.types.Plugin
import org.junit.jupiter.api.Test
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PluginNameSuggestionsTest {
    private fun plugin(name: String) = Plugin(name.lowercase(), name, 0, Platforms(null, null, null, null), Date(0), Date(0))

    @Test fun `a search that is not cached never waits for the API`() {
        val release = CountDownLatch(1)
        val fetches = AtomicInteger()
        val slowFetch: (String) -> Array<Plugin>? = { query ->
            fetches.incrementAndGet()
            release.await(10, TimeUnit.SECONDS)
            assertEquals("Qzx", query)
            arrayOf(plugin("QzxPerms"), plugin("Qzx Crates"), plugin("Other"))
        }
        val background = Executors.newSingleThreadExecutor()
        val run: (() -> Unit) -> Unit = { background.execute(it) }

        val started = System.nanoTime()
        assertEquals(listOf("(Searching...)"), pluginNameSuggestions("Qzx", slowFetch, run))
        assertEquals(listOf("(Searching...)"), pluginNameSuggestions("QzxP", slowFetch, run), "still searching")
        assertTrue(System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(500), "returned without waiting")

        release.countDown()
        background.shutdown()
        assertTrue(background.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(1, fetches.get(), "one search per prefix while it runs")
        assertEquals(listOf("QzxPerms", "Qzx Crates"), pluginNameSuggestions("Qzx", slowFetch, run))
        assertEquals(listOf("QzxPerms"), pluginNameSuggestions("qzxp", slowFetch, run))
        assertEquals(listOf("(Keep typing...)"), pluginNameSuggestions("Qz", slowFetch, run))
    }

    @Test fun `a failed search is retried by the next completion`() {
        val fetches = AtomicInteger()
        val run: (() -> Unit) -> Unit = { it() }
        assertEquals(listOf("(Searching...)"), pluginNameSuggestions("Wvy", { fetches.incrementAndGet(); null }, run))
        assertEquals(listOf("(Searching...)"), pluginNameSuggestions("Wvy", { fetches.incrementAndGet(); arrayOf(plugin("Wvyx")) }, run))
        assertEquals(listOf("Wvyx"), pluginNameSuggestions("Wvy", { error("cached") }, run))
        assertEquals(2, fetches.get())
    }
}
