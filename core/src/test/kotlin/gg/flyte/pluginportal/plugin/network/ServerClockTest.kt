package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ServerClockTest {
    private var local = 1_000_000_000L
    private val warnings = mutableListOf<String>()
    private val clock = ServerClock(warnings::add) { local }
    private fun message(serverTime: Long?) = JsonObject().apply { serverTime?.let { addProperty("serverTime", it) } }

    @Test fun `now follows the API's serverTime, and a response without it falls back to the local clock`() {
        clock.observe(message(local + 5_000))
        assertEquals(local + 5_000, clock.now())
        local += 1_000
        assertEquals(local + 5_000, clock.now(), "the offset holds as local time moves")
        clock.observe(message(null))
        assertEquals(local, clock.now())
    }

    @Test fun `a skew over two minutes warns once, a smaller one never`() {
        clock.observe(message(local + ServerClock.MAX_SKEW_MS))
        assertEquals(0, warnings.size)
        clock.observe(message(local - 5 * 60_000))
        clock.observe(message(local + 5 * 60_000))
        assertEquals(1, warnings.size)
    }
}
