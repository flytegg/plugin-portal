package gg.flyte.pluginportal.common.util

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Thread-safe map whose entries expire a fixed time after they are written. */
class ExpiringCache<K : Any, V : Any>(
    ttl: Long,
    unit: TimeUnit,
    private val maxSize: Int,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private class Entry<V>(val value: V, val writtenAt: Long)

    private val ttlNanos = unit.toNanos(ttl)
    private val entries = ConcurrentHashMap<K, Entry<V>>()

    operator fun get(key: K): V? {
        val entry = entries[key] ?: return null
        if (isLive(entry)) return entry.value
        entries.remove(key, entry)
        return null
    }

    fun put(key: K, value: V) {
        entries[key] = Entry(value, nanoTime())
        if (entries.size > maxSize) evict()
    }

    fun clear() = entries.clear()

    /** Live entries at the time of the call. */
    fun snapshot(): Map<K, V> = entries.entries
        .filter { isLive(it.value) }
        .associate { it.key to it.value.value }

    private fun isLive(entry: Entry<V>) = nanoTime() - entry.writtenAt < ttlNanos

    @Synchronized
    private fun evict() {
        entries.entries.removeIf { !isLive(it.value) }
        val excess = entries.size - maxSize
        if (excess <= 0) return
        entries.entries.sortedBy { it.value.writtenAt }.take(excess).forEach { entries.remove(it.key, it.value) }
    }
}
