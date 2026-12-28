package dev.hearth

import dev.hearth.json.HaJson
import dev.hearth.protocol.EntityState
import dev.hearth.protocol.HaCommandException
import dev.hearth.transport.HaTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A minimal in-memory Home Assistant. */
class FakeHaTransport : HaTransport {
    override val connected = MutableStateFlow(true)

    val states = mutableMapOf<String, EntityState>()
    val commands = mutableListOf<Pair<String, JsonObject>>()
    var rejectHelperCreation = false

    /** The `result` of every `call_service`. */
    var serviceResult: JsonElement = JsonNull

    /** How many of the next service calls fail. */
    var failingServiceCalls = 0

    /** When set, `get_states` waits for it before answering. */
    var statesGate: CompletableDeferred<Unit>? = null

    private class Subscription(val type: String, val payload: JsonObject) {
        val events = Channel<JsonObject>(Channel.UNLIMITED)
    }

    private val subscriptions = mutableListOf<Subscription>()

    val subscriptionCount: Int get() = subscriptions.size

    private val subscriptionPayloads = mutableListOf<Pair<String, JsonObject>>()

    /** The payload of the latest subscription of [type]. */
    fun subscriptionPayload(type: String): JsonObject = subscriptionPayloads.last { it.first == type }.second

    fun subscriptionCount(type: String): Int = subscriptions.count { it.type == type }

    fun serviceCalls(): List<JsonObject> = commands.filter { it.first == "call_service" }.map { it.second }

    override suspend fun command(type: String, payload: JsonObject): JsonElement {
        commands += type to payload
        return when (type) {
            "get_states" -> {
                val snapshot = JsonArray(states.values.map { HaJson.encodeToJsonElement(EntityState.serializer(), it) })
                statesGate?.await()
                snapshot
            }

            "input_boolean/create" -> {
                if (rejectHelperCreation) throw HaCommandException("unauthorized", "Unauthorized")
                setState("input_boolean.${payload.getValue("name").jsonPrimitive.content}", "off")
                JsonNull
            }

            "call_service" -> {
                if (failingServiceCalls > 0) {
                    failingServiceCalls--
                    throw HaCommandException("home_assistant_error", "Failed")
                }
                applyToggle(payload)
                serviceResult
            }

            else -> JsonNull
        }
    }

    private fun applyToggle(call: JsonObject) {
        if (call["domain"]?.jsonPrimitive?.content != "input_boolean") return
        val target = call["target"].toString()
        states.keys.filter { "\"$it\"" in target }.forEach { setState(it, "on") }
    }

    override fun subscribe(type: String, payload: JsonObject): Flow<JsonObject> = flow {
        val entry = Subscription(type, payload)
        subscriptions += entry
        subscriptionPayloads += type to payload
        try {
            for (event in entry.events) emit(event)
        } finally {
            subscriptions -= entry
        }
    }

    fun emit(type: String, event: JsonObject) {
        subscriptions
            .filter { it.type == type && it.wants(event) }
            .forEach { it.events.trySend(event) }
    }

    /** Like Home Assistant, only delivers the event type that was subscribed to. */
    private fun Subscription.wants(event: JsonObject): Boolean {
        val wanted = payload["event_type"] ?: return true
        return event["event_type"]?.let { it == wanted } ?: true
    }

    fun setState(entityId: String, state: String?, attributes: JsonObject = JsonObject(emptyMap())) {
        val old = states[entityId]
        val new = state?.let { EntityState(entityId, it, attributes) }
        if (new == null) states -= entityId else states[entityId] = new
        emit("subscribe_events", stateChangedEvent(entityId, old, new))
    }
}

fun stateChangedEvent(entityId: String, old: EntityState?, new: EntityState?): JsonObject = buildJsonObject {
    fun encode(state: EntityState?) =
        state?.let { HaJson.encodeToJsonElement(EntityState.serializer(), it) } ?: JsonNull
    put("event_type", "state_changed")
    put("data", buildJsonObject {
        put("entity_id", entityId)
        put("old_state", encode(old))
        put("new_state", encode(new))
    })
}
