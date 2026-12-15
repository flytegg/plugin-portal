package gg.flyte.pluginportal.common.v4

import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.logging.logText
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.GSON_COMPACT
import gg.flyte.pluginportal.common.util.HttpInfo
import gg.flyte.pluginportal.common.util.PortalHttp
import gg.flyte.pluginportal.common.util.PortalHttp.postJson
import gg.flyte.pluginportal.common.util.currentMinecraftVersion
import gg.flyte.pluginportal.common.util.currentServerTypePreference
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.types.enums.ServerPlatform
import java.net.URI
import java.net.URLEncoder

// Answers from /v4, field for field. The API decides; the plugin reads these and acts on them.

data class V4Listing(
    val marketplace: String,
    val id: String,
    val name: String?,
    val author: String?,
    val url: String?,
    val downloads: Long,
    /** "downloadable", "external" (author's site only) or "premium" (paid). */
    val status: String,
    val summary: String? = null,
    val icon: String? = null,
    /** Modrinth followers. */
    val followers: Long? = null,
    /** Hangar stars. */
    val stars: Long? = null,
    /** SpigotMC rating. */
    val rating: V4Rating? = null,
    /** Polymart reviews. */
    val reviews: V4Reviews? = null,
    /** Set when the listing is paid. */
    val price: V4Price? = null,
    val updatedAt: String? = null,
)

data class V4Rating(val count: Long, val average: Double)
data class V4Reviews(val count: Long, val stars: Double)
data class V4Price(val amount: Double, val currency: String)

data class V4Project(
    val id: String,
    val name: String,
    val summary: String?,
    val author: String?,
    val icon: String?,
    val downloads: Long,
    val servers: List<String>?,
    val latestVersionAt: String? = null,
    val listings: List<V4Listing>?,
)

/** A cursor list: `{ object: "list", url, data, hasMore, nextCursor }`. Pass [nextCursor] as `startingAfter`. */
data class V4ProjectList(val data: List<V4Project>, val hasMore: Boolean, val nextCursor: String?)
data class V4VersionList(val data: List<V4ListedVersion>, val hasMore: Boolean, val nextCursor: String?)

data class V4ProjectRef(val id: String, val name: String)

data class V4File(
    val url: String?,
    val fileName: String?,
    val size: Long?,
    val sha1: String?,
    val sha256: String?,
    val sha512: String?,
)

data class V4Source(val marketplace: String, val versionId: String, val status: String, val file: V4File?)

data class V4Pick(
    val id: String,
    val version: String,
    val channel: String,
    val publishedAt: String?,
    /**
     * Whether the build supports the server's Minecraft version: "listed", "likely", "unsupported" (picked only
     * for an exact version) or "unknown" (the build lists none). Null when no Minecraft version was sent.
     */
    val mc: String?,
    val sources: List<V4Source>?,
    /** The file to download. Null when only a manual download exists. */
    val download: V4Source?,
    /** Newest first. Older catalog responses omit the build details. */
    val minecraftVersions: List<String>? = null,
    val servers: List<String>? = null,
    val java: Int? = null,
    val changelogUrl: String? = null,
)

/** [prerelease]: a beta, alpha or prerelease build. On the stable channel the API lists stable builds first. */
data class V4Skip(val id: String, val version: String, val why: String, val override: String?, val prerelease: Boolean = false)

/** With `from`, when nothing there fits: another marketplace's listing that has [version] for this server. */
data class V4Alternative(val marketplace: String, val version: String)

data class V4UpdateInfo(val sameMajor: Boolean, val renumbered: Boolean)

data class V4Resolve(
    val project: V4ProjectRef,
    val pick: V4Pick?,
    val reason: String,
    val skipped: List<V4Skip>?,
    /** Present when `current` was sent: null means no update. */
    val update: V4UpdateInfo?,
    /** The picked JAR's required dependencies (`depend:`), with the catalog project when the API knows it. */
    val dependencies: List<V4Dependency>? = null,
    val alternative: V4Alternative? = null,
)

data class V4Dependency(val name: String, val project: V4ProjectRef?)

/** One entry of `GET /v4/projects/{ref}/versions`, newest first; [skip] says why it doesn't fit this server. */
data class V4ListedVersion(
    val id: String,
    val version: String,
    val channel: String?,
    val publishedAt: String?,
    val marketplaces: List<String>?,
    /** Whether the build supports the server's Minecraft version, as [V4Pick.mc]. [skip] says whether this server gets it. */
    val mc: String?,
    val skip: V4VersionSkip?,
)

data class V4VersionSkip(val why: String, val override: String?)

data class V4InstalledPlugin(
    val ref: String? = null,
    val sha256: String? = null,
    val sha512: String? = null,
    val version: String,
    val pin: String? = null,
    /** This plugin's channel: `stable` or `beta`. */
    val channel: String? = null,
    /** The marketplace the server tracks it on; the API keeps it there when it has the same version. */
    val prefer: String? = null,
)

