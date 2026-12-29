package io.github.qin_guan.hearth.protocol

import io.github.qin_guan.hearth.json.EmptyJsonObject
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
    val context: Context? = null,
)

/**
 * Who or what caused a state change or event. Changes made by one automation run share
 * a chain of [parentId]s; [userId] is set when a signed-in user (or Hearth's token) acted.
 */
@Serializable
public data class Context(
    val id: String,
    @SerialName("parent_id") val parentId: String? = null,
    @SerialName("user_id") val userId: String? = null,
)

/** True if the entity is known and its state is `on`. */
public val EntityState?.isOn: Boolean get() = this?.state == "on"

/** True if the entity is known and its state is `off`. */
public val EntityState?.isOff: Boolean get() = this?.state == "off"

/** The state parsed as a number, or null if it is not numeric. */
public val EntityState?.numericState: Double? get() = this?.state?.toDoubleOrNull()

/** True if the entity is known and its state is neither `unavailable` nor `unknown`. */
public val EntityState?.isAvailable: Boolean
    get() = this != null && state != "unavailable" && state != "unknown"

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

/** The previous state as a number, or null if there was none or it was not numeric. */
public val StateChange.oldValue: Double? get() = old.numericState

/** The new state as a number, or null if there is none or it is not numeric. */
public val StateChange.newValue: Double? get() = new.numericState

/**
 * A service-call target, mirroring Home Assistant's target model. Home Assistant acts on
 * the union of everything listed. Empty lists are left out of the request.
 * Combine targets with `+`: `Target.entities("light.desk") + Target.areas("kitchen")`.
 */
@Serializable
public data class Target(
    @SerialName("entity_id") val entityIds: List<String> = emptyList(),
    @SerialName("area_id") val areaIds: List<String> = emptyList(),
    @SerialName("device_id") val deviceIds: List<String> = emptyList(),
    @SerialName("label_id") val labelIds: List<String> = emptyList(),
    @SerialName("floor_id") val floorIds: List<String> = emptyList(),
) {
    /** The union of both targets, without duplicates. */
    public operator fun plus(other: Target): Target = Target(
        entityIds = (entityIds + other.entityIds).distinct(),
        areaIds = (areaIds + other.areaIds).distinct(),
        deviceIds = (deviceIds + other.deviceIds).distinct(),
        labelIds = (labelIds + other.labelIds).distinct(),
        floorIds = (floorIds + other.floorIds).distinct(),
    )

    public companion object {
        public fun entities(vararg ids: String): Target = Target(entityIds = ids.toList())
        public fun areas(vararg ids: String): Target = Target(areaIds = ids.toList())
        public fun devices(vararg ids: String): Target = Target(deviceIds = ids.toList())
        public fun labels(vararg ids: String): Target = Target(labelIds = ids.toList())
        public fun floors(vararg ids: String): Target = Target(floorIds = ids.toList())
    }
}
