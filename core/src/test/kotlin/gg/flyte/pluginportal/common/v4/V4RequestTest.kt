package gg.flyte.pluginportal.common.v4

import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the plugin sends to /v4: the real server, the user's options as the API names them, and nothing it decided itself. */
class V4RequestTest {
    private val paper = V4Server("paper", "1.21.4", 21)

    private fun params(url: String): Map<String, String> = URI(url).rawQuery.split('&').associate {
        it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }

    @Test
    fun `resolve sends the server, Minecraft and Java version, and the user's options under the API's names`() {
        val url = resolveUrl("https://api.example/some/path?x=1", ResolveQuery(
            ref = "spigot:28140", channel = "alpha", version = "5.4.1 beta", from = MarketplacePlatform.SPIGOTMC, current = "5.4.0",
            prefer = MarketplacePlatform.SPIGOTMC,
        ), paper, exclude = listOf(MarketplacePlatform.POLYMART, MarketplacePlatform.HANGAR))

        assertTrue(url.startsWith("https://api.example/v4/resolve?"), url)
        assertEquals(mapOf(
            "ref" to "spigot:28140", "server" to "paper", "mc" to "1.21.4", "java" to "21",
            "channel" to "beta", "version" to "5.4.1 beta", "from" to "spigot", "current" to "5.4.0",
            "prefer" to "spigot", "exclude" to "hangar,polymart",
        ), params(url))
        assertFalse("+" in url, "spaces must be %20, not +: $url")
    }

    @Test
    fun `an install without options sends only the ref and the server, and a proxy sends no Minecraft version`() {
        val url = resolveUrl("http://localhost:3001", ResolveQuery("prj_DzpiPpG2St7w", channel = "release"), V4Server("velocity", null, 17))
        assertEquals(mapOf("ref" to "prj_DzpiPpG2St7w", "server" to "velocity", "java" to "17", "channel" to "stable"), params(url))
    }

    @Test
    fun `skipping the Minecraft check leaves mc out, and skipping the server type declares the widest Bukkit server`() {
        // Tests run without a server, which reads as Bukkit.
        assertEquals("bukkit", V4Server.current().type)
        assertEquals("purpur", V4Server.current(ignoreServerType = true).type)
        assertNull(V4Server.current(ignoreMinecraftVersion = true).mc)
        assertEquals(Runtime.version().feature(), V4Server.current().java)
    }

    @Test
    fun `updates sends every installed plugin by ref, with its hashes, version, channel and tracked marketplace`() {
        val legacy = LocalPlugin("legacy:spigotmc:28140", "28140", "LuckPerms", "5.4.100", MarketplacePlatform.SPIGOTMC,
            "a".repeat(64), "b".repeat(128), 0, preferredChannel = "alpha")
        val current = legacy.copy(platformId = "Vebnzrzj", platform = MarketplacePlatform.MODRINTH, projectId = "prj_DzpiPpG2St7w", preferredChannel = null,
            sha256 = "not-a-hash", sha512 = "")

        val body = JsonParser.parseString(updatesBody(paper, listOf(legacy.toInstalled(), current.toInstalled()),
            exclude = listOf(MarketplacePlatform.SPIGOTMC))).asJsonObject

        assertEquals(listOf("spigot"), body.getAsJsonArray("exclude").map { it.asString })
        assertEquals("paper", body.get("server").asString)
        assertEquals("1.21.4", body.get("mc").asString)
        assertEquals(21, body.get("java").asInt)
        val (first, second) = body.getAsJsonArray("plugins").map { it.asJsonObject }
        assertEquals("spigot:28140", first.get("ref").asString)
        assertEquals("a".repeat(64), first.get("sha256").asString)
        assertEquals("b".repeat(128), first.get("sha512").asString)
        assertEquals("5.4.100", first.get("version").asString)
        assertEquals("beta", first.get("channel").asString)
        assertEquals("spigot", first.get("prefer").asString)
        assertEquals("prj_DzpiPpG2St7w", second.get("ref").asString)
        // A malformed stored hash would fail the API's validation for the whole request.
        assertFalse(second.has("sha256") || second.has("sha512"), second.toString())
        assertFalse(second.has("channel"), "no saved channel means the request's")
        assertEquals("modrinth", second.get("prefer").asString)
    }

