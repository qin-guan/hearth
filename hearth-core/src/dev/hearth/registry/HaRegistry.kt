package dev.hearth.registry

import dev.hearth.json.HaJson
import dev.hearth.transport.HaTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

/**
 * A live copy of the area, floor, label, device and entity registries.
 *
 * Loaded before apps start, then reloaded after every reconnect and shortly after any
 * registry change. A registry that cannot be read (for instance with a restricted
 * token) is logged and keeps its previous content, initially empty.
 *
 * The lookups read the latest [snapshot]; take [snapshot]`.value` to run several of
 * them against the same data.
 */
public class HaRegistry internal constructor(
    private val transport: HaTransport,
) {
    private val log = LoggerFactory.getLogger(HaRegistry::class.java)
    private val json = Json(HaJson) { coerceInputValues = true }
    private val loading = Mutex()
    private val reloadRequests = Channel<Unit>(Channel.CONFLATED)

    private val _snapshot = MutableStateFlow(RegistrySnapshot())

    /** The registries, emitting whenever a reload finds a change. */
    public val snapshot: StateFlow<RegistrySnapshot> = _snapshot.asStateFlow()

    public fun area(id: String): Area? = snapshot.value.area(id)
    public fun floor(id: String): Floor? = snapshot.value.floor(id)
    public fun label(id: String): Label? = snapshot.value.label(id)
    public fun device(id: String): Device? = snapshot.value.device(id)
    public fun entry(entityId: String): EntityRegistration? = snapshot.value.entry(entityId)
    public fun deviceOf(entityId: String): Device? = snapshot.value.deviceOf(entityId)
    public fun areaOf(entityId: String): Area? = snapshot.value.areaOf(entityId)
    public fun floorOf(entityId: String): Floor? = snapshot.value.floorOf(entityId)
    public fun labelsOf(entityId: String): List<Label> = snapshot.value.labelsOf(entityId)
    public fun entitiesInArea(areaId: String): List<String> = snapshot.value.entitiesInArea(areaId)
    public fun entitiesOnDevice(deviceId: String): List<String> = snapshot.value.entitiesOnDevice(deviceId)
    public fun entitiesWithLabel(labelId: String): List<String> = snapshot.value.entitiesWithLabel(labelId)
    public fun areasOnFloor(floorId: String): List<Area> = snapshot.value.areasOnFloor(floorId)
    public fun devicesInArea(areaId: String): List<Device> = snapshot.value.devicesInArea(areaId)
    public fun entitiesOnFloor(floorId: String): List<String> = snapshot.value.entitiesOnFloor(floorId)

    /** Subscribes to registry changes and suspends until the first load has been attempted. */
    internal suspend fun start(scope: CoroutineScope) {
        // Undispatched, so subscriptions and the reconnect watch exist before the first load.
        UPDATE_EVENTS.forEach { eventType ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    val filter = buildJsonObject { put("event_type", eventType) }
                    transport.subscribe("subscribe_events", filter).collect { reloadRequests.trySend(Unit) }
                } catch (e: Exception) {
                    ensureActive()
                    log.warn("Not watching '{}': {}", eventType, e.message)
                }
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.connected.drop(1).filter { it }.collect { reloadRequests.trySend(Unit) }
        }
        refresh()
        scope.launch {
            for (request in reloadRequests) {
                delay(RELOAD_DELAY) // let a burst of changes settle
                reloadRequests.tryReceive()
                refresh()
            }
        }
    }

    /** Reloads all registries now. Failures are logged, not thrown. */
    public suspend fun refresh(): Unit = loading.withLock {
        _snapshot.value = coroutineScope {
            val old = _snapshot.value
            val areas = async { load("area", Area.serializer(), old.areas) { it.id } }
            val floors = async { load("floor", Floor.serializer(), old.floors) { it.id } }
            val labels = async { load("label", Label.serializer(), old.labels) { it.id } }
            val devices = async { load("device", Device.serializer(), old.devices) { it.id } }
            val entities = async { load("entity", EntityRegistration.serializer(), old.entities) { it.entityId } }
            RegistrySnapshot(areas.await(), floors.await(), labels.await(), devices.await(), entities.await())
        }
    }

    private suspend fun <T> load(
        registry: String,
        serializer: DeserializationStrategy<T>,
        previous: Map<String, T>,
        id: (T) -> String,
    ): Map<String, T> {
        val command = "config/${registry}_registry/list"
        val items = try {
            val result = withTimeoutOrNull(LOAD_TIMEOUT) { transport.command(command) }
            result as? JsonArray ?: error(if (result == null) "timed out" else "did not return a list")
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            log.warn("Could not load the {} registry: {}", registry, e.message)
            return previous
        }
        return items.mapNotNull { item ->
            try {
                json.decodeFromJsonElement(serializer, item)
            } catch (e: IllegalArgumentException) { // includes SerializationException
                log.warn("Ignoring unreadable {} registry entry: {}", registry, e.message)
                null
            }
        }.associateBy(id)
    }

    private companion object {
        val UPDATE_EVENTS = listOf("area", "device", "entity", "floor", "label").map { "${it}_registry_updated" }
        val RELOAD_DELAY = 1.seconds
        val LOAD_TIMEOUT = 30.seconds
    }
}
