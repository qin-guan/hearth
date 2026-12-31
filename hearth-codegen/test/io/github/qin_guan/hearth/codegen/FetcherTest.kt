package io.github.qin_guan.hearth.codegen

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class FetcherTest {
    @Test
    fun `snapshot uses the proxy prefix and authenticates both requests`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/core/api/") { exchange ->
            val status = if (exchange.requestHeaders.getFirst("Authorization") == "Bearer secret") 200 else 401
            val body = exchange.requestURI.path.substringAfterLast('/').toByteArray()
            exchange.sendResponseHeaders(status, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}/core/"
            val result = fetchSnapshot(base, "secret")
            assertEquals("states", result.states)
            assertEquals("services", result.services)
            val failure = assertFailsWith<SnapshotException> { fetchSnapshot(base, "wrong") }
            assertTrue(failure.message.orEmpty().contains("401"))
        } finally {
            server.stop(0)
        }
    }
}
