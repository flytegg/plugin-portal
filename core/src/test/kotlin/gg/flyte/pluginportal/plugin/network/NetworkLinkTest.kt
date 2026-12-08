package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.Test
import kotlin.test.*

class NetworkLinkTest {
    private var now = 1_000_000L
    private val calls = mutableListOf<Pair<String, JsonObject>>()
    private val scheduled = ArrayDeque<Pair<Long, () -> Unit>>()
    private val responses = ArrayDeque<() -> JsonObject>()
    private val outcomes = mutableListOf<NetworkLink.Outcome>()
    private val warnings = mutableListOf<String>()
    private val secret = "s".repeat(43)

    private fun json(value: String) = JsonParser.parseString(value).asJsonObject
    private fun created(url: String = "https://pluginportal.link/link?code=KX7P-42MD", code: String = "KX7P-42MD") = json(
        """{"userCode":"$code","verificationUrl":"$url","pollSecret":"$secret","expiresAt":${now + 600_000},"interval":5}""")
    private fun link(development: Boolean = false) = NetworkLink(
        { route, body -> calls += route to body; responses.removeFirst()() },
        { delay, task -> scheduled += delay to task },
        development,
        { warnings += it },
    ) { now }
    private fun runNext(): Long {
        val (delay, task) = scheduled.removeFirst()
        now += delay
        task()
        return delay
    }
    private fun start(link: NetworkLink) = link.start(JsonObject().apply { addProperty("name", "lobby") }) { outcomes += it }

    @Test fun `start returns the waiting request and polls until approval`() {
        val link = link()
        responses += { created() }
        val pending = start(link)
        assertEquals("KX7P-42MD", pending.userCode)
        assertSame(pending, start(link), "a second link reprints the same code")
        assertEquals(listOf("link"), calls.map { it.first })

        responses += { json("""{"status":"pending","interval":5}""") }
        assertEquals(5000, runNext())
        assertEquals(secret, calls.last().second.get("pollSecret").asString)
        assertTrue(outcomes.isEmpty())

        responses += { json("""{"status":"approved","nodeId":"n","credential":"c"}""") }
        runNext()
        assertEquals("n", (outcomes.single() as NetworkLink.Outcome.Approved).identity.get("nodeId").asString)
        assertNull(link.current)
        assertTrue(scheduled.isEmpty(), "polling stops after the outcome")
    }

    @Test fun `slow down, rate limits and network failures stretch or keep polling`() {
        val link = link()
        responses += { created() }
        start(link)
        responses += { json("""{"status":"slow_down","interval":10}""") }
        runNext()
        responses += { throw NetworkLink.RequestException(429, "limited") }
        assertEquals(10_000, runNext())
        responses += { throw java.io.IOException("offline") }
        assertEquals(15_000, runNext())
        assertEquals(15_000, scheduled.single().first)
        assertTrue(outcomes.isEmpty())
        responses += { throw java.io.IOException("still offline") }
        runNext()
        assertEquals(listOf("Checking the link approval failed (IOException: offline). Plugin Portal keeps checking until the code expires."),
            warnings, "the first failure of a link is logged, the retries are not; a rate limit is not a failure")
        assertFalse(warnings.single().contains(secret))
    }

    @Test fun `denial, lost entitlement and expiry end the request`() {
        val denied = link()
        responses += { created() }
        start(denied)
        responses += { json("""{"status":"denied"}""") }
        runNext()
        assertSame(NetworkLink.Outcome.Denied, outcomes.removeLast())

        val forbidden = link()
        responses += { created() }
        start(forbidden)
        responses += { throw NetworkLink.RequestException(403, "forbidden") }
        runNext()
        assertIs<NetworkLink.Outcome.Failed>(outcomes.removeLast())

        val expired = link()
        responses += { created() }
        start(expired)
        val polls = calls.size
        now += 600_000
        runNext()
        assertSame(NetworkLink.Outcome.Expired, outcomes.removeLast())
        assertEquals(polls, calls.size, "an expired code is not polled")
    }

    @Test fun `cancel stops a scheduled poll`() {
        val link = link()
        responses += { created() }
        start(link)
        assertTrue(link.cancel())
        assertFalse(link.cancel())
        runNext()
        assertEquals(listOf("link"), calls.map { it.first })
        assertTrue(outcomes.isEmpty())
    }

    @Test fun `rejects unsafe link responses`() {
        for (response in listOf(created(url = "http://pluginportal.link/link"), created(url = "https://user@evil.example/link"),
            created(code = "KX7P-42M0"), json("""{"userCode":"KX7P-42MD"}"""))) {
            responses += { response }
            assertFails { start(link()) }
        }
        responses += { created(url = "http://localhost:3000/link?code=KX7P-42MD") }
        assertEquals("http://localhost:3000/link?code=KX7P-42MD", start(link(development = true)).verificationUrl)
    }
}
