package dev.hearth.connection

import dev.hearth.HearthConfig
import dev.hearth.protocol.HaCommandException
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A resilient connection to the Home Assistant WebSocket API.
 *
 * Responsibilities:
 *  - authentication handshake (`auth_required` -> `auth` -> `auth_ok`)
 *  - message-id correlation for request/response commands
 *  - long-lived subscriptions routed to per-subscription flows
 *  - automatic reconnection with exponential backoff, re-establishing
 *    every active subscription with fresh message ids
 */
public class HaConnection internal constructor(
    private val config: HearthConfig,
    private val scope: CoroutineScope,
) {
    private val log = LoggerFactory.getLogger(HaConnection::class.java)
    private val json = Json { ignoreUnknownKeys = true }

    private val client = HttpClient(CIO) { install(WebSockets) }

    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()

    /** All live subscriptions, keyed by a stable handle id (survives reconnects). */
    private val subscriptions = ConcurrentHashMap<Long, SubscriptionHandle>()

    /** Maps the *current* HA message id of each subscription to its handle. */
    private val wireIdToHandle = ConcurrentHashMap<Long, SubscriptionHandle>()
    private val handleIds = AtomicLong(1)

    private var session: DefaultClientWebSocketSession? = null
    private val writeMutex = Mutex()

    private val _connected = MutableStateFlow(false)

    /** Emits `true` after each successful (re)connect + resubscribe, `false` on drop. */
    public val connected: StateFlow<Boolean> = _connected

    internal fun start() {
        scope.launch { runLoop() }
    }

    private suspend fun runLoop() {
        var backoff = 1.seconds
        while (scope.isActive) {
            try {
                connectOnce()
                backoff = 1.seconds
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Connection to {} failed: {}", config.url, e.message)
            }
            _connected.value = false
            failAllPending()
            log.info("Reconnecting in {}...", backoff)
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF)
        }
    }

    private suspend fun connectOnce() {
        client.webSocket(config.websocketUrl) {
            session = this
            try {
                authenticate()
                resubscribeAll()
                _connected.value = true
                log.info("Connected to Home Assistant at {}", config.url)
                readLoop()
            } finally {
                session = null
            }
        }
    }

    private suspend fun DefaultClientWebSocketSession.authenticate() {
        while (true) {
            val msg = nextJson() ?: error("Connection closed during auth")
            when (msg["type"]?.jsonPrimitive?.content) {
                "auth_required" -> sendRaw(buildJsonObject {
                    put("type", "auth")
                    put("access_token", config.token)
                })
                "auth_ok" -> return
                "auth_invalid" -> throw HaCommandException(
                    "auth_invalid",
                    msg["message"]?.jsonPrimitive?.content ?: "Invalid access token",
                )
            }
        }
    }

    private suspend fun DefaultClientWebSocketSession.readLoop() {
        try {
            for (frame in incoming) {
                val text = (frame as? Frame.Text)?.readText() ?: continue
                dispatch(json.parseToJsonElement(text).jsonObject)
            }
        } catch (e: ClosedReceiveChannelException) {
            log.info("Connection closed by server")
        }
    }

    private suspend fun DefaultClientWebSocketSession.nextJson(): JsonObject? {
        for (frame in incoming) {
            val text = (frame as? Frame.Text)?.readText() ?: continue
            return json.parseToJsonElement(text).jsonObject
        }
        return null
    }

    private suspend fun dispatch(msg: JsonObject) {
        val id = msg["id"]?.jsonPrimitive?.content?.toLongOrNull()
        when (msg["type"]?.jsonPrimitive?.content) {
            "result", "pong" -> id?.let { pending.remove(it)?.complete(msg) }
            "event", "trigger" -> id?.let { wireId ->
                wireIdToHandle[wireId]?.emit(msg)
            }
            else -> log.debug("Unhandled message type: {}", msg["type"])
        }
    }

    private suspend fun sendRaw(obj: JsonObject) {
        val s = session ?: throw IllegalStateException("Not connected")
        writeMutex.withLock { s.send(Frame.Text(json.encodeToString(JsonObject.serializer(), obj))) }
    }

    /**
     * Sends a command and suspends until Home Assistant responds.
     * Throws [HaCommandException] on `"success": false`.
     */
    public suspend fun command(type: String, payload: JsonObject = EMPTY): JsonObject {
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonObject>()
        pending[id] = deferred
        try {
            sendRaw(withEnvelope(id, type, payload))
        } catch (e: Exception) {
            pending.remove(id)
            throw e
        }
        val result = deferred.await()
        val success = result["success"]?.jsonPrimitive?.content
        if (success == "false") {
            val err = result["error"]?.jsonObject
            throw HaCommandException(
                code = err?.get("code")?.jsonPrimitive?.content,
                message = err?.get("message")?.jsonPrimitive?.content ?: "Command '$type' failed",
            )
        }
        return result
    }

    /**
     * Opens a long-lived subscription (e.g. `subscribe_events`, `subscribe_trigger`).
     * The returned handle survives reconnects: the same command is replayed with a
     * fresh message id and events keep flowing into the same [SubscriptionHandle.events].
     */
    public suspend fun subscribe(type: String, payload: JsonObject = EMPTY): SubscriptionHandle {
        val handle = SubscriptionHandle(handleIds.getAndIncrement(), type, payload, this)
        subscriptions[handle.handleId] = handle
        if (_connected.value || session != null) {
            wireSubscription(handle)
        }
        return handle
    }

    private suspend fun wireSubscription(handle: SubscriptionHandle) {
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonObject>()
        pending[id] = deferred
        wireIdToHandle[id] = handle
        handle.currentWireId = id
        sendRaw(withEnvelope(id, handle.commandType, handle.payload))
        deferred.await() // surface subscription errors eagerly
    }

    private suspend fun resubscribeAll() {
        wireIdToHandle.clear()
        for (handle in subscriptions.values) {
            wireSubscription(handle)
        }
    }

    internal suspend fun unsubscribe(handle: SubscriptionHandle) {
        subscriptions.remove(handle.handleId)
        val wireId = handle.currentWireId ?: return
        wireIdToHandle.remove(wireId)
        runCatching {
            command("unsubscribe_events", buildJsonObject { put("subscription", wireId) })
        }
    }

    private fun failAllPending() {
        val error = HaCommandException(null, "Connection lost")
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
    }

    private fun withEnvelope(id: Long, type: String, payload: JsonObject): JsonObject =
        buildJsonObject {
            put("id", id)
            put("type", type)
            payload.forEach { (k, v) -> put(k, v) }
        }

    private companion object {
        val EMPTY = JsonObject(emptyMap())
        val MAX_BACKOFF: Duration = 60.seconds
    }
}

/** A live subscription. Collect [events] to receive matching messages. */
public class SubscriptionHandle internal constructor(
    internal val handleId: Long,
    internal val commandType: String,
    internal val payload: JsonObject,
    private val connection: HaConnection,
) {
    internal var currentWireId: Long? = null

    private val _events = MutableSharedFlow<JsonObject>(extraBufferCapacity = 256)
    public val events: SharedFlow<JsonObject> = _events

    internal suspend fun emit(msg: JsonObject) {
        _events.emit(msg)
    }

    public suspend fun cancel() {
        connection.unsubscribe(this)
    }
}
