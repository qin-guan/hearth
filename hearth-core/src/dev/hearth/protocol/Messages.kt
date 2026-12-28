package dev.hearth.protocol

import dev.hearth.json.EmptyJsonObject
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlin.time.Instant

/**
 * The state of a single Home Assistant entity, as returned by `get_states`
 * and carried inside `state_changed` events.
 */
@Serializable
public data class EntityState(
    @SerialName("entity_id") val entityId: String,
    val state: String,
    val attributes: JsonObject = EmptyJsonObject,
    @SerialName("last_changed") val lastChanged: Instant? = null,
    @SerialName("last_updated") val lastUpdated: Instant? = null,
)

/** True if the entity is known and its state is `on`. */
public val EntityState?.isOn: Boolean get() = this?.state == "on"

/** True if the entity is known and its state is `off`. */
public val EntityState?.isOff: Boolean get() = this?.state == "off"

/** The state parsed as a number, or null if it is not numeric. */
public val EntityState?.numericState: Double? get() = this?.state?.toDoubleOrNull()

/**
 * A state transition for one entity. [old] is null when the entity was added,
 * [new] is null when it was removed.
 */
public data class StateChange(
    val entityId: String,
    val old: EntityState?,
    val new: EntityState?,
) {
    /** True when the `state` string itself changed, not just attributes. */
    val stateValueChanged: Boolean
        get() = old?.state != new?.state
}

/** A service-call target, mirroring Home Assistant's target model. */
@Serializable
public data class Target(
    @SerialName("entity_id") val entityIds: List<String> = emptyList(),
    @SerialName("area_id") val areaIds: List<String> = emptyList(),
    @SerialName("device_id") val deviceIds: List<String> = emptyList(),
    @SerialName("label_id") val labelIds: List<String> = emptyList(),
) {
    public companion object {
        public fun entities(vararg ids: String): Target = Target(entityIds = ids.toList())
        public fun areas(vararg ids: String): Target = Target(areaIds = ids.toList())
        public fun devices(vararg ids: String): Target = Target(deviceIds = ids.toList())
        public fun labels(vararg ids: String): Target = Target(labelIds = ids.toList())
    }
}
