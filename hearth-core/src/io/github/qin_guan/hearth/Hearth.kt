package io.github.qin_guan.hearth

import io.github.qin_guan.hearth.api.HaRestClient
import io.github.qin_guan.hearth.api.config
import io.github.qin_guan.hearth.app.AppDefinition
import io.github.qin_guan.hearth.app.AppManager
import io.github.qin_guan.hearth.app.AppSettings
import io.github.qin_guan.hearth.app.AppState
import io.github.qin_guan.hearth.app.toggleEntityId
import io.github.qin_guan.hearth.connection.HaConnection
import io.github.qin_guan.hearth.event.Event
import io.github.qin_guan.hearth.event.decodeEvents
import io.github.qin_guan.hearth.json.EmptyJsonObject
import io.github.qin_guan.hearth.json.HaJson
import io.github.qin_guan.hearth.protocol.HaAuthenticationException
import io.github.qin_guan.hearth.protocol.HaException
import io.github.qin_guan.hearth.protocol.Target
import io.github.qin_guan.hearth.registry.HaRegistry
import io.github.qin_guan.hearth.state.StateStore
import io.github.qin_guan.hearth.transport.HaTransport
import io.github.qin_guan.hearth.trigger.TriggerFiring
import io.github.qin_guan.hearth.trigger.decodeTriggerFirings
import io.github.qin_guan.hearth.trigger.triggerPayload
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.time.DateTimeException
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** The root object: owns the connection, the state store, and all apps. Create one with [hearth]. */
public class Hearth internal constructor(
    config: HearthConfig,
    apps: List<AppDefinition>,
    internal val appSettings: AppSettings,
    customTransport: HaTransport?,
    dispatcher: CoroutineDispatcher,
    internal val clock: Clock,
    private val configuredTimeZone: ZoneId?,
) {
    private val rootScope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineName("hearth"))

    /** Apps live under their own job so they can be torn down while the connection is still up. */
    private val appScope = CoroutineScope(rootScope.coroutineContext + SupervisorJob(rootScope.coroutineContext.job))
    private val started = AtomicBoolean()
    private val appManager = AppManager(apps, appSettings)

    /**
     * The zone in which schedules interpret times of day: the builder's `timeZone`, or
     * else the one configured in Home Assistant, which [start] reads before starting apps.
     * Before that, and if Home Assistant cannot say, it is the JVM's zone.
     */
    public var timeZone: ZoneId = configuredTimeZone ?: ZoneId.systemDefault()
        private set

    /** What each registered app is doing, by name. */
    public val appStates: StateFlow<Map<String, AppState>> get() = appManager.states

    /** What the last start of the app named [appName] threw, or null if it did not fail. */
    public fun appFailure(appName: String): Throwable? = appManager.failure(appName)

    /** The link to Home Assistant, usable for raw commands Hearth does not wrap. */
    public val connection: HaTransport = customTransport ?: HaConnection(config, rootScope)

    /** Live mirror of every entity state. */
    public val states: StateStore = StateStore(connection)

    /** Areas, floors, labels, devices and entity registrations. */
    public val registry: HaRegistry = HaRegistry(connection)

    /** Home Assistant's REST API. */
    public val rest: HaRestClient = HaRestClient(config)

    /**
     * Connects, waits for the first state sync, loads the registries and (unless the
     * builder sets one) Home Assistant's time zone, and starts every registered app.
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
            registry.start(rootScope)
            if (configuredTimeZone == null) timeZone = homeAssistantTimeZone()
        } catch (e: Throwable) {
            stop()
            throw e
        }
        appManager.start(this, appScope)
    }

    /** Home Assistant's `time_zone`, or the JVM's zone if it cannot be read. */
    private suspend fun homeAssistantTimeZone(): ZoneId {
        val fallback = ZoneId.systemDefault()
        val problem = try {
            val name = withTimeoutOrNull(CONFIG_TIMEOUT) { config() }?.timeZone
            if (name != null) return ZoneId.of(name)
            "it did not report one"
        } catch (e: HaException) {
            e.message
        } catch (e: DateTimeException) {
            e.message
        }
        log.warn("Could not get Home Assistant's time zone ({}); schedules use {}", problem, fallback)
        return fallback
    }

    /**
     * Starts everything and blocks the calling thread until [stop] is called, the thread
     * is interrupted, or the connection fails permanently, in which case the cause is thrown.
     */
    public fun run(): Unit = runBlocking {
        // So that apps' stop hooks also run when the process is terminated.
        val shutdownHook = Thread { runBlocking { this@Hearth.stop() } }
        Runtime.getRuntime().addShutdownHook(shutdownHook)
        try {
            coroutineScope {
                val session = launch {
                    start()
                    connection.awaitFailure()
                }
                // A stop() from elsewhere ends the session, even if it is still starting.
                rootScope.coroutineContext.job.invokeOnCompletion { session.cancel() }
            }
        } finally {
            stop()
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook)
            } catch (_: IllegalStateException) {
                // The JVM is already shutting down, so the hook is running.
            }
        }
    }

    /**
     * Stops all apps, running their stop hooks while the connection is still up, then
     * closes the connection. Do not call it from inside an app, which it waits for.
     */
    public suspend fun stop(): Unit = withContext(NonCancellable) {
        appScope.coroutineContext.job.cancelAndJoin()
        connection.close()
        rest.close()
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
        connection.command("call_service", serviceCall(domain, service, data, target))
    }

    /**
     * Calls a service that returns data, such as `weather.get_forecasts` or
     * `calendar.get_events`, and returns that data ([JsonNull] if there is none).
     * Home Assistant rejects the call for services that do not support responses;
     * use [callService] for those.
     *
     * @see callServiceForResponseAs
     */
    public suspend fun callServiceForResponse(
        domain: String,
        service: String,
        data: JsonObject = EmptyJsonObject,
        target: Target? = null,
    ): JsonElement {
        val payload = serviceCall(domain, service, data, target, returnResponse = true)
        val result = connection.command("call_service", payload)
        return (result as? JsonObject)?.get("response") ?: JsonNull
    }

    private fun serviceCall(
        domain: String,
        service: String,
        data: JsonObject,
        target: Target?,
        returnResponse: Boolean = false,
    ): JsonObject = buildJsonObject {
        put("domain", domain)
        put("service", service)
        if (data.isNotEmpty()) put("service_data", data)
        if (target != null) put("target", HaJson.encodeToJsonElement(Target.serializer(), target))
        if (returnResponse) put("return_response", true)
    }

    /** Fires a custom event on the Home Assistant event bus. */
    public suspend fun fireEvent(eventType: String, data: JsonObject = EmptyJsonObject) {
        connection.command(
            "fire_event",
            buildJsonObject {
                put("event_type", eventType)
                if (data.isNotEmpty()) put("event_data", data)
            },
        )
    }

    /**
     * Events from the Home Assistant bus. Omit [eventType] to receive every event.
     * The subscription exists only while collected.
     *
     * @see io.github.qin_guan.hearth.event.dataAs
     */
    public fun events(eventType: String? = null): Flow<Event> = connection.subscribe(
        "subscribe_events",
        buildJsonObject {
            if (eventType != null) put("event_type", eventType)
        },
    ).decodeEvents()

    /**
     * Firings of a native Home Assistant trigger (`subscribe_trigger`). Debounce, `for:`
     * durations, templates and zones are evaluated by HA. The subscription exists only
     * while collected. Requires an admin token.
     *
     * @see io.github.qin_guan.hearth.trigger.Triggers
     */
    public fun onTrigger(trigger: JsonObject): Flow<TriggerFiring> = subscribeTrigger(trigger)

    /** Like [onTrigger], firing when any of [triggers] matches. */
    public fun onTrigger(triggers: JsonArray): Flow<TriggerFiring> = subscribeTrigger(triggers)

    private fun subscribeTrigger(trigger: JsonElement): Flow<TriggerFiring> = connection.subscribe("subscribe_trigger", triggerPayload(trigger)).decodeTriggerFirings()

    private companion object {
        val log = LoggerFactory.getLogger(Hearth::class.java)
        val CONFIG_TIMEOUT = 30.seconds
    }
}
