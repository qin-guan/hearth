package dev.hearth.codegen

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** Snapshot of everything the generator needs from a Home Assistant instance. */
data class InstanceSnapshot(
    /** entity_id -> friendly_name (may be null). */
    val entities: Map<String, String?>,
    /** domain -> (service name -> service definition). */
    val services: Map<String, JsonObject>,
)

private val json = Json { ignoreUnknownKeys = true }

/** Fetches states + service registry from a live instance via the REST API. */
suspend fun fetchSnapshot(baseUrl: String, token: String): InstanceSnapshot {
    val client = HttpClient(CIO)
    try {
        val states = json.parseToJsonElement(
            client.get("${baseUrl.trimEnd('/')}/api/states") {
                header("Authorization", "Bearer $token")
            }.bodyAsText(),
        ).jsonArray

        val services = json.parseToJsonElement(
            client.get("${baseUrl.trimEnd('/')}/api/services") {
                header("Authorization", "Bearer $token")
            }.bodyAsText(),
        ).jsonArray

        return parseSnapshot(states, services)
    } finally {
        client.close()
    }
}

/** Offline mode: reads previously saved `states.json` and `services.json`. */
fun readSnapshot(statesFile: File, servicesFile: File): InstanceSnapshot = parseSnapshot(
    json.parseToJsonElement(statesFile.readText()).jsonArray,
    json.parseToJsonElement(servicesFile.readText()).jsonArray,
)

private fun parseSnapshot(states: JsonArray, services: JsonArray): InstanceSnapshot {
    val entities = states.associate { element ->
        val obj = element.jsonObject
        val id = obj["entity_id"]!!.jsonPrimitive.content
        val friendly = obj["attributes"]?.jsonObject
            ?.get("friendly_name")?.jsonPrimitive?.content
        id to friendly
    }

    val serviceMap = services.associate { element ->
        val obj = element.jsonObject
        val domain = obj["domain"]!!.jsonPrimitive.content
        domain to (obj["services"]?.jsonObject ?: JsonObject(emptyMap()))
    }

    return InstanceSnapshot(entities, serviceMap)
}
