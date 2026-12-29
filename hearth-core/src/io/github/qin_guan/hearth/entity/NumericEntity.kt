package io.github.qin_guan.hearth.entity

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.protocol.numericState
import kotlinx.serialization.json.contentOrNull

/**
 * An entity whose state is a number, such as a sensor with a unit, an `input_number`
 * or a `counter`.
 *
 * @see io.github.qin_guan.hearth.flow.numericValues
 * @see io.github.qin_guan.hearth.protocol.newValue
 */
public open class NumericEntity(entityId: String, hearth: Hearth) : Entity(entityId, hearth) {
    /** The state as a number, or null if unknown, unavailable or not numeric. */
    public val value: Double?
        get() = state.numericState

    /** The `unit_of_measurement` attribute, e.g. `°C`. */
    public val unitOfMeasurement: String?
        get() = attribute("unit_of_measurement")?.contentOrNull
}
