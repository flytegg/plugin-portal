package gg.flyte.pluginportal.common.adapters.external

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.util.PortalHttp
import java.time.Duration

interface ExternalPluginProvider {
    val id: String
    fun resolve(config: ExternalPluginConfig): ExternalArtifact
}

internal fun interface ExternalJsonClient {
    fun get(url: String): JsonElement
}

internal object HttpExternalJsonClient : ExternalJsonClient {
    private val client = PortalHttp.newClient(connectTimeout = Duration.ofSeconds(15))

    override fun get(url: String): JsonElement {
        // 15 s connect plus 30 s read, the former OkHttp limits.
        val request = PortalHttp.request(url, Duration.ofSeconds(45))
            .header("Accept", "application/json")
            .setHeader("User-Agent", "PluginPortal/1.0")
            .build()

        val response = PortalHttp.send(request, client)
        if (!response.isSuccessful) {
            throw ExternalPluginException("Provider request failed with HTTP ${response.code}")
        }
        return runCatching { JsonParser.parseString(response.body) }
            .getOrElse { throw ExternalPluginException("Provider returned invalid JSON") }
    }
}

class ExternalPluginException(message: String) : Exception(message)
