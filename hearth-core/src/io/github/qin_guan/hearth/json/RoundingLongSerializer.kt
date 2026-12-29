package io.github.qin_guan.hearth.json

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToLong

/**
 * Reads a whole number, rounding if Home Assistant sends a fraction. Used by generated
 * attribute classes: an attribute seen only as an integer may later be fractional, and
 * that must not make all the other attributes undecodable.
 */
public object RoundingLongSerializer : KSerializer<Long> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("io.github.qin_guan.hearth.json.RoundingLong", PrimitiveKind.LONG)

    override fun deserialize(decoder: Decoder): Long {
        val json = decoder as? JsonDecoder ?: return decoder.decodeLong()
        val element = json.decodeJsonElement()
        val primitive = element as? JsonPrimitive
        return primitive?.longOrNull
            ?: primitive?.doubleOrNull?.roundToLong()
            ?: throw SerializationException("Expected a number, got $element")
    }

    override fun serialize(encoder: Encoder, value: Long) {
        encoder.encodeLong(value)
    }
}