data class V4PluginUpdate(
    val project: V4ProjectRef?,
    val current: String,
    val update: V4Pick?,
    val sameMajor: Boolean,
    val renumbered: Boolean,
    val reason: String,
)

data class V4Updates(val plugins: List<V4PluginUpdate>)

data class V4IdentifiedVersion(val id: String, val number: String)
/** The listing an identified file belongs to: its marketplace and that marketplace's ID. */
data class V4IdentifiedListing(val marketplace: String, val id: String)
/** [version] is [listing]'s version of the file. */
data class V4Identified(val project: V4ProjectRef?, val listing: V4IdentifiedListing?, val version: V4IdentifiedVersion?)
data class V4IdentifyAnswer(val files: List<V4Identified>)

/** One answer from the API, or why there is none. */
sealed interface V4Answer<out T> {
    data class Ok<T>(val value: T) : V4Answer<T>
    /**
     * The API answered with a problem, such as 404 `project_not_found`; [detail] is its own sentence.
     * [requestId] matches the API's log line for this request.
     */
    data class Problem(val status: Int, val code: String?, val detail: String, val requestId: String? = null) : V4Answer<Nothing>
    /** No usable answer: the API is unreachable or returned something unexpected. [cause] is for logs, not chat. */
    data class Failed(val reason: String, val status: Int? = null, val requestId: String? = null, val cause: String? = null) : V4Answer<Nothing>

    fun orNull(): T? = (this as? Ok<T>)?.value

    /** The same answer with its value changed; a problem or a failure stays what it is. */
    fun <R> map(transform: (T) -> R): V4Answer<R> = when (this) {
        is Ok -> Ok(transform(value))
        is Problem -> this
        is Failed -> this
    }
}

/** What the plugin tells the API about the server: the real type, Minecraft version and Java major version. */
data class V4Server(val type: String, val mc: String?, val java: Int) {
    companion object {
        /**
         * This server. With [ignoreServerType], a Bukkit-family server says `purpur`, whose builds the API lets
         * every Bukkit-family server use; the API has no other override for server type yet.
         */
        fun current(ignoreServerType: Boolean = false, ignoreMinecraftVersion: Boolean = false): V4Server {
            val type = currentServerTypePreference().first()
            val declared = if (ignoreServerType && type.platform in BUKKIT_FAMILY) ServerType.PURPUR else type
            return V4Server(
                type = declared.name.lowercase(),
                mc = if (ignoreMinecraftVersion) null else currentMinecraftVersion(),
                java = Runtime.version().feature(),
            )
        }

        private val BUKKIT_FAMILY = setOf(ServerPlatform.BUKKIT, ServerPlatform.PAPER, ServerPlatform.FOLIA)
    }
}

/** The marketplace's name in v4 refs and answers. */
val MarketplacePlatform.v4Name: String get() = if (this == MarketplacePlatform.SPIGOTMC) "spigot" else name.lowercase()

fun marketplaceOf(v4Name: String): MarketplacePlatform? =
    if (v4Name.equals("spigot", true)) MarketplacePlatform.SPIGOTMC else MarketplacePlatform.of(v4Name)

/** `GET /v4/resolve` inputs other than the server. */
data class ResolveQuery(
    val ref: String,
    val channel: String? = null,
    val version: String? = null,
    val from: MarketplacePlatform? = null,
    /** The running version; the answer is then an update or nothing. */
    val current: String? = null,
    /** The marketplace the server tracks this plugin on. */
    val prefer: MarketplacePlatform? = null,
)

/** The API accepts `stable` or `beta`; every prerelease channel the plugin has known means `beta`. */
internal fun v4Channel(channel: String?): String? = when (channel?.trim()?.lowercase()) {
    null, "" -> null
    "release", "stable" -> "stable"
    else -> "beta"
}

internal fun query(params: List<Pair<String, String?>>): String = params
    .filter { it.second != null }
    .joinToString("&") { (key, value) -> "${encode(key)}=${encode(value!!)}" }

private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

/** Keeps only the scheme, host and port of [baseUrl]; [path] is already encoded. */
internal fun v4Url(baseUrl: String, path: String, params: List<Pair<String, String?>> = emptyList()): String {
    val base = URI(baseUrl)
    val url = URI(base.scheme, null, base.host, base.port, null, null, null).toASCIIString() + path
    val q = query(params)
    return if (q.isEmpty()) url else "$url?$q"
}

/** One path segment; `:` stays readable, as in `/v4/projects/modrinth:Vebnzrzj`. */
internal fun projectPath(ref: String): String = "/v4/projects/" + encode(ref).replace("%3A", ":")

