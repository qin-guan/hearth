package dev.hearth.state

import dev.hearth.connection.HaConnection
import dev.hearth.protocol.EntityState
import dev.hearth.protocol.StateChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * A live, in-memory mirror of all entity states.
 *
 * Populated once from `get_states`, then kept fresh from the `state_changed`
 * event stream. Re-synchronised automatically after every reconnect so that
 * changes missed while offline are not silently lost.
 */
public class StateStore internal constructor(
    private val connection: HaConnection,
    private val scope: CoroutineScope,
) {
    private val log = LoggerFactory.getLogger(StateStore::class.java)
    private val json = Json { ignoreUnknownKeys = true }

    private val states = ConcurrentHashMap<String, MutableStateFlow<EntityState?>>()

    private val _changes = MutableSharedFlow<StateChange>(extraBufferCapacity = 1024)

    /** Every state change in the system, in arrival order. */
    public val changes: SharedFlow<StateChange> = _changes

    private val _ready = MutableStateFlow(false)

    /** Suspends until the first full state snapshot has been loaded. */
    internal suspend fun awaitReady() {
        _ready.first { it }
    }

    internal suspend fun initialize() {
        val subscription = connection.subscribe(
            "subscribe_events",
            buildJsonObject { put("event_type", "state_changed") },
        )
        scope.launch {
            subscription.events.collect { handleStateChangedEvent(it) }
        }
        // Re-sync the full snapshot after every (re)connect.
        scope.launch {
            connection.connected.filter { it }.collect { refresh() }
        }
    }

    private suspend fun refresh() {
        val result = connection.command("get_states")
        val entities = result["result"]?.jsonArray ?: return
        for (element in entities) {
            val parsed = json.decodeFromJsonElement(EntityState.serializer(), element)
            update(parsed.entityId, parsed)
        }
        log.info("State snapshot loaded: {} entities", entities.size)
        _ready.value = true
    }

    private suspend fun handleStateChangedEvent(msg: JsonObject) {
        val data = msg["event"]?.jsonObject?.get("data")?.jsonObject ?: return
        val entityId = data["entity_id"]?.jsonPrimitive?.content ?: return
        val newState = data["new_state"]?.takeIf { it.toString() != "null" }
            ?.let { json.decodeFromJsonElement(EntityState.serializer(), it) }
        val oldState = data["old_state"]?.takeIf { it.toString() != "null" }
            ?.let { json.decodeFromJsonElement(EntityState.serializer(), it) }

        update(entityId, newState)
        _changes.emit(StateChange(entityId, oldState, newState))
    }

    private fun update(entityId: String, state: EntityState?) {
        states.computeIfAbsent(entityId) { MutableStateFlow(null) }.value = state
    }

    /** Current state of [entityId], or null if unknown. */
    public fun current(entityId: String): EntityState? = states[entityId]?.value

    /** A [StateFlow] view of a single entity, updating live. */
    public fun stateFlow(entityId: String): StateFlow<EntityState?> =
        states.computeIfAbsent(entityId) { MutableStateFlow(null) }

    /** All known entity ids at this moment. */
    public fun entityIds(): Set<String> = states.keys.toSet()
}
