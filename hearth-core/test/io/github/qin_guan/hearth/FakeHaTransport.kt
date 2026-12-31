package io.github.qin_guan.hearth

import io.github.qin_guan.hearth.json.HaJson
import io.github.qin_guan.hearth.protocol.EntityState
import io.github.qin_guan.hearth.protocol.HaCommandException
import io.github.qin_guan.hearth.transport.HaTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

    /** Canned results by command type; registry lists default to empty. */
    val results = mutableMapOf<String, JsonElement>()

    /** Command types answered with an `unauthorized` error. */
    val failingCommands = mutableSetOf<String>()

    /** When set, `get_states` waits for it before answering. */
    var statesGate: CompletableDeferred<Unit>? = null

    /** Told the type of every command as it arrives. */
    var onCommand: (String) -> Unit = {}

    private class Subscription(val type: String, val payload: JsonObject) {
        val events = Channel<JsonObject>(Channel.UNLIMITED)
        val eventType = (payload["event_type"] as? JsonPrimitive)?.content

        fun accepts(event: JsonObject): Boolean {
            val actual = (event["event_type"] as? JsonPrimitive)?.content
            return eventType == null || actual == null || actual == eventType
        }
    }

    private val subscriptions = mutableListOf<Subscription>()

    /** Active subscriptions, leaving out those the registry keeps to watch for changes. */
    val subscriptionCount: Int
        get() = subscriptions.count { it.eventType?.endsWith("_registry_updated") != true }

    fun subscriptionCount(type: String): Int = subscriptions.count { it.type == type }

    fun subscriptionPayloads(type: String): List<JsonObject> = subscriptions.filter { it.type == type }.map { it.payload }

    fun commandCount(type: String): Int = commands.count { it.first == type }

    private val subscriptionPayloadHistory = mutableListOf<Pair<String, JsonObject>>()

    /** The payload of the latest subscription of [type], even if it has ended. */
    fun subscriptionPayload(type: String): JsonObject = subscriptionPayloadHistory.last { it.first == type }.second

    fun serviceCalls(): List<JsonObject> = commands.filter { it.first == "call_service" }.map { it.second }

    override suspend fun command(type: String, payload: JsonObject): JsonElement {
        commands += type to payload
        onCommand(type)
        if (type in failingCommands) throw HaCommandException("unauthorized", "Unauthorized")
        results[type]?.let { return it }
        if (type.startsWith("config/")) return JsonArray(emptyList())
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
        val subscription = Subscription(type, payload)
        subscriptions += subscription
        subscriptionPayloadHistory += type to payload
        try {
            for (event in subscription.events) emit(event)
        } finally {
            subscriptions -= subscription
        }
    }

    fun emit(type: String, event: JsonObject) {
        subscriptions.filter { it.type == type && it.accepts(event) }.forEach { it.events.trySend(event) }
    }

    fun setState(entityId: String, state: String?, attributes: JsonObject = JsonObject(emptyMap())) {
        val old = states[entityId]
        val new = state?.let { EntityState(entityId, it, attributes) }
        if (new == null) states -= entityId else states[entityId] = new
        emit("subscribe_events", stateChangedEvent(entityId, old, new))
    }
}

fun stateChangedEvent(entityId: String, old: EntityState?, new: EntityState?): JsonObject = buildJsonObject {
    fun encode(state: EntityState?) = state?.let { HaJson.encodeToJsonElement(EntityState.serializer(), it) } ?: JsonNull
    put("event_type", "state_changed")
    put(
        "data",
        buildJsonObject {
            put("entity_id", entityId)
            put("old_state", encode(old))
            put("new_state", encode(new))
        },
    )
}
