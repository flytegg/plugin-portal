package gg.flyte.pluginportal.common.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

class ExpiringCacheTest {
    private var now = 0L
    private fun cache(maxSize: Int = 10) = ExpiringCache<String, String>(2, TimeUnit.HOURS, maxSize) { now }

    @Test
    fun `entries expire after the write ttl`() {
        val cache = cache()
        cache.put("a", "1")

        now = TimeUnit.HOURS.toNanos(2) - 1
        assertEquals("1", cache["a"])

        now = TimeUnit.HOURS.toNanos(2)
        assertNull(cache["a"])
        assertEquals(emptyMap<String, String>(), cache.snapshot())
    }

    @Test
    fun `rewriting an entry restarts its ttl`() {
        val cache = cache()
        cache.put("a", "1")
        now = TimeUnit.HOURS.toNanos(1)
        cache.put("a", "2")

        now = TimeUnit.HOURS.toNanos(2) + 1
        assertEquals("2", cache["a"])
    }

    @Test
    fun `exceeding the maximum size evicts the oldest writes first`() {
        val cache = cache(maxSize = 2)
        cache.put("a", "1"); now++
        cache.put("b", "2"); now++
        cache.put("c", "3")

        assertEquals(mapOf("b" to "2", "c" to "3"), cache.snapshot())
    }
}
