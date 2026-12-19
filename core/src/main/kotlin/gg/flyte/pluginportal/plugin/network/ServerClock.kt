package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * The API's clock, from the optional top-level `serverTime` (epoch ms) on link, poll and connect
 * responses and on relay operation messages. Expiries set by the API are compared in its time,
 * so a wrong local clock cannot expire or extend them. An older API sends no `serverTime`: offset 0.
 */
internal class ServerClock(
    private val warn: (String) -> Unit,
    private val local: () -> Long = System::currentTimeMillis,
) {
    @Volatile var offset = 0L
        private set
    private val warned = AtomicBoolean(false)

    fun observe(message: JsonObject) {
        val serverTime = message.get("serverTime")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong
        offset = if (serverTime == null) 0 else serverTime - local()
        if (abs(offset) > MAX_SKEW_MS && warned.compareAndSet(false, true)) {
            val minutes = abs(offset) / 60_000
            warn("This server's clock is about $minutes minutes ${if (offset > 0) "behind" else "ahead of"} the Plugin Portal network service. " +
                "Plugin Portal uses the service's time for network expiries; correct the system clock.")
        }
    }

    fun now() = local() + offset

    companion object {
        const val MAX_SKEW_MS = 120_000L
    }
}