    @Test
    fun `the versions list asks for this server and leaves out turned-off marketplaces`() {
        val url = versionsUrl("http://localhost:3001", "prj_1", paper, "release", listOf(MarketplacePlatform.SPIGOTMC), 500)
        assertTrue(url.startsWith("http://localhost:3001/v4/projects/prj_1/versions?"), url)
        assertEquals(mapOf("server" to "paper", "mc" to "1.21.4", "java" to "21", "channel" to "stable", "exclude" to "spigot", "limit" to "100"), params(url))
    }

    @Test
    fun `nothing turned off sends no exclude`() {
        assertFalse("exclude" in resolveUrl("http://localhost:3001", ResolveQuery("prj_1"), paper))
        assertFalse(JsonParser.parseString(updatesBody(paper, emptyList())).asJsonObject.has("exclude"))
    }

    @Test
    fun `a proxy's updates body has no Minecraft version`() {
        val body = JsonParser.parseString(updatesBody(V4Server("velocity", null, 21), emptyList())).asJsonObject
        assertFalse(body.has("mc"))
    }

    @Test
    fun `project refs stay one path segment`() {
        assertEquals("/v4/projects/modrinth:Vebnzrzj", projectPath("modrinth:Vebnzrzj"))
        assertEquals("/v4/projects/github:owner%2Frepo", projectPath("github:owner/repo"))
        assertEquals("http://localhost:3001/v4/projects/github:owner%2Frepo", v4Url("http://localhost:3001/ignored", projectPath("github:owner/repo")))
    }

    @Test
    fun `the user agent names the plugin version and the server`() {
        assertEquals("PluginPortal/4.0.0 (paper 1.21.4)", userAgent("4.0.0", paper))
        assertEquals("PluginPortal/4.0.0 (velocity)", userAgent("4.0.0", V4Server("velocity", null, 21)))
    }

    @Test
    fun `a problem answer keeps the API's sentence, and other failures say what happened`() {
        val notFound = answerOf(404, """{"code":"project_not_found","detail":"No plugin matches nope:zzz.","status":404}""", V4Project::class.java)
        assertEquals(V4Answer.Problem(404, "project_not_found", "No plugin matches nope:zzz."), notFound)

        val down = answerOf(503, "<html>", V4Project::class.java)
        assertIs<V4Answer.Failed>(down)
        assertTrue("may be down" in down.reason, down.reason)

        assertIs<V4Answer.Failed>(answerOf(200, "not json", V4Project::class.java))
    }

    @Test
    fun `a failure's log text has the status, request ID and cause, and chat keeps its sentence`() {
        val notFound = answerOf(404, """{"code":"project_not_found","detail":"No plugin matches nope:zzz.","requestId":"req_body"}""",
            V4Project::class.java, requestId = "req_header")
        assertEquals("No plugin matches nope:zzz. [HTTP 404, project_not_found, request req_body]", notFound.logText())

        val down = answerOf(500, """{"code":"internal_error","detail":"Something went wrong."}""", V4Project::class.java, requestId = "req_1")
        assertEquals("Plugin Portal could not reach the catalog: the Plugin Portal API may be down (HTTP 500).", down.failureMessage())
        assertEquals("Plugin Portal could not reach the catalog: the Plugin Portal API may be down (HTTP 500). " +
            "[request req_1, internal_error: Something went wrong.]", down.logText())

        val garbled = answerOf(200, "not json", V4Project::class.java, requestId = "req_2")
        assertTrue(garbled.logText().startsWith("Plugin Portal could not reach the catalog: the API returned an unexpected response. [HTTP 200, request req_2, "), garbled.logText())
    }

    @Test
    fun `an updates answer reads field for field`() {
        val body = """{"plugins":[{"project":{"id":"prj_1","name":"LuckPerms"},"current":"4.0.0","update":{"id":"ver_1","version":"5.5.71",
            "channel":"stable","publishedAt":null,"mc":"listed","sources":[],"download":null},"sameMajor":false,"renumbered":false,
            "reason":"newest stable build for paper"},{"project":null,"current":"1","update":null,"sameMajor":false,"renumbered":false,"reason":"not recognised"}]}"""
        val answer = assertIs<V4Answer.Ok<V4Updates>>(answerOf(200, body, V4Updates::class.java)).value

        val (luckPerms, unknown) = answer.plugins
        assertEquals("5.5.71", luckPerms.update?.version)
        assertFalse(luckPerms.sameMajor)
        assertNull(luckPerms.update?.download)
        assertNull(unknown.project)
        assertEquals("not recognised", unknown.reason)
    }
}
