package gg.flyte.pluginportal.common

import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.util.ExpiringCache
import java.util.concurrent.TimeUnit

object SearchPlugins {
    private val searchCache = ExpiringCache<String, List<Plugin>>(1, TimeUnit.HOURS, maxSize = 1_000)

    fun search(query: String): List<Plugin> = search(query) { API.getPlugins(it) }

    /** Failed lookups return an empty list and are not cached, so the next search retries. */
    fun search(query: String, fetch: (String) -> Array<Plugin>?): List<Plugin> {
        searchCache[query]?.let { return it }
        val plugins = fetch(query)?.toList() ?: return emptyList()
        searchCache.put(query, plugins)
        return plugins
    }

    private val searching = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Forgets cached results, so the next search asks the API again. */
    fun clear() = searchCache.clear()

    /**
     * Cached results for [query], or null after starting one search for its first three letters through [run].
     * Completion calls this on the server thread, so it never waits for [fetch].
     */
    fun cachedOrStart(query: String, fetch: (String) -> Array<Plugin>?, run: (() -> Unit) -> Unit): List<Plugin>? {
        getCachedSearch(query)?.let { return it }
        val key = query.take(3)
        if (searching.add(key.lowercase())) {
            try { run { try { search(key, fetch) } finally { searching.remove(key.lowercase()) } } }
            catch (failure: Exception) { searching.remove(key.lowercase()); throw failure }
        }
        return null
    }

    fun getCachedSearch(query: String): List<Plugin>? {
        return searchCache.snapshot().entries
            .firstOrNull { (key, _) -> query.contains(key, ignoreCase = true) }
            ?.value
    }
}
