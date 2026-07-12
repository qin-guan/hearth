package dev.hearth.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * The state of a single Home Assistant entity, as returned by `get_states`
 * and carried inside `state_changed` events.
 */
@Serializable
public data class EntityState(
    @SerialName("entity_id") val entityId: String,
    val state: String,
    val attributes: JsonObject = JsonObject(emptyMap()),
    @SerialName("last_changed") val lastChanged: String? = null,
    @SerialName("last_updated") val lastUpdated: String? = null,
)

/**
 * A state transition for one entity. Either side may be null
 * (entity added / removed from the registry).
 */
public data class StateChange(
    val entityId: String,
    val old: EntityState?,
    val new: EntityState?,
) {
    /** True when the `state` string itself changed (not just attributes). */
    val stateValueChanged: Boolean
        get() = old?.state != new?.state
}

/** Raised when Home Assistant answers a command with `"success": false`. */
public class HaCommandException(
    public val code: String?,
    override val message: String,
) : RuntimeException(message)

/** Rich service-call target, mirroring Home Assistant's target model. */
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
    }
}
