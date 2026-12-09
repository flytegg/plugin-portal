package gg.flyte.pluginportal.common.util

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** Shared JDK HTTP and WebSocket transport for every Plugin Portal network call. */
object PortalHttp {
    val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(20)

    /** Matches the former OkHttp defaults: 10 second connect timeout, redirects followed. */
    val client: HttpClient = newClient()

    fun newClient(connectTimeout: Duration = Duration.ofSeconds(10), followRedirects: Boolean = true): HttpClient =
        HttpClient.newBuilder()
            // HTTP/1.1 avoids the JDK's h2c upgrade attempt on plain-http development servers.
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(connectTimeout)
            .followRedirects(if (followRedirects) HttpClient.Redirect.ALWAYS else HttpClient.Redirect.NEVER)
            .build()

    class Response(val code: Int, val body: String, val uri: URI, val headers: HttpHeaders) {
        val isSuccessful get() = code in 200..299
        fun header(name: String): String? = headers.firstValue(name).orElse(null)
    }

    class ResponseTooLargeException : IOException("Response too large")

    /**
     * Every request names Plugin Portal, its version and the server ("PluginPortal/4.0.0 (paper 26.3)"), so the
     * API can tell 4.0 installs apart from older plugins; the JDK default ("Java-http-client") says nothing.
     * Callers that need another agent replace it with setHeader.
     */
    @Volatile var userAgent: () -> String = { gg.flyte.pluginportal.common.v4.defaultUserAgent }

    /** [timeout] bounds the whole exchange, including the response body. */
    fun request(url: String, timeout: Duration = DEFAULT_TIMEOUT): HttpRequest.Builder =
        HttpRequest.newBuilder(URI(url)).timeout(timeout).setHeader("User-Agent", runCatching { userAgent() }.getOrDefault("PluginPortal"))

    fun HttpRequest.Builder.postJson(json: String): HttpRequest.Builder =
        header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json))

    fun send(request: HttpRequest, client: HttpClient = this.client, maxBodyBytes: Long = Long.MAX_VALUE): Response {
        val timeout = request.timeout().orElse(DEFAULT_TIMEOUT)
        val future = client.sendAsync(request) { LimitedBody(maxBodyBytes) }
        val response = try {
            future.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            throw HttpTimeoutException("Request timed out")
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
        return Response(response.statusCode(), response.body(), response.uri(), response.headers())
    }

    private class LimitedBody(private val limit: Long) : HttpResponse.BodySubscriber<String> {
        private val result = CompletableFuture<String>()
        private val buffer = ByteArrayOutputStream()
        private lateinit var subscription: Flow.Subscription

        override fun getBody(): CompletionStage<String> = result
        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
            subscription.request(Long.MAX_VALUE)
        }
        override fun onNext(items: List<ByteBuffer>) {
            if (result.isDone) return
            for (item in items) {
                if (buffer.size().toLong() + item.remaining() > limit) {
                    subscription.cancel()
                    result.completeExceptionally(ResponseTooLargeException())
                    return
                }
                val bytes = ByteArray(item.remaining())
                item.get(bytes)
                buffer.write(bytes)
            }
        }
        override fun onError(throwable: Throwable) { result.completeExceptionally(throwable) }
        override fun onComplete() { result.complete(buffer.toString(Charsets.UTF_8)) }
    }

    interface TextListener {
        fun onOpen(socket: TextSocket) {}
        fun onMessage(socket: TextSocket, text: String)
        fun onPong(socket: TextSocket) {}
        /** Called once when the peer closes the socket or the closing handshake finishes. */
        fun onClosed(socket: TextSocket, code: Int, reason: String) {}
        /** Called once when the handshake or connection fails. */
        fun onFailure(socket: TextSocket, error: Throwable) {}
    }

    /** Opens asynchronously. Sends queue in order and are delivered once the socket opens. */
    fun openWebSocket(url: String, headers: Map<String, String>, listener: TextListener, client: HttpClient = this.client): TextSocket =
        TextSocket(listener).also { it.connect(client, URI(url), headers) }

    class TextSocket internal constructor(private val listener: TextListener) {
        @Volatile private var webSocket: WebSocket? = null
        private var opening: CompletableFuture<WebSocket> = CompletableFuture()
        private var tail: CompletableFuture<*> = CompletableFuture.completedFuture(null)
        private val finished = AtomicBoolean(false)
        private var closeQueued = false
        @Volatile var isOpen = false
            private set

        internal fun connect(client: HttpClient, uri: URI, headers: Map<String, String>) {
            val builder = client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
            headers.forEach { (name, value) -> builder.header(name, value) }
            val future = builder.buildAsync(uri, Adapter())
            synchronized(this) { opening = future }
            future.whenComplete { socket, error -> if (error != null) fail(error.cause ?: error) else webSocket = socket }
        }

        fun send(text: String): Boolean = enqueue(false) { it.sendText(text, true) }

        fun sendPing(): Boolean = enqueue(false) { it.sendPing(ByteBuffer.allocate(0)) }

        /** Sends a close frame after queued messages; aborts if the peer does not answer within 60 seconds. */
        fun close(code: Int, reason: String): Boolean {
            val queued = enqueue(true) { it.sendClose(code, reason) }
            if (queued) CompletableFuture.delayedExecutor(60, TimeUnit.SECONDS).execute {
                if (!finished.get()) abort(IOException("WebSocket close timed out"))
            }
            return queued
        }

        /** Drops the connection and reports [error] to the listener. */
        fun abort(error: Throwable) {
            webSocket?.abort()
            fail(error)
        }

        // The JDK rejects a send while another is pending, so sends run one after another.
        private fun enqueue(closing: Boolean, action: (WebSocket) -> CompletableFuture<WebSocket>): Boolean = synchronized(this) {
            if (closeQueued || finished.get()) return false
            closeQueued = closing
            val socket = opening.handle { value, _ -> value }
            tail = tail.handle { _, _ -> null }.thenCompose { socket }.thenCompose { value ->
                if (value == null || value.isOutputClosed) CompletableFuture.completedFuture(null) else action(value)
            }
            true
        }

        private fun fail(error: Throwable) {
            isOpen = false
            if (finished.compareAndSet(false, true)) listener.onFailure(this, error)
        }

        private inner class Adapter : WebSocket.Listener {
            private val partial = StringBuilder()

            override fun onOpen(webSocket: WebSocket) {
                this@TextSocket.webSocket = webSocket
                isOpen = true
                listener.onOpen(this@TextSocket)
                webSocket.request(1)
            }

            override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                partial.append(data)
                if (last) {
                    val text = partial.toString()
                    partial.setLength(0)
                    listener.onMessage(this@TextSocket, text)
                }
                webSocket.request(1)
                return null
            }

            override fun onPong(webSocket: WebSocket, message: ByteBuffer): CompletionStage<*>? {
                listener.onPong(this@TextSocket)
                webSocket.request(1)
                return null
            }

            override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
                isOpen = false
                if (finished.compareAndSet(false, true)) listener.onClosed(this@TextSocket, statusCode, reason)
                return null
            }

            override fun onError(webSocket: WebSocket, error: Throwable) = fail(error)
        }
    }
}
