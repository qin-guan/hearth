package dev.hearth.entity

import dev.hearth.Hearth
import dev.hearth.protocol.EntityState
import dev.hearth.protocol.StateChange
import dev.hearth.protocol.Target
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration

/**
 * A handle to a single Home Assistant entity.
 *
 * Generated code (see `hearth-codegen`) produces typed subclasses per domain
 * with typed service-call methods; this base class is fully usable on its own.
 */
public open class Entity(
    public val entityId: String,
    @PublishedApi internal val hearth: Hearth,
) {
    public val domain: String = entityId.substringBefore('.')

    /** Snapshot of the current state, or null if the entity is unknown. */
    public val state: EntityState?
        get() = hearth.states.current(entityId)

    /** Live view of this entity's state. */
    public val stateFlow: StateFlow<EntityState?>
        get() = hearth.states.stateFlow(entityId)

    /** All state changes for this entity. */
    public fun stateChanges(): Flow<StateChange> =
        hearth.states.changes.filter { it.entityId == entityId }

    /** State changes where the state *value* changed, ignoring attribute-only updates. */
    public fun stateValueChanges(): Flow<StateChange> =
        stateChanges().filter { it.stateValueChanged }

    public fun attribute(name: String): JsonPrimitive? =
        state?.attributes?.get(name) as? JsonPrimitive

    /** Calls a service in this entity's own domain, targeting this entity. */
    public suspend fun callService(service: String, data: JsonObject = EMPTY): JsonObject =
        hearth.callService(domain, service, data, Target.entities(entityId))

    protected companion object {
        public val EMPTY: JsonObject = JsonObject(emptyMap())
    }
}

// ---------------------------------------------------------------------------
// Hand-written domains for the most common cases. The code generator emits
// the full set with typed parameters derived from your instance's services.
// ---------------------------------------------------------------------------

public class LightEntity(entityId: String, hearth: Hearth) : Entity(entityId, hearth) {
    public val isOn: Boolean get() = state?.state == "on"

    public suspend fun turnOn(
        brightness: Int? = null,
        colorTempKelvin: Int? = null,
        transition: Double? = null,
    ) {
        callService("turn_on", buildJsonObject {
            brightness?.let { put("brightness", JsonPrimitive(it)) }
            colorTempKelvin?.let { put("color_temp_kelvin", JsonPrimitive(it)) }
            transition?.let { put("transition", JsonPrimitive(it)) }
        })
    }

    public suspend fun turnOff(transition: Double? = null) {
        callService("turn_off", buildJsonObject {
            transition?.let { put("transition", JsonPrimitive(it)) }
        })
    }

    public suspend fun toggle(): Unit { callService("toggle") }
}

public class SwitchEntity(entityId: String, hearth: Hearth) : Entity(entityId, hearth) {
    public val isOn: Boolean get() = state?.state == "on"
    public suspend fun turnOn(): Unit { callService("turn_on") }
    public suspend fun turnOff(): Unit { callService("turn_off") }
    public suspend fun toggle(): Unit { callService("toggle") }
}

public class BinarySensorEntity(entityId: String, hearth: Hearth) : Entity(entityId, hearth) {
    public val isOn: Boolean get() = state?.state == "on"
}

public class SensorEntity(entityId: String, hearth: Hearth) : Entity(entityId, hearth) {
    public val valueAsDouble: Double? get() = state?.state?.toDoubleOrNull()
}

public class ClimateEntity(entityId: String, hearth: Hearth) : Entity(entityId, hearth) {
    public suspend fun setTemperature(temperature: Double) {
        callService("set_temperature", buildJsonObject {
            put("temperature", JsonPrimitive(temperature))
        })
    }

    public suspend fun setHvacMode(mode: String) {
        callService("set_hvac_mode", buildJsonObject {
            put("hvac_mode", JsonPrimitive(mode))
        })
    }
}

// ---------------------------------------------------------------------------
// Flow DSL
// ---------------------------------------------------------------------------

/** Emits changes where the new state equals [value]. */
public fun Flow<StateChange>.toState(value: String): Flow<StateChange> =
    filter { it.new?.state == value }

/** Emits changes where the old state equals [value]. */
public fun Flow<StateChange>.fromState(value: String): Flow<StateChange> =
    filter { it.old?.state == value }

public fun Flow<StateChange>.turnedOn(): Flow<StateChange> =
    filter { it.old?.state != "on" && it.new?.state == "on" }

public fun Flow<StateChange>.turnedOff(): Flow<StateChange> =
    filter { it.old?.state == "on" && it.new?.state != "on" }

/**
 * NetDaemon's `WhenStateIsFor`: emits only when a matching state has been
 * held continuously for [duration]. A newer change within the window
 * cancels the pending emission (via [flatMapLatest]).
 */
@kotlinx.coroutines.ExperimentalCoroutinesApi
public fun Flow<StateChange>.whenStateIsFor(
    duration: Duration,
    predicate: (EntityState?) -> Boolean,
): Flow<StateChange> = flatMapLatest { change ->
    flow {
        if (predicate(change.new)) {
            delay(duration)
            emit(change)
        }
    }
}
