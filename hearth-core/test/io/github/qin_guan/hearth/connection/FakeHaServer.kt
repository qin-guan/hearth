package io.github.qin_guan.hearth.connection

import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.CopyOnWriteArrayList

/** A WebSocket server speaking enough of the Home Assistant protocol. */
class FakeHaServer(
    private val token: String = "secret",
    private val path: String = "/api/websocket",
) : AutoCloseable {
    /** Every command received after authentication. */
    val received = Channel<Command>(Channel.UNLIMITED)
    val connections = CopyOnWriteArrayList<DefaultWebSocketServerSession>()

    @Volatile
    var answerPings = true

    class Command(val session: DefaultWebSocketServerSession, val message: JsonObject) {
        val type = message.getValue("type").jsonPrimitive.content
        val id = message.getValue("id").jsonPrimitive.content.toLong()

        suspend fun reply(json: String) = session.send(Frame.Text("""{"id":$id,$json}"""))
        suspend fun succeed(result: String = "null") = reply(""""type":"result","success":true,"result":$result""")
        suspend fun event(event: String) = reply(""""type":"event","event":$event""")
    }

    private val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
        install(WebSockets)
        routing { webSocket(path) { serve() } }
    }.start()

    val url: String = "http://127.0.0.1:" + runBlocking { server.engine.resolvedConnectors().first().port }

    private suspend fun DefaultWebSocketServerSession.serve() {
        connections += this
        send(Frame.Text("""{"type":"auth_required"}"""))
        val auth = readJson() ?: return
        if (auth["access_token"]?.jsonPrimitive?.content != token) {
            send(
                Frame.Text(
                    buildJsonObject {
                        put("type", "auth_invalid")
                        put("message", "Invalid access token")
                    }.toString(),
                ),
            )
            close()
            return
        }
        send(Frame.Text("""{"type":"auth_ok"}"""))
        while (true) {
            val command = Command(this, readJson() ?: return)
            if (command.type == "ping") {
                if (answerPings) command.reply(""""type":"pong"""")
            }
            received.send(command)
        }
    }

    private suspend fun DefaultWebSocketServerSession.readJson(): JsonObject? {
        for (frame in incoming) {
            if (frame is Frame.Text) return Json.parseToJsonElement(frame.readText()).jsonObject
        }
        return null
    }

    /** The next command of [type], skipping others. */
    suspend fun next(type: String): Command {
        while (true) {
            val command = received.receive()
            if (command.type == type) return command
        }
    }

    override fun close() {
        server.stop(gracePeriodMillis = 0, timeoutMillis = 500)
    }
}
