package dev.hearth.entity

import dev.hearth.Hearth
import dev.hearth.json.EmptyJsonObject
import dev.hearth.protocol.EntityState
import dev.hearth.protocol.StateChange
import dev.hearth.protocol.Target
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A handle to a single Home Assistant entity.
 *
 * Generated code (see `hearth-codegen`) produces subclasses per domain with typed
 * service methods; this class is fully usable on its own.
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

    /** All state changes of this entity, including attribute-only ones. */
    public fun stateChanges(): Flow<StateChange> = hearth.states.changes(entityId)

    /** Changes where the state *value* changed. */
    public fun stateValueChanges(): Flow<StateChange> = stateChanges().filter { it.stateValueChanged }

    /** A primitive attribute of the current state, or null if absent or not a primitive. */
    public fun attribute(name: String): JsonPrimitive? =
        (state?.attributes?.get(name) as? JsonPrimitive)?.takeUnless { it is JsonNull }

    /** Calls a service of this entity's domain, targeting this entity. */
    public suspend fun callService(service: String, data: JsonObject = EmptyJsonObject): Unit =
        hearth.callService(domain, service, data, Target.entities(entityId))
}
