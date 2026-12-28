package dev.hearth

import dev.hearth.app.AppDefinition
import dev.hearth.app.HearthApp
import dev.hearth.transport.HaTransport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.time.ZoneId
import kotlin.time.Clock

/** Configures a [Hearth] instance; see [hearth]. */
@HearthDsl
public class HearthBuilder internal constructor() {
    /** Base URL of Home Assistant. */
    public var url: String = "http://homeassistant.local:8123"

    /** Long-lived access token. Required unless a custom [transport] is set. */
    public var token: String = ""

    /** @see HearthConfig.websocketPath */
    public var websocketPath: String = "/api/websocket"

    /** @see HearthConfig.insecureTls */
    public var insecureTls: Boolean = false

    /** Time source used by schedules. */
    public var clock: Clock = Clock.System

    /** Zone in which schedule times of day are interpreted. Defaults to the JVM's zone. */
    public var timeZone: ZoneId = ZoneId.systemDefault()

    /** Replaces the WebSocket connection, e.g. with an in-memory fake Home Assistant. */
    @HearthInternalApi
    public var transport: HaTransport? = null

    /** Dispatcher that runs apps and internal coroutines. */
    @HearthInternalApi
    public var dispatcher: CoroutineDispatcher = Dispatchers.Default

    private val apps = mutableListOf<AppDefinition>()

    /**
     * Registers an automation app. [name] identifies the app in logs and determines
     * its enable toggle (see [Hearth.appToggleEntityId]), so it must be unique.
     */
    public fun app(name: String, block: suspend HearthApp.() -> Unit) {
        require(name.isNotBlank()) { "App name must not be blank" }
        require(apps.none { it.name == name }) { "An app named '$name' is already registered" }
        apps += AppDefinition(name, block)
    }

    @OptIn(HearthInternalApi::class)
    internal fun build(): Hearth {
        require(transport != null || token.isNotBlank()) {
            "A Home Assistant long-lived access token is required"
        }
        return Hearth(
            config = HearthConfig(url, token, websocketPath, insecureTls),
            apps = apps.toList(),
            customTransport = transport,
            dispatcher = dispatcher,
            clock = clock,
            timeZone = timeZone,
        )
    }
}

/**
 * Creates a configured [Hearth] instance. Call [Hearth.run] to start it.
 *
 * ```kotlin
 * fun main() = hearth {
 *     url = "http://homeassistant.local:8123"
 *     token = System.getenv("HA_TOKEN")
 *
 *     app("motion-lights") {
 *         binarySensor("binary_sensor.hallway_motion").stateChanges()
 *             .turnedOn()
 *             .onEach { light("light.hallway").turnOn(brightness = 200) }
 *             .launchIn(this)
 *     }
 * }.run()
 * ```
 */
public fun hearth(configure: HearthBuilder.() -> Unit): Hearth =
    HearthBuilder().apply(configure).build()
