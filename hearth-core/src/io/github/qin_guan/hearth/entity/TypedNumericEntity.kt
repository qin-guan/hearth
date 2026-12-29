package io.github.qin_guan.hearth.entity

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.protocol.EntityState
import kotlinx.serialization.KSerializer

/**
 * A [NumericEntity] with attributes of a known shape [A], the numeric counterpart of
 * [TypedEntity]. Generated classes for numeric sensors and number helpers extend it.
 */
public abstract class TypedNumericEntity<A : Any>(
    entityId: String,
    hearth: Hearth,
    private val serializer: KSerializer<A>,
) : NumericEntity(entityId, hearth) {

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
