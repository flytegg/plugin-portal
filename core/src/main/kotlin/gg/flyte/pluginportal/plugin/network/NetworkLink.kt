package gg.flyte.pluginportal.plugin.network

import com.google.gson.JsonObject
import gg.flyte.pluginportal.common.logging.logText
import java.net.URI

/**
 * One pending console link. The poll secret stays in memory and is sent only to the API;
 * the owner approves the short user code on the website, and the next poll returns the node credential.
 */
internal class NetworkLink(
    private val request: (String, JsonObject) -> JsonObject,
    /** Runs the task after the delay in milliseconds, off the server thread. */
    private val schedule: (Long, () -> Unit) -> Unit,
    private val development: Boolean = System.getProperty("pluginportal.dev", "false").toBoolean(),
    private val warn: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    class Pending internal constructor(val userCode: String, val verificationUrl: String, val expiresAt: Long,
                                       internal val pollSecret: String, internal var intervalSeconds: Long)

    sealed interface Outcome {
        class Approved(val identity: JsonObject) : Outcome
        data object Denied : Outcome
        data object Expired : Outcome
        class Failed(val message: String) : Outcome
    }

    /** HTTP status of a failed request, so polling can tell a lost entitlement from a network blip. */
    class RequestException(val status: Int, message: String) : IllegalStateException(message)

    private var pending: Pending? = null
    private var onOutcome: ((Outcome) -> Unit)? = null
    private var generation = 0L
    /** Polls retry through blips; the first unexpected failure of each link is logged. */
    private var pollFailureLogged = false

    @get:Synchronized val current: Pending? get() = pending?.takeIf { it.expiresAt > clock() }

    /** Returns the request already waiting, or asks the API for a new one and starts polling it. */
    @Synchronized fun start(body: JsonObject, outcome: (Outcome) -> Unit): Pending {
        current?.let { return it }
        val created = parse(request("link", body))
        pending = created
        pollFailureLogged = false
        onOutcome = outcome
        val id = ++generation
        schedule(created.intervalSeconds * 1000) { poll(id) }
        return created
    }

    @Synchronized fun cancel(): Boolean {
        val waiting = current != null
        pending = null
        onOutcome = null
        generation++
        return waiting
    }

    private fun poll(id: Long) {
        val link = synchronized(this) { pending.takeIf { generation == id } } ?: return
        if (link.expiresAt <= clock()) return finish(id, Outcome.Expired)
        val response = try {
            request("link/poll", NetworkClient.jsonObject("pollSecret" to link.pollSecret))
        } catch (failure: RequestException) {
            when (failure.status) {
                403 -> return finish(id, Outcome.Failed("The approving account has no active hosted-network purchase"))
                400 -> return finish(id, Outcome.Failed("The network service rejected the link request"))
                429 -> link.intervalSeconds = minOf(60, link.intervalSeconds + 5)
                else -> pollFailed("HTTP ${failure.status}: ${failure.message}")
            }
            null
        } catch (failure: Exception) { null.also { pollFailed(failure.logText()) } } // Network blip: try again until the code expires.
        if (response != null) when (response.get("status")?.takeIf { it.isJsonPrimitive }?.asString) {
            "approved" -> return finish(id, Outcome.Approved(response))
            "denied" -> return finish(id, Outcome.Denied)
            "expired" -> return finish(id, Outcome.Expired)
            else -> response.get("interval")?.takeIf { it.isJsonPrimitive }?.asLong?.takeIf { it in 1..60 }?.let { link.intervalSeconds = it }
        }
        synchronized(this) { if (generation == id) schedule(link.intervalSeconds * 1000) { poll(id) } }
    }

    private fun pollFailed(cause: String) {
        if (pollFailureLogged) return
        pollFailureLogged = true
        warn("Checking the link approval failed ($cause). Plugin Portal keeps checking until the code expires.")
    }

    private fun finish(id: Long, outcome: Outcome) {
        val listener = synchronized(this) {
            if (generation != id) return
            pending = null
            generation++
            onOutcome.also { onOutcome = null }
        }
        listener?.invoke(outcome)
    }

    private fun parse(value: JsonObject): Pending {
        val code = value.get("userCode").asString
        require(Regex("^[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$").matches(code)) { "Invalid link code" }
        val secret = value.get("pollSecret").asString
        require(Regex("^[A-Za-z0-9_-]{43}$").matches(secret)) { "Invalid link response" }
        val url = value.get("verificationUrl").asString
        require(isSafeUrl(url)) { "Invalid link address" }
        val expiresAt = value.get("expiresAt").asLong
        require(expiresAt > clock() && expiresAt <= clock() + 11 * 60_000) { "Invalid link expiry" }
        val interval = value.get("interval").asLong.also { require(it in 1..60) { "Invalid link interval" } }
        return Pending(code, url, expiresAt, secret, interval)
    }

    private fun isSafeUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return url.length <= 300 && url.none(Char::isISOControl) && uri.userInfo == null && uri.host != null &&
            (uri.scheme == "https" || (development && uri.scheme == "http"))
    }
}
