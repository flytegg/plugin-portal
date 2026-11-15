package gg.flyte.pluginportal.common

import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.util.ExpiringCache
import java.util.concurrent.TimeUnit

object SearchPlugins {
    private val searchCache = ExpiringCache<String, List<Plugin>>(1, TimeUnit.HOURS, maxSize = 1_000)

    fun search(query: String): List<Plugin> = search(query) { API.getPlugins(it) }

    /** Failed lookups return an empty list and are not cached, so the next search retries. */
    internal fun search(query: String, fetch: (String) -> Array<Plugin>?): List<Plugin> {
        searchCache[query]?.let { return it }
        val plugins = fetch(query)?.toList() ?: return emptyList()
        searchCache.put(query, plugins)
        return plugins
    }

    fun getCachedSearch(query: String): List<Plugin>? {
        return searchCache.snapshot().entries
            .firstOrNull { (key, _) -> query.contains(key, ignoreCase = true) }
            ?.value
    }
}
