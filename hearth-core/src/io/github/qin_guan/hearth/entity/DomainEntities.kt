package io.github.qin_guan.hearth.entity

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.json.putIfNotNull
import io.github.qin_guan.hearth.protocol.isOn
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Hand-written wrappers for the most common domains. hearth-codegen emits the full
// set from the services of your own instance.

public class LightEntity(entityId: String, hearth: Hearth) : TypedEntity<LightAttributes>(entityId, hearth, LightAttributes.serializer()) {
    public val isOn: Boolean get() = state.isOn

    public suspend fun turnOn(
        brightness: Int? = null,
        colorTempKelvin: Int? = null,
        transition: Double? = null,
    ): Unit = callService(
        "turn_on",
        buildJsonObject {
            putIfNotNull("brightness", brightness)
            putIfNotNull("color_temp_kelvin", colorTempKelvin)
            putIfNotNull("transition", transition)
        },
    )

    public suspend fun turnOff(transition: Double? = null): Unit = callService("turn_off", buildJsonObject { putIfNotNull("transition", transition) })

    public suspend fun toggle(): Unit = callService("toggle")
}

public class SwitchEntity(entityId: String, hearth: Hearth) : Entity(entityId, hearth) {
    public val isOn: Boolean get() = state.isOn
    public suspend fun turnOn(): Unit = callService("turn_on")
    public suspend fun turnOff(): Unit = callService("turn_off")
    public suspend fun toggle(): Unit = callService("toggle")
}

public class BinarySensorEntity(entityId: String, hearth: Hearth) : Entity(entityId, hearth) {
    public val isOn: Boolean get() = state.isOn
}

public class SensorEntity(entityId: String, hearth: Hearth) : NumericEntity(entityId, hearth) {
    /** Same as [value]. */
    public val valueAsDouble: Double? get() = value
}

public class ClimateEntity(entityId: String, hearth: Hearth) : TypedEntity<ClimateAttributes>(entityId, hearth, ClimateAttributes.serializer()) {
    public suspend fun setTemperature(temperature: Double): Unit = callService("set_temperature", buildJsonObject { put("temperature", temperature) })

    public suspend fun setHvacMode(mode: String): Unit = callService("set_hvac_mode", buildJsonObject { put("hvac_mode", mode) })
}
