package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.types.PluginActionResponse
import gg.flyte.pluginportal.common.types.SocketAction
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

class PluginChangeLockTest {
    @Test fun `remote, editor and local changes never run at the same time, and a nested change does not deadlock`() {
        val running = AtomicInteger()
        val most = AtomicInteger()
        val start = CountDownLatch(1)
        fun change() {
            most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            Thread.sleep(20)
            running.decrementAndGet()
        }
        // A remote action that makes a nested local change, as update does through installUpdate and download.
        val remote = SocketAction<Unit>("update") { PluginModificationManager.exclusive { change() }; PluginActionResponse(true) }
        val pool = Executors.newFixedThreadPool(6)
        repeat(6) { index ->
            pool.execute {
                start.await()
                if (index % 2 == 0) remote.run(Unit) else PluginModificationManager.exclusive { change() }
            }
        }
        start.countDown()
        pool.shutdown()
        assertEquals(true, pool.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals(1, most.get())
    }
}