/** Marketplaces turned off in config.yml, as the API's `exclude` list. */
internal fun excludeParam(exclude: Collection<MarketplacePlatform>): String? =
    exclude.map { it.v4Name }.distinct().sorted().joinToString(",").ifEmpty { null }

internal fun resolveUrl(baseUrl: String, query: ResolveQuery, server: V4Server, exclude: Collection<MarketplacePlatform> = emptyList()): String = v4Url(baseUrl, "/v4/resolve", listOf(
    "ref" to query.ref,
    "server" to server.type,
    "mc" to server.mc,
    "java" to server.java.toString(),
    "channel" to v4Channel(query.channel),
    "version" to query.version,
    "from" to query.from?.v4Name,
    "current" to query.current,
    "prefer" to query.prefer?.v4Name,
    "exclude" to excludeParam(exclude),
))

internal fun versionsUrl(baseUrl: String, ref: String, server: V4Server, channel: String?, exclude: Collection<MarketplacePlatform>, limit: Int): String =
    v4Url(baseUrl, projectPath(ref) + "/versions", listOf(
        "server" to server.type,
        "mc" to server.mc,
        "java" to server.java.toString(),
        "channel" to v4Channel(channel),
        "exclude" to excludeParam(exclude),
        "limit" to limit.coerceIn(1, 100).toString(),
    ))

internal fun searchUrl(baseUrl: String, q: String, server: V4Server?, limit: Int, marketplace: MarketplacePlatform? = null): String = v4Url(baseUrl, "/v4/search", listOf(
    "q" to q,
    "server" to server?.type,
    "marketplace" to marketplace?.v4Name,
    "limit" to limit.coerceIn(1, 50).toString(),
))

internal fun updatesBody(server: V4Server, plugins: List<V4InstalledPlugin>, exclude: Collection<MarketplacePlatform> = emptyList()): String = GSON_COMPACT.toJson(mapOf(
    "server" to server.type,
    "mc" to server.mc,
    "java" to server.java,
    "exclude" to exclude.map { it.v4Name }.distinct().sorted().ifEmpty { null },
    "plugins" to plugins,
).filterValues { it != null })

internal fun identifyBody(files: List<Map<String, String>>, exclude: Collection<MarketplacePlatform> = emptyList()): String = GSON_COMPACT.toJson(mapOf(
    "files" to files,
    "exclude" to exclude.map { it.v4Name }.distinct().sorted().ifEmpty { null },
).filterValues { it != null })

internal fun userAgent(pluginVersion: String, server: V4Server): String =
    "PluginPortal/$pluginVersion (${server.type}${server.mc?.let { " $it" } ?: ""})"

/** The agent every Plugin Portal request sends by default, worked out once on the first request. */
internal val defaultUserAgent: String by lazy {
    userAgent(runCatching { PluginPortalBase.plugin.description.version }.getOrDefault("dev"), V4Server.current())
}

/** The plugin's only catalog client: search, project info, resolve, updates and identify, all under /v4. */
object V4Api {
    /** The API's limit on plugins per updates request. */
    const val MAX_UPDATES = 250

    /** Replaced in tests; production reads the configured API URL. */
    internal var baseUrl: () -> String = HttpInfo::getApiBaseUrl

    /** The marketplaces DownloadPlatforms.Disabled turns off; every resolve and updates call excludes them. */
    internal var excluded: () -> List<MarketplacePlatform> = {
        runCatching { Config.getDisabledDownloadPlatforms().toList() }.getOrDefault(emptyList())
    }

    private val pluginVersion: String
        get() = runCatching { PluginPortalBase.plugin.description.version }.getOrDefault("dev")

    /** [marketplace] keeps projects listed there. */
    fun search(q: String, server: V4Server? = V4Server.current(), limit: Int = 50, marketplace: MarketplacePlatform? = null): V4Answer<V4ProjectList> =
        get(searchUrl(baseUrl(), q, server, limit, marketplace), server ?: V4Server.current())

    /** [ref]: `prj_…`, `marketplace:id`, an old 24-character ID or a slug. */
    fun project(ref: String): V4Answer<V4Project> =
        get(v4Url(baseUrl(), projectPath(ref)), V4Server.current())

    fun resolve(query: ResolveQuery, server: V4Server = V4Server.current()): V4Answer<V4Resolve> =
        get(resolveUrl(baseUrl(), query, server, excluded()), server)

    /** `GET /v4/projects/{ref}/versions`: the first page, newest first, each with why it doesn't fit this server. */
    fun versions(ref: String, channel: String? = null, server: V4Server = V4Server.current(), limit: Int = 100): V4Answer<V4VersionList> =
        get(versionsUrl(baseUrl(), ref, server, channel, excluded(), limit), server)

