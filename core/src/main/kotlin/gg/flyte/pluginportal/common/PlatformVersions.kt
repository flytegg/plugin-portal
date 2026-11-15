package gg.flyte.pluginportal.common

import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.util.ExpiringCache
import gg.flyte.pluginportal.common.util.async
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Full version lists for tab completion, loaded off the server thread and kept for a few minutes. */
object PlatformVersions {
    private val cache = ExpiringCache<PlatformId, List<Version>>(5, TimeUnit.MINUTES, maxSize = 200)
    private val loading: MutableSet<PlatformId> = ConcurrentHashMap.newKeySet()

    /** The cached list, or null while it loads in the background (or after a failed lookup, which the next call retries). */
    fun cachedOrLoad(id: PlatformId): List<Version>? {
        cache[id]?.let { return it }
        if (loading.add(id)) async {
            try { load(id) { API.getPluginVersions(it)?.toList() } } finally { loading.remove(id) }
        }
        return null
    }

    fun load(id: PlatformId, fetch: (PlatformId) -> List<Version>?): List<Version>? =
        fetch(id)?.also { cache.put(id, it) }
}
