package io.github.qin_guan.hearth.entity

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.protocol.EntityState
import kotlinx.serialization.KSerializer

/**
 * An [Entity] whose attributes have a known shape [A]. Domain classes, hand-written or
 * generated, pass the serializer of their attribute class:
 *
 * ```kotlin
 * class FanEntity(entityId: String, hearth: Hearth) :
 *     TypedEntity<FanAttributes>(entityId, hearth, FanAttributes.serializer())
 * ```
 */
public abstract class TypedEntity<A : Any>(
    entityId: String,
    hearth: Hearth,
    private val serializer: KSerializer<A>,
) : Entity(entityId, hearth) {

    private class Decoded<A>(val state: EntityState, val attributes: A?)

    @Volatile
    private var last: Decoded<A>? = null

    /**
     * The current attributes, or null if the entity is unknown or they do not fit [A].
     * Decoded once per state.
     */
    public val attributes: A?
        get() {
            val current = state ?: return null
            last?.let { if (it.state === current) return it.attributes }
            return attributesOf(current).also { last = Decoded(current, it) }
        }

    /** The attributes of any snapshot of this entity, e.g. `change.old`. */
    public fun attributesOf(state: EntityState?): A? = state?.attributesOrNull(serializer)
}
