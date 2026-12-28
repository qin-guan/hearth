package dev.hearth

import dev.hearth.app.AppDefinition
import dev.hearth.app.AppManager
import dev.hearth.app.AppSettings
import dev.hearth.app.AppState
import dev.hearth.app.toggleEntityId
import dev.hearth.connection.HaConnection
import dev.hearth.json.EmptyJsonObject
import dev.hearth.json.HaJson
import dev.hearth.protocol.HaAuthenticationException
import dev.hearth.protocol.Target
import dev.hearth.state.StateStore
import dev.hearth.transport.HaTransport
import dev.hearth.trigger.triggerPayload
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Clock

/** The root object: owns the connection, the state store, and all apps. Create one with [hearth]. */
public class Hearth internal constructor(
    config: HearthConfig,
    apps: List<AppDefinition>,
    internal val appSettings: AppSettings,
    customTransport: HaTransport?,
    dispatcher: CoroutineDispatcher,
    internal val clock: Clock,
    internal val timeZone: ZoneId,
) {
    private val rootScope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineName("hearth"))

    /** Apps live under their own job so they can be torn down while the connection is still up. */
    private val appScope = CoroutineScope(rootScope.coroutineContext + SupervisorJob(rootScope.coroutineContext.job))
    private val started = AtomicBoolean()
    private val appManager = AppManager(apps, appSettings)

    /** What each registered app is doing, by name. */
    public val appStates: StateFlow<Map<String, AppState>> get() = appManager.states

    /** What the last start of the app named [appName] threw, or null if it did not fail. */
    public fun appFailure(appName: String): Throwable? = appManager.failure(appName)

    /** The link to Home Assistant, usable for raw commands Hearth does not wrap. */
    public val connection: HaTransport = customTransport ?: HaConnection(config, rootScope)

    /** Live mirror of every entity state. */
    public val states: StateStore = StateStore(connection)

    /**
     * Connects, waits for the first state sync, and starts every registered app.
     *
     * @throws HaAuthenticationException if Home Assistant rejects the access token.
     *   Hearth does not retry, to avoid getting the host IP-banned.
     */
    public suspend fun start() {
        check(started.compareAndSet(false, true)) { "Hearth can only be started once" }
        try {
            states.start(rootScope)
            connection.connect()
            states.awaitReady()
        } catch (e: Throwable) {
            stop()
            throw e
        }
        appManager.start(this, appScope)
    }

    /**
     * Starts everything and blocks the calling thread until interrupted or until the
     * connection fails permanently, in which case the cause is thrown.
     */
    public fun run(): Unit = runBlocking {
        // So that apps' stop hooks also run when the process is terminated.
        val shutdownHook = Thread { runBlocking { this@Hearth.stop() } }
        Runtime.getRuntime().addShutdownHook(shutdownHook)
        try {
            start()
            connection.awaitFailure()
        } finally {
            stop()
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook)
            } catch (_: IllegalStateException) {
                // The JVM is already shutting down, so the hook is running.
            }
        }
    }

    /** Stops all apps, then closes the connection. */
    public suspend fun stop(): Unit = withContext(NonCancellable) {
        appScope.coroutineContext.job.cancelAndJoin()
        connection.close()
        rootScope.coroutineContext.job.cancelAndJoin()
    }

    /** The `input_boolean` entity that enables or disables the app named [appName]. */
    public fun appToggleEntityId(appName: String): String = toggleEntityId(appName, appSettings.environment)

    /** Calls any Home Assistant service, optionally with a rich [target]. */
    public suspend fun callService(
        domain: String,
        service: String,
        data: JsonObject = EmptyJsonObject,
        target: Target? = null,
    ) {
        connection.command("call_service", buildJsonObject {
            put("domain", domain)
            put("service", service)
            if (data.isNotEmpty()) put("service_data", data)
            if (target != null) put("target", HaJson.encodeToJsonElement(Target.serializer(), target))
        })
    }

    /** Fires a custom event on the Home Assistant event bus. */
    public suspend fun fireEvent(eventType: String, data: JsonObject = EmptyJsonObject) {
        connection.command("fire_event", buildJsonObject {
            put("event_type", eventType)
            if (data.isNotEmpty()) put("event_data", data)
        })
    }

    /**
     * Events from the Home Assistant bus, as raw JSON (`event_type`, `data`, ...).
     * Omit [eventType] to receive every event. The subscription exists only while collected.
     */
    public fun events(eventType: String? = null): Flow<JsonObject> =
        connection.subscribe("subscribe_events", buildJsonObject {
            if (eventType != null) put("event_type", eventType)
        })

    /**
     * Firings of a native Home Assistant trigger (`subscribe_trigger`). Debounce, `for:`
     * durations, templates and zones are evaluated by HA. The subscription exists only
     * while collected. Requires an admin token.
     *
     * @see dev.hearth.trigger.Triggers
     */
    public fun onTrigger(trigger: JsonObject): Flow<JsonObject> = subscribeTrigger(trigger)

    /** Like [onTrigger], firing when any of [triggers] matches. */
    public fun onTrigger(triggers: JsonArray): Flow<JsonObject> = subscribeTrigger(triggers)

    private fun subscribeTrigger(trigger: JsonElement): Flow<JsonObject> =
        connection.subscribe("subscribe_trigger", triggerPayload(trigger))
}
