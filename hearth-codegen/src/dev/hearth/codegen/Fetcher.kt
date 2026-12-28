package dev.hearth.codegen

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** Everything the generator needs from a Home Assistant instance. */
internal data class InstanceSnapshot(
    /** entity_id to friendly_name, if it has one. */
    val entities: Map<String, String?>,
    /** domain to (service name to service definition). */
    val services: Map<String, JsonObject>,
)

/** The instance data could not be obtained or understood. */
internal class SnapshotException(message: String) : Exception(message)

/** Fetches states and services from a live instance through the REST API. */
internal suspend fun fetchSnapshot(baseUrl: String, token: String): InstanceSnapshot =
    HttpClient(CIO).use { client ->
        suspend fun fetch(path: String): JsonArray {
            val url = "${baseUrl.trimEnd('/')}$path"
            val response = client.get(url) { bearerAuth(token) }
            if (!response.status.isSuccess()) throw SnapshotException("GET $url returned ${response.status}")
            return parseArray(response.bodyAsText(), url)
        }
        parseSnapshot(fetch("/api/states"), fetch("/api/services"))
    }

/** Offline mode: reads saved responses of `/api/states` and `/api/services`. */
internal fun readSnapshot(statesFile: File, servicesFile: File): InstanceSnapshot = parseSnapshot(
    parseArray(statesFile.readText(), statesFile.path),
    parseArray(servicesFile.readText(), servicesFile.path),
)

private fun parseArray(text: String, source: String): JsonArray = try {
    Json.parseToJsonElement(text) as? JsonArray ?: throw SnapshotException("$source is not a JSON array")
} catch (e: SerializationException) {
    throw SnapshotException("$source is not valid JSON: ${e.message}")
}

private fun parseSnapshot(states: JsonArray, services: JsonArray): InstanceSnapshot = try {
    val entities = states.map { it.jsonObject }.associate { state ->
        val friendlyName = state["attributes"]?.jsonObject?.get("friendly_name")?.jsonPrimitive?.content
        state.getValue("entity_id").jsonPrimitive.content to friendlyName
    }
    val byDomain = services.map { it.jsonObject }.associate { domain ->
        domain.getValue("domain").jsonPrimitive.content to
            (domain["services"]?.jsonObject ?: JsonObject(emptyMap()))
    }
    InstanceSnapshot(entities, byDomain)
} catch (e: IllegalArgumentException) {
    throw SnapshotException("Unexpected data shape: ${e.message}")
} catch (e: NoSuchElementException) {
    throw SnapshotException("Unexpected data shape: ${e.message}")
}
