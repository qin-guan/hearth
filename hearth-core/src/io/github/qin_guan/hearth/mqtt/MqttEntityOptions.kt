package io.github.qin_guan.hearth.mqtt

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Settings of an entity created by [MqttEntityManager.create].
 *
 * @property name Friendly name; defaults to the object id (the part after the dot).
 * @property deviceClass Home Assistant device class, such as `temperature`.
 * @property uniqueId Id that lets the entity be edited in the UI; derived from the topic if null.
 * @property payloadAvailable Payload marking the entity available (Home Assistant's default is `online`).
 * @property payloadNotAvailable Payload marking the entity unavailable (default `offline`).
 * @property payloadOn Command and state payload for "on" (default `ON`).
 * @property payloadOff Command and state payload for "off" (default `OFF`).
 * @property availability Whether the entity has an availability topic. If so, it shows as
 *   unavailable until [MqttEntityManager.setAvailability] is called.
 * @property persist Whether the configuration is retained, so the entity survives restarts.
 * @property device Groups the entity under a device in Home Assistant.
 */
public data class MqttEntityOptions(
    val name: String? = null,
    val deviceClass: String? = null,
    val uniqueId: String? = null,
    val payloadAvailable: String? = null,
    val payloadNotAvailable: String? = null,
    val payloadOn: String? = null,
    val payloadOff: String? = null,
    val availability: Boolean = payloadAvailable != null || payloadNotAvailable != null,
    val persist: Boolean = true,
    val device: MqttDevice? = null,
)

/**
 * The `device` block of MQTT discovery. Entities with the same [identifiers] belong
 * to the same device.
 */
@Serializable
public data class MqttDevice(
    val identifiers: List<String>,
    val name: String? = null,
    val manufacturer: String? = null,
    val model: String? = null,
    @SerialName("sw_version") val softwareVersion: String? = null,
    @SerialName("suggested_area") val suggestedArea: String? = null,
) {
    init {
        require(identifiers.isNotEmpty()) { "A device needs at least one identifier" }
    }
}