    /** One request for every installed plugin, split only past the API's limit of [MAX_UPDATES]. */
    fun updates(plugins: List<V4InstalledPlugin>, server: V4Server = V4Server.current()): V4Answer<V4Updates> {
        val answers = mutableListOf<V4PluginUpdate>()
        for (chunk in plugins.chunked(MAX_UPDATES)) {
            when (val answer = post<V4Updates>(v4Url(baseUrl(), "/v4/updates"), updatesBody(server, chunk, excluded()), server)) {
                is V4Answer.Ok -> answers += answer.value.plugins
                is V4Answer.Problem -> return answer
                is V4Answer.Failed -> return answer
            }
        }
        return V4Answer.Ok(V4Updates(answers))
    }

    /** The API's limit on files per identify request. */
    const val MAX_IDENTIFY = 500

    /**
     * One request per [MAX_IDENTIFY] files; answers come back in the same order. A file on several listings is
     * matched to one on a marketplace DownloadPlatforms.Disabled allows.
     */
    fun identify(files: List<Map<String, String>>): V4Answer<V4IdentifyAnswer> {
        val answers = mutableListOf<V4Identified>()
        for (chunk in files.chunked(MAX_IDENTIFY)) {
            when (val answer = post<V4IdentifyAnswer>(v4Url(baseUrl(), "/v4/identify"), identifyBody(chunk, excluded()), V4Server.current())) {
                is V4Answer.Ok -> answers += answer.value.files
                is V4Answer.Problem -> return answer
                is V4Answer.Failed -> return answer
            }
        }
        return V4Answer.Ok(V4IdentifyAnswer(answers))
    }

    private inline fun <reified T> get(url: String, server: V4Server): V4Answer<T> = send(url, null, server, T::class.java)
    private inline fun <reified T> post(url: String, body: String, server: V4Server): V4Answer<T> = send(url, body, server, T::class.java)

    private fun <T> send(url: String, body: String?, server: V4Server, type: Class<T>): V4Answer<T> {
        val response = try {
            val request = PortalHttp.request(url).setHeader("User-Agent", userAgent(pluginVersion, server)).header("Accept", "application/json")
            body?.let { request.postJson(it) }
            PortalHttp.send(request.build(), maxBodyBytes = 16L * 1024 * 1024)
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            return V4Answer.Failed("could not connect to ${URI(url).host} (${e::class.simpleName})", cause = "${URI(url).path}: ${e.logText()}")
        }
        return answerOf(response.code, response.body, type, response.header("X-Request-Id"))
    }
}

/** Reads an API response: the body on 2xx, the Problem Details sentence otherwise. */
internal fun <T> answerOf(code: Int, body: String, type: Class<T>, requestId: String? = null): V4Answer<T> {
    if (code in 200..299) {
        val parsed = runCatching { GSON_COMPACT.fromJson(body, type) }
        return parsed.getOrNull()?.let { V4Answer.Ok(it) }
            ?: V4Answer.Failed("the API returned an unexpected response", code, requestId,
                parsed.exceptionOrNull()?.logText() ?: "empty body")
    }
    val problem = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
    val detail = problem?.get("detail")?.takeIf { it.isJsonPrimitive }?.asString
    val problemCode = problem?.get("code")?.takeIf { it.isJsonPrimitive }?.asString
    val id = problem?.get("requestId")?.takeIf { it.isJsonPrimitive }?.asString ?: requestId
    if (detail != null && code in 400..499) return V4Answer.Problem(code, problemCode, detail, id)
    return V4Answer.Failed(when (code) {
        429 -> "the API rate limit was reached"
        in 500..599 -> "the Plugin Portal API may be down (HTTP $code)"
        else -> "the API returned HTTP $code"
    }, code, id, problemCode?.let { "$it${detail?.let { d -> ": $d" } ?: ""}" })
}

/** The message for an answer without a value, for chat and logs. */
fun V4Answer<*>.failureMessage(): String = when (this) {
    is V4Answer.Ok -> ""
    is V4Answer.Problem -> detail
    is V4Answer.Failed -> "Plugin Portal could not reach the catalog: $reason."
}

/** [failureMessage] for a lookup the user can run again: no answer says so, where a problem is the API's own sentence. */
fun V4Answer<*>.retryMessage(): String = failureMessage() + if (this is V4Answer.Failed) " Try again." else ""

/** [failureMessage] plus what support needs to find the request: status, problem code, request ID and cause. */
fun V4Answer<*>.logText(): String {
    val details = when (this) {
        is V4Answer.Ok -> return ""
        is V4Answer.Problem -> listOfNotNull("HTTP $status", code, requestId?.let { "request $it" })
        is V4Answer.Failed -> listOfNotNull(status?.let { "HTTP $it" }.takeUnless { "HTTP $status" in reason },
            requestId?.let { "request $it" }, cause)
    }
    return failureMessage() + if (details.isEmpty()) "" else " [${details.joinToString(", ")}]"
}
