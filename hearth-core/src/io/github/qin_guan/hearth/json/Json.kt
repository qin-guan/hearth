package io.github.qin_guan.hearth.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** The JSON configuration used for everything exchanged with Home Assistant. */
internal val HaJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * A forgiving [HaJson], for data whose exact JSON types vary between integrations:
 * user-defined types, registry entries and command results.
 */
internal val LenientJson: Json = Json(HaJson) {
    isLenient = true
    coerceInputValues = true
}

internal val EmptyJsonObject: JsonObject = JsonObject(emptyMap())

internal fun JsonObjectBuilder.putIfNotNull(key: String, value: String?) {
    if (value != null) put(key, value)
}

internal fun JsonObjectBuilder.putIfNotNull(key: String, value: Number?) {
    if (value != null) put(key, value)
}

/** The string content of a primitive field; null if absent, JSON null, or not a primitive. */
internal fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

/** A nested object; null if absent, JSON null, or not an object. */
internal fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject

internal fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject
