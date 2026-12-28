package io.github.qin_guan.hearth.app

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings

/** Parses one YAML 1.2 document into JSON, so that kotlinx.serialization can decode it. */
internal fun parseYaml(text: String): JsonElement {
    val document = Load(LoadSettings.builder().build()).loadFromString(text)
    // An empty file means "all defaults".
    return if (document == null) JsonObject(emptyMap()) else toJson(document)
}

private fun toJson(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is Map<*, *> -> JsonObject(value.entries.associate { (key, item) -> key.toString() to toJson(item) })
    is Iterable<*> -> JsonArray(value.map(::toJson))
    is Boolean -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    else -> JsonPrimitive(value.toString())
}
