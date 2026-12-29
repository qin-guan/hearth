package io.github.qin_guan.hearth.entity

import io.github.qin_guan.hearth.json.LenientJson
import io.github.qin_guan.hearth.protocol.EntityState
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("io.github.qin_guan.hearth.entity.Attributes")

/**
 * The attributes decoded into [A], a `@Serializable` class of your own. Unknown keys
 * are ignored; give properties nullable types or defaults, since Home Assistant leaves
 * attributes out (a light that is off has no brightness).
 *
 * @throws kotlinx.serialization.SerializationException if the attributes do not fit [A].
 */
public inline fun <reified A> EntityState.attributesAs(): A = attributesAs(serializer<A>())

/** Like [attributesAs], with an explicit [deserializer]. */
public fun <A> EntityState.attributesAs(deserializer: DeserializationStrategy<A>): A =
    LenientJson.decodeFromJsonElement(deserializer, attributes)

/**
 * The current attributes decoded into [A], or null if the entity is unknown or they do
 * not fit (which is logged).
 *
 * @see EntityState.attributesAs
 */
public inline fun <reified A : Any> Entity.attributesAs(): A? = state?.attributesOrNull(serializer<A>())

@PublishedApi
internal fun <A : Any> EntityState.attributesOrNull(deserializer: DeserializationStrategy<A>): A? =
    try {
        attributesAs(deserializer)
    } catch (e: IllegalArgumentException) { // includes SerializationException
        log.warn("Attributes of {} do not match the expected type: {}", entityId, e.message)
        null
    }

/** Common attributes of `light` entities. */
@Serializable
public data class LightAttributes(
    @SerialName("friendly_name") val friendlyName: String? = null,
    /** 0 to 255; absent while off. */
    val brightness: Int? = null,
    @SerialName("color_mode") val colorMode: String? = null,
    @SerialName("supported_color_modes") val supportedColorModes: List<String>? = null,
    @SerialName("color_temp_kelvin") val colorTempKelvin: Int? = null,
    @SerialName("min_color_temp_kelvin") val minColorTempKelvin: Int? = null,
    @SerialName("max_color_temp_kelvin") val maxColorTempKelvin: Int? = null,
    @SerialName("rgb_color") val rgbColor: List<Int>? = null,
    val effect: String? = null,
    @SerialName("effect_list") val effectList: List<String>? = null,
)

/** Common attributes of `climate` entities. */
@Serializable
public data class ClimateAttributes(
    @SerialName("friendly_name") val friendlyName: String? = null,
    @SerialName("current_temperature") val currentTemperature: Double? = null,
    /** The target temperature. */
    val temperature: Double? = null,
    @SerialName("target_temp_low") val targetTempLow: Double? = null,
    @SerialName("target_temp_high") val targetTempHigh: Double? = null,
    @SerialName("min_temp") val minTemp: Double? = null,
    @SerialName("max_temp") val maxTemp: Double? = null,
    @SerialName("current_humidity") val currentHumidity: Double? = null,
    @SerialName("hvac_modes") val hvacModes: List<String>? = null,
    @SerialName("hvac_action") val hvacAction: String? = null,
    @SerialName("preset_mode") val presetMode: String? = null,
    @SerialName("preset_modes") val presetModes: List<String>? = null,
    @SerialName("fan_mode") val fanMode: String? = null,
)
