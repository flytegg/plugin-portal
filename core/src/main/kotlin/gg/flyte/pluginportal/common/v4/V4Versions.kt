package gg.flyte.pluginportal.common.v4

import gg.flyte.pluginportal.common.util.ExpiringCache
import gg.flyte.pluginportal.common.util.async
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Version lists for `--version` completion, from `GET /v4/projects/{ref}/versions`, loaded off the server thread. */
object V4Versions {
    private val cache = ExpiringCache<String, List<V4ListedVersion>>(5, TimeUnit.MINUTES, maxSize = 200)
    private val loading: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The cached list, or null while it loads in the background (or after a failed lookup, which the next call retries). */
    fun cachedOrLoad(ref: String, channel: String?, run: (() -> Unit) -> Unit = ::async, fetch: (String, String?) -> List<V4ListedVersion>? = ::fetch): List<V4ListedVersion>? {
        val key = "$ref|${v4Channel(channel).orEmpty()}"
        cache[key]?.let { return it }
        if (loading.add(key)) run {
            try { fetch(ref, channel)?.let { cache.put(key, it) } } finally { loading.remove(key) }
        }
        return null
    }

    fun clear() = cache.clear()

    private fun fetch(ref: String, channel: String?): List<V4ListedVersion>? = V4Api.versions(ref, channel).orNull()?.data
}

/** Version numbers for completion: those the API says fit this server first, each group newest first as the API sorts it. */
fun List<V4ListedVersion>.suggestions(): List<String> =
    sortedBy { it.skip != null }.map { it.version }.distinct()
