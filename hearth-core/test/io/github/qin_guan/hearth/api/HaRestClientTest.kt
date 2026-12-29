package io.github.qin_guan.hearth.api

import io.github.qin_guan.hearth.HearthConfig
import io.github.qin_guan.hearth.protocol.HaCommandException
import io.github.qin_guan.hearth.protocol.HaConnectionException
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Real sockets. The `/core` prefix mimics the Supervisor proxy's base URL. */
class HaRestClientTest {
    private fun restTest(token: String = "secret", test: suspend (HaRestClient) -> Unit) = runBlocking {
        val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            routing {
                get("/core/api/states") {
                    if (call.request.headers[HttpHeaders.Authorization] != "Bearer secret") {
                        call.respondText("401: Unauthorized", status = HttpStatusCode.Unauthorized)
                    } else {
                        val query = call.request.queryParameters["q"].orEmpty()
                        call.respondText("""{"q":"$query"}""", ContentType.Application.Json)
                    }
                }
                post("/core/api/template") { call.respondText("echo ${call.receiveText()}") }
                post("/core/api/empty") { call.respondText("") }
                get("/core/api/camera") { call.respondBytes(byteArrayOf(1, 2, 3), ContentType.Image.PNG) }
            }
        }.start()
        try {
            val port = server.engine.resolvedConnectors().first().port
            val rest = HaRestClient(HearthConfig("http://127.0.0.1:$port/core/", token))
            try {
                test(rest)
            } finally {
                rest.close()
            }
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 500)
        }
    }

    @Test
    fun `requests are authenticated and relative to the base url`() = restTest { rest ->
        assertEquals(Json.parseToJsonElement("""{"q":"a"}"""), rest.get("/api/states?q=a"))
    }

    @Test
    fun `text, empty and binary responses`() = restTest { rest ->
        assertEquals(JsonPrimitive("""echo {"a":1}"""), rest.post("api/template", Json.parseToJsonElement("""{"a":1}""")))
        assertEquals(JsonNull, rest.post("/api/empty"))
        assertContentEquals(byteArrayOf(1, 2, 3), rest.getBytes("/api/camera"))
    }

    @Test
    fun `an error status is thrown`() = restTest(token = "wrong") { rest ->
        assertEquals("http_401", assertFailsWith<HaCommandException> { rest.get("/api/states") }.code)
        assertEquals("http_404", assertFailsWith<HaCommandException> { rest.get("/api/nope") }.code)
    }

    @Test
    fun `an unreachable server is a connection error`() = runBlocking {
        val rest = HaRestClient(HearthConfig("http://127.0.0.1:1", "t"))
        try {
            assertFailsWith<HaConnectionException> { rest.get("/api/") }
            Unit
        } finally {
            rest.close()
        }
    }
}
