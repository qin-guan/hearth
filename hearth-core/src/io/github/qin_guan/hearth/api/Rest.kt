package io.github.qin_guan.hearth.api

import feign.Headers
import feign.Param
import feign.RequestLine
import feign.Response
import io.github.qin_guan.hearth.HearthConfig
import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.connection.applyTls
import io.github.qin_guan.hearth.json.HaJson
import io.github.qin_guan.hearth.protocol.HaCommandException
import io.github.qin_guan.hearth.protocol.HaConnectionException
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import java.net.URI
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

@Headers("Authorization: Bearer {token}")
private interface RestApi {
    @RequestLine("GET")
    fun get(url: URI, @Param("token") token: String): CompletableFuture<Response>

    @RequestLine("POST")
    fun post(url: URI, @Param("token") token: String): CompletableFuture<Response>

    @RequestLine("POST")
    @Headers("Content-Type: application/json")
    fun postJson(url: URI, @Param("token") token: String, body: String): CompletableFuture<Response>
}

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

    private val api by lazy { client.value.feignApi(RestApi::class.java, config.url) }

    /** GETs [path]. A response that is not JSON is returned as a string primitive. */
    public suspend fun get(path: String): JsonElement = send("GET", path, null) { it.toJson() }

    /** POSTs [body] to [path]; see [get] for how the response is returned. */
    public suspend fun post(path: String, body: JsonElement? = null): JsonElement =
        send("POST", path, body) { it.toJson() }

    /** GETs binary content, such as a camera snapshot from `/api/camera_proxy/<entity_id>`. */
    public suspend fun getBytes(path: String): ByteArray = send("GET", path, null) { it.body()?.asInputStream()?.readBytes() ?: byteArrayOf() }

    internal fun close() {
        if (client.isInitialized()) client.value.close()
    }

    private suspend fun <T> send(
        method: String,
        path: String,
        body: JsonElement?,
        read: (Response) -> T,
    ): T {
        try {
            val url = URI(config.url.trimEnd('/') + "/" + path.trimStart('/').replace(",", "%2C"))
            val response = when {
                method == "GET" -> api.get(url, config.token)
                body == null -> api.post(url, config.token)
                else -> api.postJson(url, config.token, body.toString())
            }
            return response.await().use {
                if (it.status() !in 200..299) {
                    throw HaCommandException(
                        "http_${it.status()}",
                        "$method $path failed with ${it.status()} ${it.reason()}: ${it.text().take(200)}",
                    )
                }
                read(it)
            }
        } catch (e: HaCommandException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw HaConnectionException("$method $path failed", e)
        }
    }

    private fun Response.text(): String = body()?.asReader(charset())?.readText().orEmpty()

    private fun Response.toJson(): JsonElement {
        val text = text()
        return when {
            text.isEmpty() -> JsonNull
            headers()["Content-Type"]?.firstOrNull()?.substringBefore(';')?.trim().equals("application/json", true) -> HaJson.parseToJsonElement(text)
            else -> JsonPrimitive(text)
        }
    }
}

/** @see io.github.qin_guan.hearth.Hearth.rest */
public val HearthApp.rest: HaRestClient get() = hearth.rest
