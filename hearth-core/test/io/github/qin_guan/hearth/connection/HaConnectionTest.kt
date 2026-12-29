package io.github.qin_guan.hearth.connection

import io.github.qin_guan.hearth.HearthConfig
import io.github.qin_guan.hearth.hearth
import io.github.qin_guan.hearth.protocol.HaAuthenticationException
import io.github.qin_guan.hearth.protocol.HaCommandException
import io.github.qin_guan.hearth.protocol.HaConnectionException
import io.ktor.websocket.close
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Real sockets, so these run in real time with short delays. */
class HaConnectionTest {

    private fun connectionTest(
        token: String = "secret",
        pingInterval: Duration = 1.hours,
        pingTimeout: Duration = 200.milliseconds,
        test: suspend CoroutineScope.(FakeHaServer, HaConnection) -> Unit,
    ) = runBlocking {
        FakeHaServer().use { server ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val connection = HaConnection(
                HearthConfig(server.url, token),
                scope,
                pingInterval = pingInterval,
                pingTimeout = pingTimeout,
                initialBackoff = 50.milliseconds,
            )
            try {
                withTimeout(30.seconds) { coroutineScope { test(server, connection) } }
            } finally {
                connection.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun `a custom websocket path is used`() = runBlocking {
        FakeHaServer(path = "/core/websocket").use { server ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val connection = HaConnection(
                HearthConfig(server.url, "secret", websocketPath = "/core/websocket"),
                scope,
            )
            try {
                withTimeout(30.seconds) { connection.connect() }
                assertEquals(1, server.connections.size)
            } finally {
                connection.close()
                scope.cancel()
            }
        }
    }

    private val eventFilter = buildJsonObject { put("event_type", "x") }

    @Test
    fun `authenticates and correlates results with commands`() = connectionTest { server, connection ->
        connection.connect()
        val first = async { connection.command("first") }
        val second = async { connection.command("second") }
        val commands = listOf(server.received.receive(), server.received.receive()).associateBy { it.type }
        // Answer out of order.
        commands.getValue("second").succeed("\"two\"")
        commands.getValue("first").succeed("\"one\"")
        assertEquals("one", first.await().jsonPrimitive.content)
        assertEquals("two", second.await().jsonPrimitive.content)
    }

    @Test
    fun `failed results raise the error code`() = connectionTest { server, connection ->
        connection.connect()
        launch {
            server.next("nope")
                .reply(""""type":"result","success":false,"error":{"code":"unknown_command","message":"Unknown"}""")
        }
        val error = assertFailsWith<HaCommandException> { connection.command("nope") }
        assertEquals("unknown_command", error.code)
        assertEquals("Unknown", error.message)
    }

    @Test
    fun `a subscription made before connecting does not deadlock startup and receives events`() =
        connectionTest { server, connection ->
            val events = Channel<String>(Channel.UNLIMITED)
            val collector = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                connection.subscribe("subscribe_events", eventFilter).collect { events.send(it.toString()) }
            }
            launch {
                val subscribe = server.next("subscribe_events")
                subscribe.succeed()
                subscribe.event("""{"n":1}""")
            }
            connection.connect()
            assertEquals("""{"n":1}""", events.receive())
            launch { server.next("unsubscribe_events").succeed() }
            collector.cancelAndJoin()
        }

    @Test
    fun `hearth starts up against a server`() = runBlocking {
        FakeHaServer().use { server ->
            val hearth = hearth {
                url = server.url
                token = "secret"
            }
            withTimeout(30.seconds) {
                val start = launch { hearth.start() }
                server.next("subscribe_events").succeed()
                server.next("get_states").succeed("""[{"entity_id":"light.a","state":"on",
                    "last_changed":"2026-01-01T00:00:00.123456+00:00"}]""")
                var registries = 0
                while (registries < 5) {
                    val command = server.received.receive()
                    if (!command.type.startsWith("config/")) continue
                    command.succeed("[]")
                    registries++
                }
                server.next("get_config").succeed("""{"time_zone":"Asia/Singapore"}""")
                start.join()
                assertEquals("on", hearth.states.current("light.a")?.state)
                assertEquals(ZoneId.of("Asia/Singapore"), hearth.timeZone)
                hearth.stop()
            }
        }
    }

    @Test
    fun `cancelling a collector unsubscribes`() = connectionTest { server, connection ->
        connection.connect()
        val collector = launch { connection.subscribe("subscribe_events", eventFilter).collect {} }
        val subscribe = server.next("subscribe_events")
        subscribe.succeed()
        val unsubscribed = async {
            server.next("unsubscribe_events").also { it.succeed() }
        }
        collector.cancelAndJoin()
        assertEquals(subscribe.id.toString(), unsubscribed.await().message.getValue("subscription").jsonPrimitive.content)
    }

    @Test
    fun `subscriptions are replayed after the server disconnects`() = connectionTest { server, connection ->
        val events = Channel<String>(Channel.UNLIMITED)
        val collector = launch {
            connection.subscribe("subscribe_events", eventFilter).collect { events.send(it.toString()) }
        }
        // connect() returns only once subscriptions are acknowledged, so reply concurrently.
        val subscribed = async { server.next("subscribe_events").also { it.succeed() } }
        connection.connect()
        val first = subscribed.await()
        first.event("""{"n":1}""")
        assertEquals("""{"n":1}""", events.receive())

        first.session.close()
        val second = server.next("subscribe_events")
        second.succeed()
        connection.connected.first { it }
        second.event("""{"n":2}""")
        assertEquals("""{"n":2}""", events.receive())
        assertEquals(2, server.connections.size)

        launch { server.next("unsubscribe_events").succeed() }
        collector.cancelAndJoin()
    }

    @Test
    fun `a refused subscription fails its collector only`() = connectionTest { server, connection ->
        connection.connect()
        launch {
            server.next("subscribe_trigger")
                .reply(""""type":"result","success":false,"error":{"code":"unauthorized","message":"Unauthorized"}""")
        }
        assertFailsWith<HaCommandException> { connection.subscribe("subscribe_trigger").collect {} }
        launch { server.next("still_works").succeed() }
        assertEquals(JsonNull, connection.command("still_works"))
    }

    @Test
    fun `an invalid token is fatal and not retried`() = connectionTest(token = "wrong") { server, connection ->
        val error = assertFailsWith<HaAuthenticationException> { connection.connect() }
        assertEquals("Invalid access token", error.message)
        assertFailsWith<HaAuthenticationException> { connection.awaitFailure() }
        kotlinx.coroutines.delay(300.milliseconds) // several backoff periods
        assertEquals(1, server.connections.size)
    }

    @Test
    fun `pings are sent and a missing pong forces a reconnect`() =
        connectionTest(pingInterval = 100.milliseconds) { server, connection ->
            connection.connect()
            server.next("ping")
            server.next("ping")
            assertEquals(1, server.connections.size)

            server.answerPings = false
            connection.connected.first { !it }
            server.answerPings = true
            connection.connected.first { it }
            assertEquals(2, server.connections.size)
        }

    @Test
    fun `commands fail when disconnected, and in-flight ones when the connection drops`() =
        connectionTest { server, connection ->
            assertFailsWith<HaConnectionException> { connection.command("early") }
            connection.connect()
            launch { server.next("lost").session.close() }
            assertFailsWith<HaConnectionException> { connection.command("lost") }
        }
}
