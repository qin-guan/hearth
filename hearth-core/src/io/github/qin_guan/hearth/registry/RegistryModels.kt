package io.github.qin_guan.hearth.registry

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** An area, as listed by `config/area_registry/list`. */
@Serializable
public data class Area(
    @SerialName("area_id") val id: String,
    val name: String,
    @SerialName("floor_id") val floorId: String? = null,
    val labels: Set<String> = emptySet(),
    val aliases: List<String> = emptyList(),
    val icon: String? = null,
    val picture: String? = null,
    @SerialName("temperature_entity_id") val temperatureEntityId: String? = null,
    @SerialName("humidity_entity_id") val humidityEntityId: String? = null,
)

/** A floor, grouping areas. */
@Serializable
public data class Floor(
    @SerialName("floor_id") val id: String,
    val name: String,
    /** Storey number; negative below ground. */
    val level: Int? = null,
    val icon: String? = null,
    val aliases: List<String> = emptyList(),
)

/** A user-defined label that can be attached to areas, devices and entities. */
@Serializable
public data class Label(
    @SerialName("label_id") val id: String,
    val name: String,
    val color: String? = null,
    val icon: String? = null,
    val description: String? = null,
)

/** A physical or virtual device that groups entities. */
@Serializable
public data class Device(
    val id: String,
    /** The name given by the integration. See [displayName]. */
    val name: String? = null,
    @SerialName("name_by_user") val nameByUser: String? = null,
    @SerialName("area_id") val areaId: String? = null,
    val labels: Set<String> = emptySet(),
    val manufacturer: String? = null,
    val model: String? = null,
    @SerialName("model_id") val modelId: String? = null,
    @SerialName("sw_version") val swVersion: String? = null,
    @SerialName("hw_version") val hwVersion: String? = null,
    @SerialName("serial_number") val serialNumber: String? = null,
    @SerialName("via_device_id") val viaDeviceId: String? = null,
    @SerialName("disabled_by") val disabledBy: String? = null,
) {
    /** The user's name for the device if set, otherwise the integration's. */
    val displayName: String? get() = nameByUser ?: name
}

/** An entity's record in the entity registry. Entities without a unique id have none. */
@Serializable
public data class EntityRegistration(
    @SerialName("entity_id") val entityId: String,
    /** The registry's own id, stable across entity id renames. */
    val id: String? = null,
    /** The name set by the user, if any. */
    val name: String? = null,
    @SerialName("original_name") val originalName: String? = null,
    val icon: String? = null,
    /** Area assigned to the entity itself; see [RegistrySnapshot.areaOf] for the effective one. */
    @SerialName("area_id") val areaId: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    val labels: Set<String> = emptySet(),
    /** The integration that provides the entity. */
    val platform: String? = null,
    @SerialName("unique_id") val uniqueId: String? = null,
    @SerialName("entity_category") val entityCategory: String? = null,
    @SerialName("disabled_by") val disabledBy: String? = null,
    @SerialName("hidden_by") val hiddenBy: String? = null,
)
