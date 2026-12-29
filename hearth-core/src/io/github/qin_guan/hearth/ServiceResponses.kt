package io.github.qin_guan.hearth

import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.json.EmptyJsonObject
import io.github.qin_guan.hearth.json.LenientJson
import io.github.qin_guan.hearth.protocol.Target
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.serializer

/**
 * [Hearth.callServiceForResponse], decoded into [T]. Unknown keys are ignored.
 *
 * ```kotlin
 * val forecasts = hearth.callServiceForResponseAs<Map<String, Forecasts>>(
 *     "weather", "get_forecasts",
 *     data = buildJsonObject { put("type", "daily") },
 *     target = Target.entities("weather.home"),
 * )
 * ```
 *
 * @throws kotlinx.serialization.SerializationException if the response does not fit [T].
 */
public suspend inline fun <reified T> Hearth.callServiceForResponseAs(
    domain: String,
    service: String,
    data: JsonObject = JsonObject(emptyMap()),
    target: Target? = null,
): T = decodeResponse(serializer<T>(), callServiceForResponse(domain, service, data, target))

/** @see Hearth.callServiceForResponse */
public suspend fun HearthApp.callServiceForResponse(
    domain: String,
    service: String,
    data: JsonObject = EmptyJsonObject,
    target: Target? = null,
): JsonElement = hearth.callServiceForResponse(domain, service, data, target)

/** @see Hearth.callServiceForResponseAs */
public suspend inline fun <reified T> HearthApp.callServiceForResponseAs(
    domain: String,
    service: String,
    data: JsonObject = JsonObject(emptyMap()),
    target: Target? = null,
): T = hearth.callServiceForResponseAs<T>(domain, service, data, target)

@PublishedApi
internal fun <T> decodeResponse(deserializer: DeserializationStrategy<T>, response: JsonElement): T =
    LenientJson.decodeFromJsonElement(deserializer, response)
