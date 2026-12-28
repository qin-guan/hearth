package dev.hearth

import dev.hearth.connection.HaConnection
import dev.hearth.entity.BinarySensorEntity
import dev.hearth.entity.ClimateEntity
import dev.hearth.entity.Entity
import dev.hearth.entity.LightEntity
import dev.hearth.entity.SensorEntity
import dev.hearth.entity.SwitchEntity
import dev.hearth.protocol.Target
import dev.hearth.scheduler.Scheduler
import dev.hearth.state.StateStore
import dev.hearth.trigger.asTriggerPayload
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

/** Connection settings for a Home Assistant instance. */
public data class HearthConfig(
    /** Base URL, e.g. "http://homeassistant.local:8123". */
    val url: String,
    /** A long-lived access token from your HA profile page. */
    val token: String,
) {
    internal val websocketUrl: String =
        url.replaceFirst("http://", "ws://")
            .replaceFirst("https://", "wss://")
            .trimEnd('/') + "/api/websocket"
}

/**
 * The root object: owns the connection, the state store, and all apps.
 *
 * ```kotlin
 * fun main() = hearth {
 *     url = "http://homeassistant.local:8123"
 *     token = System.getenv("HA_TOKEN")
 *
 *     app("motion-lights") {
 *         entity("binary_sensor.hallway_motion").stateChanges()
 *             .turnedOn()
 *             .onEach { light("light.hallway").turnOn(brightness = 200) }
 *             .launchIn(this)
 *     }
 * }.run()
 * ```
 */
public class Hearth internal constructor(
    private val config: HearthConfig,
    private val appDefinitions: List<AppDefinition>,
) {
    private val log = LoggerFactory.getLogger(Hearth::class.java)
    private val rootScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineName("hearth"))

    public val connection: HaConnection = HaConnection(config, rootScope)
    public val states: StateStore = StateStore(connection, rootScope)
    public val scheduler: Scheduler = Scheduler(this, rootScope)

    private val runningApps = java.util.concurrent.CopyOnWriteArrayList<HearthApp>()

    /** Connects, waits for the first state sync, and starts every registered app. */
    public suspend fun start() {
        states.initialize()
        connection.start()
        connection.connected.first { it }
        states.awaitReady()
        log.info("Hearth connected; supervising {} app(s)", appDefinitions.size)
        for (definition in appDefinitions) {
            rootScope.launch { superviseApp(definition) }
        }
    }

    /** The `input_boolean` entity that enables/disables the app named [appName]. */
    public fun appToggleEntityId(appName: String): String {
        val slug = appName.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
        return "input_boolean.hearth_$slug"
    }

    /**
     * NetDaemon-style per-app enable switch. Ensures the toggle helper exists,
     * then starts/stops the app whenever it flips. A missing or unknown toggle
     * counts as enabled so apps still run on tokens without admin rights.
     */
    private suspend fun superviseApp(definition: AppDefinition) {
        val toggleId = appToggleEntityId(definition.name)
        ensureToggle(toggleId, definition.name)
        var app: HearthApp? = null
        states.stateFlow(toggleId)
            .map { it?.state != "off" }
            .distinctUntilChanged()
            .collect { enabled ->
                if (enabled && app == null) {
                    app = startApp(definition)
                } else if (!enabled) {
                    app?.let {
                        log.info("App '{}' disabled via {}; stopping", definition.name, toggleId)
                        it.scope.coroutineContext[Job]?.cancelAndJoin()
                        runningApps -= it
                    }
                    app = null
                }
            }
    }

    private suspend fun ensureToggle(toggleId: String, appName: String) {
        if (states.current(toggleId) != null) return
        try {
            connection.command("input_boolean/create", buildJsonObject {
                put("name", toggleId.removePrefix("input_boolean."))
            })
            // New helpers start "off"; default a freshly created app to enabled.
            callService("input_boolean", "turn_on", target = Target.entities(toggleId))
            withTimeoutOrNull(5.seconds) {
                states.stateFlow(toggleId).first { it?.state == "on" }
            }
            log.info("Created toggle {} for app '{}'", toggleId, appName)
        } catch (e: Exception) {
            log.warn(
                "Could not create toggle {} for app '{}' ({}); app will run unconditionally",
                toggleId, appName, e.message,
            )
        }
    }

    private fun startApp(definition: AppDefinition): HearthApp {
        val appScope = CoroutineScope(
            SupervisorJob(rootScope.coroutineContext[Job]) +
                Dispatchers.Default + CoroutineName("app:${definition.name}"),
        )
        val app = HearthApp(definition.name, this, appScope)
        runningApps += app
        appScope.launch {
            try {
                definition.block(app)
                log.info("App '{}' started", definition.name)
            } catch (e: Exception) {
                log.error("App '{}' failed during startup", definition.name, e)
            }
        }
        return app
    }

    /** Starts everything and blocks the calling thread until cancelled. */
    public fun run(): Unit = runBlocking {
        start()
        awaitCancellation()
    }

    public suspend fun stop() {
        runningApps.forEach { it.scope.coroutineContext[Job]?.cancelAndJoin() }
        rootScope.coroutineContext[Job]?.cancelAndJoin()
    }

    /** Calls any Home Assistant service with an optional rich target. */
    public suspend fun callService(
        domain: String,
        service: String,
        data: JsonObject = JsonObject(emptyMap()),
        target: Target? = null,
    ): JsonObject = connection.command("call_service", buildJsonObject {
        put("domain", domain)
        put("service", service)
        if (data.isNotEmpty()) put("service_data", data)
        target?.let {
            put("target", Json.encodeToJsonElement(Target.serializer(), it))
        }
    })

    /** Fires a custom event on the HA event bus. */
    public suspend fun fireEvent(eventType: String, data: JsonObject = JsonObject(emptyMap())) {
        connection.command("fire_event", buildJsonObject {
            put("event_type", eventType)
            if (data.isNotEmpty()) put("event_data", data)
        })
    }

    /** Subscribes to any HA event type as a raw JSON flow. */
    public suspend fun events(eventType: String): Flow<JsonObject> =
        connection.subscribe(
            "subscribe_events",
            buildJsonObject { put("event_type", eventType) },
        ).events

    /**
     * Subscribes using Home Assistant's native trigger engine
     * (`subscribe_trigger`). Debounce, `for:` durations, templates and zone
     * logic are evaluated server-side; we just receive the firings.
     */
    public suspend fun subscribeTrigger(trigger: JsonObject): Flow<JsonObject> =
        connection.subscribe("subscribe_trigger", trigger.asTriggerPayload()).events

    public suspend fun subscribeTrigger(triggers: JsonArray): Flow<JsonObject> =
        connection.subscribe("subscribe_trigger", triggers.asTriggerPayload()).events
}

