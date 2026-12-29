package io.github.qin_guan.hearth.api

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.json.EmptyJsonObject
import io.github.qin_guan.hearth.json.LenientJson
import io.github.qin_guan.hearth.protocol.HaCommandException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Home Assistant's core configuration (`get_config`). */
@Serializable
public data class HaConfig(
    @SerialName("location_name") val locationName: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val elevation: Double? = null,
    /** Units by quantity, e.g. `temperature` to `°C`. */
    @SerialName("unit_system") val unitSystem: Map<String, String> = emptyMap(),
    /** IANA zone name, e.g. `Europe/London`. */
    @SerialName("time_zone") val timeZone: String? = null,
    val version: String? = null,
    /** `RUNNING`, `STARTING`, ... */
    val state: String? = null,
    /** Loaded integrations. */
    val components: Set<String> = emptySet(),
    val currency: String? = null,
    val country: String? = null,
    val language: String? = null,
)

/** Metadata of one service (action), as returned by `get_services`. */
@Serializable
public data class ServiceDescription(
    val name: String? = null,
    val description: String? = null,
    /** Field name to its description and selector. */
    val fields: JsonObject = EmptyJsonObject,
    /** Present if the service accepts a target. */
    val target: JsonObject? = null,
    /** Present if the service can return data; `optional` says whether it must be requested. */
    val response: JsonObject? = null,
)

private val servicesSerializer =
    MapSerializer(String.serializer(), MapSerializer(String.serializer(), ServiceDescription.serializer()))

/** Decodes a command result, reporting an unexpected shape as a [HaCommandException]. */
internal fun <T> decodeResult(
    command: String,
    serializer: DeserializationStrategy<T>,
    result: JsonElement,
): T = try {
    LenientJson.decodeFromJsonElement(serializer, result)
} catch (e: IllegalArgumentException) {
    throw unexpectedResult(command, e.message)
}

/** The error for a command result Hearth cannot make sense of. */
internal fun unexpectedResult(command: String, detail: String? = null): HaCommandException =
    HaCommandException("invalid_response", "Unexpected result of '$command'" + detail?.let { ": $it" }.orEmpty())

/** Reads Home Assistant's core configuration. */
public suspend fun Hearth.config(): HaConfig =
    decodeResult("get_config", HaConfig.serializer(), connection.command("get_config"))

/** All services, by domain and then service name. */
public suspend fun Hearth.services(): Map<String, Map<String, ServiceDescription>> =
    decodeResult("get_services", servicesSerializer, connection.command("get_services"))

/** @see Hearth.config */
public suspend fun HearthApp.config(): HaConfig = hearth.config()

/** @see Hearth.services */
public suspend fun HearthApp.services(): Map<String, Map<String, ServiceDescription>> = hearth.services()
