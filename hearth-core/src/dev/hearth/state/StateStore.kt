package dev.hearth.state

import dev.hearth.json.HaJson
import dev.hearth.json.asObjectOrNull
import dev.hearth.json.obj
import dev.hearth.json.string
import dev.hearth.protocol.EntityState
import dev.hearth.protocol.HaException
import dev.hearth.protocol.StateChange
import dev.hearth.transport.HaTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

/**
 * A live, in-memory mirror of all entity states.
 *
 * Loaded from `get_states`, then kept fresh from `state_changed` events. After every
 * reconnect the snapshot is reloaded and whatever changed while offline, including
 * removed entities, is published as ordinary [StateChange]s.
 */
public class StateStore internal constructor(
    private val transport: HaTransport,
) {
    private val log = LoggerFactory.getLogger(StateStore::class.java)

    private val states = ConcurrentHashMap<String, MutableStateFlow<EntityState?>>()
    private val collectors = ConcurrentHashMap.newKeySet<Collector>()
    private val ready = CompletableDeferred<Unit>()

    private val _synced = MutableStateFlow(false)

    /** `true` while connected and the snapshot for this connection has been applied. */
    internal val synced: StateFlow<Boolean> = _synced.asStateFlow()

    /** Guards updates of [states] and [journal]. */
    private val lock = Any()

    /** Events seen while a snapshot is in flight, which may be newer than the snapshot. */
    private var journal: MutableList<Pair<String, EntityState?>>? = null

    /** [entityIds] limits what is buffered; null means every entity. */
    private class Collector(val entityIds: Set<String>?) {
        val changes = Channel<StateChange>(BUFFER_CAPACITY)
    }

    /**
     * Every state change, in arrival order. Each collector has its own bounded buffer,
     * so a slow one loses changes (and logs a warning) without delaying the others.
     */
    public val changes: Flow<StateChange> = changesMatching(null)

    /** Changes of a single entity. */
    public fun changes(entityId: String): Flow<StateChange> = changesMatching(setOf(entityId))

    /** Changes of any of [entityIds], through a single buffer. */
    public fun changes(entityIds: Set<String>): Flow<StateChange> = changesMatching(entityIds.toSet())

    /**
     * Like [changes], preceded by a synthetic change with a null `old` for each entity
     * that currently has a state.
     */
    internal fun changesWithCurrent(entityIds: Set<String>): Flow<StateChange> =
        changesMatching(entityIds.toSet(), withCurrent = true)

    /** Current state of [entityId], or null if unknown. */
    public fun current(entityId: String): EntityState? = states[entityId]?.value

    /** A [StateFlow] view of a single entity, updating live. */
    public fun stateFlow(entityId: String): StateFlow<EntityState?> = holder(entityId).asStateFlow()

    /** The ids of all entities that currently exist. */
    public fun entityIds(): Set<String> = states.filterValues { it.value != null }.keys.toSet()

    internal fun start(scope: CoroutineScope) {
        val filter = buildJsonObject { put("event_type", "state_changed") }
        // Undispatched so that the subscription is registered before the transport connects.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                transport.subscribe("subscribe_events", filter).collect(::onStateChanged)
            } catch (e: HaException) {
                log.error("Lost the state_changed subscription: {}", e.message)
            }
        }
        scope.launch {
            transport.connected.collectLatest { connected ->
                _synced.value = false
                if (connected) {
                    resync()
                    _synced.value = true
                }
            }
        }
    }

    /** Suspends until the first full snapshot has been loaded. */
    internal suspend fun awaitReady() {
        ready.await()
    }

    private fun changesMatching(
        entityIds: Set<String>?,
        withCurrent: Boolean = false,
    ): Flow<StateChange> = flow {
        val collector = Collector(entityIds)
        // Under the lock, so no change can slip between the current states and the live ones.
        val initial = synchronized(lock) {
            collectors += collector
            if (withCurrent) {
                entityIds.orEmpty().mapNotNull { id -> current(id)?.let { StateChange(id, null, it) } }
            } else {
                emptyList()
            }
        }
        try {
            for (change in initial) emit(change)
            for (change in collector.changes) emit(change)
        } finally {
            collectors -= collector
        }
    }

    private suspend fun resync() {
        while (true) {
            try {
                synchronized(lock) { journal = mutableListOf() }
                val snapshot = transport.command("get_states") as? JsonArray
                    ?: error("get_states did not return a list")
                applySnapshot(snapshot.mapNotNull(::decode).associateBy { it.entityId })
                log.info("State snapshot loaded: {} entities", snapshot.size)
                ready.complete(Unit)
                return
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                log.warn("Loading states failed: {}; retrying in {}", e.message, RETRY_DELAY)
                delay(RETRY_DELAY)
            }
        }
    }

    private fun applySnapshot(snapshot: Map<String, EntityState>): Unit = synchronized(lock) {
        val latest = snapshot.toMutableMap()
        journal.orEmpty().forEach { (entityId, state) ->
            when {
                state == null -> latest.remove(entityId)
                !state.isOlderThan(latest[entityId]) -> latest[entityId] = state
            }
        }
        journal = null

        val initial = !ready.isCompleted
        for (entityId in states.keys + latest.keys) {
            val old = current(entityId)
            val new = latest[entityId]
            if (old == new) continue
            holder(entityId).value = new
            if (!initial) publish(StateChange(entityId, old, new))
        }
    }

    private fun onStateChanged(event: JsonObject) {
        val data = event.obj("data") ?: return
        val entityId = data.string("entity_id") ?: return
        val new = data["new_state"].asObjectOrNull()?.let(::decode)
        val old = data["old_state"].asObjectOrNull()?.let(::decode)

        synchronized(lock) {
            journal?.add(entityId to new)
            val cached = current(entityId)
            // Skip what a snapshot has already covered.
            val obsolete = if (new == null) cached == null else new == cached || new.isOlderThan(cached)
            if (obsolete) return
            holder(entityId).value = new
            publish(StateChange(entityId, old, new))
        }
    }

    private fun publish(change: StateChange) {
        collectors.forEach { collector ->
            if (collector.entityIds?.contains(change.entityId) == false) return@forEach
            if (collector.changes.trySend(change).isFailure) {
                log.warn("Dropping change of {}: a collector is not keeping up", change.entityId)
            }
        }
    }

    private fun holder(entityId: String): MutableStateFlow<EntityState?> =
        states.computeIfAbsent(entityId) { MutableStateFlow(null) }

    private fun decode(element: JsonElement): EntityState? = try {
        HaJson.decodeFromJsonElement(EntityState.serializer(), element)
    } catch (e: SerializationException) {
        log.warn("Ignoring unreadable entity state: {}", e.message)
        null
    } catch (e: IllegalArgumentException) {
        log.warn("Ignoring unreadable entity state: {}", e.message)
        null
    }

    private fun EntityState.isOlderThan(other: EntityState?): Boolean {
        val mine = lastUpdated ?: return false
        val theirs = other?.lastUpdated ?: return false
        return mine < theirs
    }

    private companion object {
        const val BUFFER_CAPACITY = 1024
        val RETRY_DELAY = 5.seconds
    }
}