internal class AppDefinition(
    val name: String,
    val block: suspend HearthApp.() -> Unit,
)

/**
 * One automation app. It is a [CoroutineScope]: launch your collectors into
 * it and they'll be supervised and torn down together.
 */
public class HearthApp internal constructor(
    public val name: String,
    public val hearth: Hearth,
    internal val scope: CoroutineScope,
) : CoroutineScope by scope {

    public val schedule: Scheduler get() = hearth.scheduler

    public fun entity(entityId: String): Entity = Entity(entityId, hearth)
    public fun light(entityId: String): LightEntity = LightEntity(entityId, hearth)
    public fun switch(entityId: String): SwitchEntity = SwitchEntity(entityId, hearth)
    public fun binarySensor(entityId: String): BinarySensorEntity =
        BinarySensorEntity(entityId, hearth)
    public fun sensor(entityId: String): SensorEntity = SensorEntity(entityId, hearth)
    public fun climate(entityId: String): ClimateEntity = ClimateEntity(entityId, hearth)

    public suspend fun onTrigger(trigger: JsonObject): Flow<JsonObject> =
        hearth.subscribeTrigger(trigger)

    public suspend fun notify(message: String, title: String? = null) {
        hearth.callService("notify", "notify", buildJsonObject {
            put("message", message)
            title?.let { put("title", it) }
        })
    }
}

/** Builder entry point. */
public class HearthBuilder internal constructor() {
    public var url: String = "http://homeassistant.local:8123"
    public var token: String = ""

    internal val apps = mutableListOf<AppDefinition>()

    /** Registers an automation app. */
    public fun app(name: String, block: suspend HearthApp.() -> Unit) {
        apps += AppDefinition(name, block)
    }

    internal fun build(): Hearth {
        require(token.isNotBlank()) { "A Home Assistant long-lived access token is required" }
        return Hearth(HearthConfig(url, token), apps.toList())
    }
}

/** Creates a configured [Hearth] instance. Call [Hearth.run] to start it. */
public fun hearth(configure: HearthBuilder.() -> Unit): Hearth =
    HearthBuilder().apply(configure).build()
