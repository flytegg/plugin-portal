package gg.flyte.pluginportal.plugin

import com.google.gson.annotations.SerializedName
import gg.flyte.pluginportal.common.util.GSON
import gg.flyte.pluginportal.common.util.PortalHttp
import java.net.URLEncoder

// Same User-Agent string Modrinth4J built from these fields.
private val USER_AGENT = "Flyte/PluginPortal/${PortalApplication.runtime.description.version} (hello@flyte.gg)"

data class ModrinthVersion(
    val name: String,
    val loaders: List<String>,
    @SerializedName("version_type") val versionType: String,
    val files: List<ModrinthFile>,
)

data class ModrinthFile(val primary: Boolean)

/** GET https://api.modrinth.com/v2/project/{id|slug}/version, filtered by featured status. */
fun getModrinthProjectVersions(idOrSlug: String, featured: Boolean): List<ModrinthVersion> {
    val project = URLEncoder.encode(idOrSlug, Charsets.UTF_8).replace("+", "%20")
    val request = PortalHttp.request("https://api.modrinth.com/v2/project/$project/version?featured=$featured")
        .header("User-Agent", USER_AGENT)
        .build()
    val response = PortalHttp.send(request)
    check(response.isSuccessful) { "Modrinth returned HTTP ${response.code}" }
    return GSON.fromJson(response.body, Array<ModrinthVersion>::class.java).toList()
}
