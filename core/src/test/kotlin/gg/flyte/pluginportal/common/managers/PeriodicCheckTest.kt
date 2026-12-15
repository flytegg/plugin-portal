package gg.flyte.pluginportal.common.managers

import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PeriodicCheckTest {
    private val immediate = Executor(Runnable::run)
    private val hour = TimeUnit.HOURS.toMillis(1)

    /** A clock that only moves when the test says so, and runs what falls due on the way. */
    private class FakeClock {
        var now = 0L
        private val pending = mutableListOf<Task>()

        inner class Task(val at: Long, val run: Runnable) : Future<Unit> {
            var cancelled = false
            override fun cancel(mayInterruptIfRunning: Boolean) = (!cancelled).also { cancelled = true; pending.remove(this) }
            override fun isCancelled() = cancelled
            override fun isDone() = cancelled || this !in pending
            override fun get() = Unit
            override fun get(timeout: Long, unit: TimeUnit) = Unit
        }

        fun schedule(delay: Long, run: Runnable): Future<*> = Task(now + delay, run).also { pending += it }

        fun advance(millis: Long) {
            val end = now + millis
            while (true) {
                val due = pending.filter { it.at <= end }.minByOrNull { it.at } ?: break
                pending.remove(due)
                now = due.at
                runCatching { due.run.run() } // the executor logs a throwing task; the schedule must survive it
            }
            now = end
        }

        val scheduled get() = pending.size
    }

    @Test fun `checks every 12 hours give or take an hour, never at startup`() {
        val clock = FakeClock()
        val at = mutableListOf<Long>()
        PeriodicCheck(clock::schedule, Random(7), immediate) { at += clock.now }.start()

        clock.advance(11 * hour - 1)
        assertTrue(at.isEmpty(), "checked ${at.size} times before 11 hours")
        clock.advance(30 * 24 * hour)

        val gaps = (listOf(0L) + at).zipWithNext { a, b -> b - a }
        assertTrue(gaps.size in 56..65, "${gaps.size} checks in a month")
        assertTrue(gaps.all { it in 11 * hour until 13 * hour }, gaps.toString())
        assertTrue(gaps.toSet().size > 1, "no jitter: $gaps")
        assertEquals(1, clock.scheduled)
    }

    @Test fun `servers started together spread their checks`() {
        val clock = FakeClock()
        val firstCheck = LongArray(50) { -1L }
        repeat(50) { server ->
            PeriodicCheck(clock::schedule, Random(server), immediate) { if (firstCheck[server] < 0) firstCheck[server] = clock.now }.start()
        }
        clock.advance(13 * hour)
        val times = firstCheck.toList()
        assertTrue(times.all { it in 11 * hour until 13 * hour }, times.toString())
        assertTrue(times.toSet().size > 40, "${times.toSet().size} distinct check times for 50 servers")
    }

    @Test fun `stop cancels the next check, also from inside a check`() {
        val clock = FakeClock()
        var checks = 0
        val stopped = PeriodicCheck(clock::schedule, Random(1), immediate) { checks++ }.apply { start(); stop() }
        clock.advance(48 * hour)
        assertEquals(0, checks)
        assertEquals(0, clock.scheduled)

        lateinit var selfStopping: PeriodicCheck
        selfStopping = PeriodicCheck(clock::schedule, Random(2), immediate) { checks++; selfStopping.stop() }.apply { start() }
        clock.advance(48 * hour)
        assertEquals(1, checks)
        assertEquals(0, clock.scheduled)
        stopped.stop() // stopping twice is fine
    }

    @Test fun `a check that throws keeps the schedule`() {
        val clock = FakeClock()
        var checks = 0
        PeriodicCheck(clock::schedule, Random(3), immediate) { checks++; error("API down") }.start()
        clock.advance(40 * hour)
        assertTrue(checks >= 3, "$checks checks")
        assertEquals(1, clock.scheduled)
    }
}
