package io.github.qin_guan.hearth.transport

import io.github.qin_guan.hearth.json.EmptyJsonObject
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The messaging link to Home Assistant, modelled on its WebSocket API. Implement it
 * to run automations against something other than a real instance.
 */
public interface HaTransport {

    /** `true` while commands can be sent and subscriptions are established. */
    public val connected: StateFlow<Boolean>

    /**
     * Starts the link and suspends until it is first established.
     * Throws if it can never be, for example when the token is rejected.
     */
    public suspend fun connect() {
        connected.first { it }
    }

    /** Suspends while the link is usable, and throws the cause if it fails permanently. */
    public suspend fun awaitFailure(): Nothing = awaitCancellation()

    /** Releases the link. It cannot be reused afterwards. */
    public suspend fun close() {}

    /**
     * Sends a command and returns the `result` payload of the response
     * ([kotlinx.serialization.json.JsonNull] if there is none).
     *
     * @throws io.github.qin_guan.hearth.protocol.HaCommandException if Home Assistant reports failure.
     * @throws io.github.qin_guan.hearth.protocol.HaConnectionException if the command could not complete.
     */
    public suspend fun command(type: String, payload: JsonObject = EmptyJsonObject): JsonElement

    /**
     * A cold flow of the `event` payloads of a subscription command such as
     * `subscribe_events` or `subscribe_trigger`. Each collection subscribes, survives
     * reconnects, and unsubscribes when the collector stops. Events are buffered per
     * collector; a collector that falls too far behind loses events rather than
     * delaying anyone else.
     */
    public fun subscribe(type: String, payload: JsonObject = EmptyJsonObject): Flow<JsonObject>
}
