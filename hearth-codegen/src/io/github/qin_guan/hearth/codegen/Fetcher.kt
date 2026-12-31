package io.github.qin_guan.hearth.codegen

import feign.Feign
import feign.RequestLine
import feign.Response
import feign.Retryer
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One entity as it was when the snapshot was taken. */
internal data class EntitySnapshot(val entityId: String, val state: String, val attributes: JsonObject) {
    val domain: String get() = entityId.substringBefore('.')
}

/** Everything the generator needs from a Home Assistant instance. */
internal data class InstanceSnapshot(
    val entities: List<EntitySnapshot>,
    /** domain to (service name to service description). */
    val services: Map<String, Map<String, JsonObject>>,
)

/** The raw JSON of the two API responses, as saved by `--dump`. */
internal class RawSnapshot(val states: String, val services: String) {
    fun writeTo(directory: File) {
        directory.mkdirs()
        directory.resolve(STATES_FILE).writeText(states)
        directory.resolve(SERVICES_FILE).writeText(services)
    }

    companion object {
        const val STATES_FILE = "states.json"
        const val SERVICES_FILE = "services.json"
    }
}

/** The instance data could not be obtained or understood. */
internal class SnapshotException(message: String) : Exception(message)

private interface SnapshotApi {
    @RequestLine("GET /api/states")
    fun states(): Response

    @RequestLine("GET /api/services")
    fun services(): Response
}

/** Fetches states and services from a live instance through the REST API. */
internal suspend fun fetchSnapshot(baseUrl: String, token: String): RawSnapshot {
    val api = Feign.builder()
        .retryer(Retryer.NEVER_RETRY)
        .requestInterceptor { it.header("Authorization", "Bearer $token") }
        .target(SnapshotApi::class.java, baseUrl.trimEnd('/'))

    suspend fun fetch(call: () -> Response): String = runInterruptible(Dispatchers.IO) {
        call().use {
            if (it.status() !in 200..299) {
                throw SnapshotException("GET ${it.request().url()} returned ${it.status()} ${it.reason()}")
            }
            it.body()?.asReader(it.charset())?.readText().orEmpty()
        }
    }
    return RawSnapshot(fetch(api::states), fetch(api::services))
}

/** Offline mode: reads saved responses of `/api/states` and `/api/services`. */
internal fun readSnapshot(statesFile: File, servicesFile: File): RawSnapshot =
    RawSnapshot(statesFile.readText(), servicesFile.readText())

/**
 * Parses both responses. Services may be in the REST shape (a list of `{domain, services}`)
 * or the WebSocket `get_services` shape (an object by domain).
 */
internal fun parseSnapshot(raw: RawSnapshot): InstanceSnapshot {
    val states = parseJson(raw.states, "states") as? JsonArray ?: throw SnapshotException("states is not a JSON array")
    val entities = states.map { element ->
        val state = element.asObject("a state")
        EntitySnapshot(
            entityId = state.string("entity_id") ?: throw SnapshotException("A state has no entity_id"),
            state = state.string("state").orEmpty(),
            attributes = state["attributes"] as? JsonObject ?: JsonObject(emptyMap()),
        )
    }
    val byDomain: Map<String, JsonElement> = when (val services = parseJson(raw.services, "services")) {
        is JsonObject -> services
        is JsonArray -> services.associate { element ->
            val domain = element.asObject("a service domain")
            val name = domain.string("domain") ?: throw SnapshotException("A service domain has no name")
            name to (domain["services"] ?: JsonObject(emptyMap()))
        }
        else -> throw SnapshotException("services is neither a JSON array nor an object")
    }
    return InstanceSnapshot(
        entities = entities,
        services = byDomain.mapValues { (domain, services) ->
            services.asObject("the services of $domain").mapValues { (name, value) -> value.asObject("$domain.$name") }
        },
    )
}

private fun parseJson(text: String, source: String): JsonElement = try {
    Json.parseToJsonElement(text)
} catch (e: SerializationException) {
    throw SnapshotException("$source is not valid JSON: ${e.message}")
}

private fun JsonElement.asObject(what: String): JsonObject =
    this as? JsonObject ?: throw SnapshotException("Unexpected data shape: $what is not an object")

internal fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull
