package io.github.qin_guan.hearth.api

import io.github.qin_guan.hearth.HearthConfig
import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.connection.applyTls
import io.github.qin_guan.hearth.json.HaJson
import io.github.qin_guan.hearth.protocol.HaCommandException
import io.github.qin_guan.hearth.protocol.HaConnectionException
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * An escape hatch to Home Assistant's REST API, authenticated with the same token.
 * Get it from [io.github.qin_guan.hearth.Hearth.rest].
 *
 * Paths are relative to the configured base URL and written as in Home Assistant's
 * documentation, e.g. `/api/logbook`, and may include a query string.
 *
 * Every function throws [HaCommandException] (code `http_<status>`) for an error
 * status, and [HaConnectionException] if the request cannot be made.
 */
public class HaRestClient internal constructor(
    private val config: HearthConfig,
) {
    private val client = lazy { HttpClient(CIO) { applyTls(config) } }

    /** GETs [path]. A response that is not JSON is returned as a string primitive. */
    public suspend fun get(path: String): JsonElement = send(HttpMethod.Get, path, null) { it.toJson() }

    /** POSTs [body] to [path]; see [get] for how the response is returned. */
    public suspend fun post(path: String, body: JsonElement? = null): JsonElement =
        send(HttpMethod.Post, path, body) { it.toJson() }

    /** GETs binary content, such as a camera snapshot from `/api/camera_proxy/<entity_id>`. */
    public suspend fun getBytes(path: String): ByteArray = send(HttpMethod.Get, path, null) { it.bodyAsBytes() }

    internal fun close() {
        if (client.isInitialized()) client.value.close()
    }

    private suspend fun <T> send(
        method: HttpMethod,
        path: String,
        body: JsonElement?,
        read: suspend (HttpResponse) -> T,
    ): T {
        try {
            val response = client.value.request(config.url.trimEnd('/') + "/" + path.trimStart('/')) {
                this.method = method
                bearerAuth(config.token)
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(body.toString())
                }
            }
            if (!response.status.isSuccess()) {
                throw HaCommandException(
                    "http_${response.status.value}",
                    "${method.value} $path failed with ${response.status}: ${response.bodyAsText().take(200)}",
                )
            }
            return read(response)
        } catch (e: HaCommandException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw HaConnectionException("${method.value} $path failed", e)
        }
    }

    private suspend fun HttpResponse.toJson(): JsonElement {
        val text = bodyAsText()
        return when {
            text.isEmpty() -> JsonNull
            contentType()?.match(ContentType.Application.Json) == true -> HaJson.parseToJsonElement(text)
            else -> JsonPrimitive(text)
        }
    }
}

/** @see io.github.qin_guan.hearth.Hearth.rest */
public val HearthApp.rest: HaRestClient get() = hearth.rest
