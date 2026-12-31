package io.github.qin_guan.hearth.connection

import io.github.qin_guan.hearth.HearthConfig
import io.github.qin_guan.hearth.json.HaJson
import io.github.qin_guan.hearth.json.obj
import io.github.qin_guan.hearth.json.string
import io.github.qin_guan.hearth.protocol.HaAuthenticationException
import io.github.qin_guan.hearth.protocol.HaCommandException
import io.github.qin_guan.hearth.protocol.HaConnectionException
import io.github.qin_guan.hearth.transport.HaTransport
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * [HaTransport] over the Home Assistant WebSocket API: authentication, request/response
 * correlation, subscriptions that are replayed after reconnecting, keep-alive pings and
 * reconnection with exponential backoff.
 *
 * A single reader coroutine receives all messages. It never suspends on consumers.
 */
internal class HaConnection(
    private val config: HearthConfig,
    parentScope: CoroutineScope,
    private val pingInterval: Duration = 30.seconds,
    private val pingTimeout: Duration = 10.seconds,
    private val initialBackoff: Duration = 1.seconds,
    private val eventBufferCapacity: Int = 1024,
) : HaTransport {
    private val log = LoggerFactory.getLogger(HaConnection::class.java)

    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + job)
    private val client = HttpClient(CIO) {
        install(WebSockets)
        applyTls(config)
    }
    private val started = AtomicBoolean()

    /** Completes with the reason once the connection has given up for good. */
    private val fatal = CompletableDeferred<HaAuthenticationException>()

    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()
    private val subscriptions = ConcurrentHashMap.newKeySet<Subscription>()
    private val subscriptionsByWireId = ConcurrentHashMap<Long, Subscription>()

    /** Guards writing, so message ids reach HA in increasing order as it requires. */
    private val writeMutex = Mutex()
    private var nextId = 1L

    /** The authenticated session, if any. */
    @Volatile
    private var session: DefaultClientWebSocketSession? = null

    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private class Subscription(val type: String, val payload: JsonObject, capacity: Int) {
        val events = Channel<JsonObject>(capacity)
        var wireId: Long? = null
        var session: DefaultClientWebSocketSession? = null
    }

    override suspend fun connect() {
        if (started.compareAndSet(false, true)) scope.launch { runLoop() }
        val failure = coroutineScope {
            val up = async { connected.first { it } }
            select {
                up.onAwait { null }
                fatal.onAwait { it }
            }.also { up.cancel() }
        }
        if (failure != null) throw failure
    }

    override suspend fun awaitFailure(): Nothing = throw fatal.await()

    override suspend fun close() {
        job.cancelAndJoin()
        subscriptions.forEach { it.events.close() }
        client.close()
    }

    override suspend fun command(type: String, payload: JsonObject): JsonElement {
        val request = writeMutex.withLock {
            transmit(session ?: throw HaConnectionException("Not connected"), type, payload)
        }
        return awaitResult(request, type)
    }

    override fun subscribe(type: String, payload: JsonObject): Flow<JsonObject> = flow {
        val subscription = Subscription(type, payload, eventBufferCapacity)
        subscriptions += subscription
        try {
            if (fatal.isCompleted) throw fatal.await()
            session?.let { current ->
                try {
                    wire(subscription, current)
                } catch (e: HaConnectionException) {
                    log.debug("Connection lost while subscribing; will retry on reconnect", e)
                }
            }
            for (event in subscription.events) emit(event)
        } finally {
            withContext(NonCancellable) { release(subscription) }
        }
    }

    private suspend fun runLoop() {
        var backoff = initialBackoff
        while (true) {
            try {
                runSession(onConnected = { backoff = initialBackoff })
                log.info("Connection closed by server")
            } catch (e: HaAuthenticationException) {
                log.error("Home Assistant rejected the access token; not retrying: {}", e.message)
                subscriptions.forEach { it.events.close(e) }
                fatal.complete(e)
                return
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                log.warn("Connection to {} failed: {}", config.url, e.message)
            } finally {
                _connected.value = false
                session = null
                failPending()
            }
            log.info("Reconnecting in {}...", backoff)
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF)
        }
    }

    /** Runs one WebSocket session until it ends. */
    private suspend fun runSession(onConnected: () -> Unit) {
        client.webSocket(config.websocketUrl) {
            withTimeoutOrNull(HANDSHAKE_TIMEOUT) { authenticate() }
                ?: throw HaConnectionException("Authentication handshake timed out")
            val webSocket = this
            // Wire ids belong to one session; forget the old ones before anyone can add new ones.
            subscriptionsByWireId.clear()
            session = webSocket
            coroutineScope {
                // The reader must be running before anything awaits a response.
                val reader = launch { webSocket.readLoop() }
                launch { keepAlive(reader) }
                launch {
                    subscriptions.forEach { wire(it, webSocket) }
                    _connected.value = true
                    onConnected()
                    log.info("Connected to Home Assistant at {}", config.url)
                }
                reader.join()
                coroutineContext.cancelChildren()
            }
        }
    }

    private suspend fun DefaultClientWebSocketSession.authenticate() {
        for (frame in incoming) {
            val message = (frame as? Frame.Text)?.toJson() ?: continue
            when (message.string("type")) {
                "auth_required" -> send(
                    Frame.Text(
                        buildJsonObject {
                            put("type", "auth")
                            put("access_token", config.token)
                        }.toString(),
                    ),
                )

                "auth_ok" -> return

                "auth_invalid" -> throw HaAuthenticationException(message.string("message") ?: "Invalid access token")
            }
        }
        throw HaConnectionException("Connection closed during authentication")
    }

    private suspend fun DefaultClientWebSocketSession.readLoop() {
        for (frame in incoming) {
            if (frame is Frame.Text) dispatch(frame.toJson())
        }
    }

    private fun Frame.Text.toJson(): JsonObject = HaJson.parseToJsonElement(readText()).jsonObject

    private fun dispatch(message: JsonObject) {
        val id = message.string("id")?.toLongOrNull() ?: return
        when (val type = message.string("type")) {
            "result", "pong" -> pending.remove(id)?.complete(message)

            "event" -> {
                val subscription = subscriptionsByWireId[id] ?: return
                val event = message.obj("event") ?: return
                val sent = subscription.events.trySend(event)
                if (sent.isFailure && !sent.isClosed) {
                    log.warn("Dropping event: a '{}' collector is not keeping up", subscription.type)
                }
            }

            else -> log.debug("Unhandled message type: {}", type)
        }
    }

    /** Disconnects, by ending [reader], when HA stops answering pings. */
    private suspend fun keepAlive(reader: Job) {
        while (true) {
            delay(pingInterval)
            if (withTimeoutOrNull(pingTimeout) { command("ping") } == null) {
                log.warn("No pong within {}; reconnecting", pingTimeout)
                reader.cancel()
                return
            }
        }
    }

    private class Request(val id: Long, val response: CompletableDeferred<JsonObject>)

    /** Writes one message. The caller must hold [writeMutex]. */
    private suspend fun transmit(
        webSocket: DefaultClientWebSocketSession,
        type: String,
        payload: JsonObject,
        beforeSend: (Long) -> Unit = {},
    ): Request {
        val id = nextId++
        val request = Request(id, CompletableDeferred())
        pending[id] = request.response
        beforeSend(id)
        val message = buildJsonObject {
            put("id", id)
            put("type", type)
            payload.forEach { (key, value) -> put(key, value) }
        }
        try {
            webSocket.send(Frame.Text(message.toString()))
        } catch (e: Exception) {
            pending.remove(id)
            // A dead session surfaces as cancellation too; only propagate our own.
            currentCoroutineContext().ensureActive()
            throw HaConnectionException("Failed to send '$type'", e)
        }
        return request
    }

    private suspend fun awaitResult(request: Request, type: String): JsonElement {
        val response = try {
            request.response.await()
        } finally {
            pending.remove(request.id)
        }
        if (response.string("success") == "false") {
            val error = response.obj("error")
            throw HaCommandException(error?.string("code"), error?.string("message") ?: "Command '$type' failed")
        }
        return response["result"] ?: JsonNull
    }

    /** Sends [subscription]'s command on [webSocket], unless that has already happened. */
    private suspend fun wire(subscription: Subscription, webSocket: DefaultClientWebSocketSession) {
        val request = writeMutex.withLock {
            if (subscription.session === webSocket || subscription !in subscriptions) return
            subscription.session = webSocket
            transmit(webSocket, subscription.type, subscription.payload) { id ->
                subscription.wireId = id
                subscriptionsByWireId[id] = subscription
            }
        }
        try {
            awaitResult(request, subscription.type)
        } catch (e: HaCommandException) {
            log.error("Home Assistant refused '{}': {}", subscription.type, e.message)
            subscription.events.close(e)
        }
    }

    private suspend fun release(subscription: Subscription) {
        withTimeoutOrNull(UNSUBSCRIBE_TIMEOUT) {
            val wireId = writeMutex.withLock {
                subscriptions -= subscription
                val id = subscription.wireId ?: return@withLock null
                subscriptionsByWireId -= id
                id.takeIf { subscription.session === session }
            } ?: return@withTimeoutOrNull
            try {
                command("unsubscribe_events", buildJsonObject { put("subscription", wireId) })
            } catch (e: HaCommandException) {
                log.warn("Could not unsubscribe '{}': {}", subscription.type, e.message)
            } catch (e: HaConnectionException) {
                log.debug("Connection gone before unsubscribing '{}'", subscription.type, e)
            }
        } ?: log.warn("Timed out unsubscribing '{}'", subscription.type)
    }

    private fun failPending() {
        val error = HaConnectionException("Connection lost")
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
    }

    private companion object {
        val MAX_BACKOFF = 60.seconds
        val HANDSHAKE_TIMEOUT = 30.seconds
        val UNSUBSCRIBE_TIMEOUT = 5.seconds
    }
}
