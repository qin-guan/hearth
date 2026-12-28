package dev.hearth

import dev.hearth.api.HaRestClient
import dev.hearth.app.AppDefinition
import dev.hearth.app.AppSupervisor
import dev.hearth.app.toggleEntityId
import dev.hearth.connection.HaConnection
import dev.hearth.event.Event
import dev.hearth.event.decodeEvents
import dev.hearth.json.EmptyJsonObject
import dev.hearth.json.HaJson
import dev.hearth.protocol.HaAuthenticationException
import dev.hearth.protocol.Target
import dev.hearth.registry.HaRegistry
import dev.hearth.state.StateStore
import dev.hearth.transport.HaTransport
import dev.hearth.trigger.TriggerFiring
import dev.hearth.trigger.decodeTriggerFirings
import dev.hearth.trigger.triggerPayload
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Clock

/** The root object: owns the connection, the state store, and all apps. Create one with [hearth]. */
public class Hearth internal constructor(
    config: HearthConfig,
    private val apps: List<AppDefinition>,
    customTransport: HaTransport?,
    dispatcher: CoroutineDispatcher,
    internal val clock: Clock,
    internal val timeZone: ZoneId,
) {
    private val log = LoggerFactory.getLogger(Hearth::class.java)
    private val rootScope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineName("hearth"))

    /** Apps live under their own job so they can be torn down while the connection is still up. */
    private val appScope = CoroutineScope(rootScope.coroutineContext + SupervisorJob(rootScope.coroutineContext.job))
    private val started = AtomicBoolean()

    /** The link to Home Assistant, usable for raw commands Hearth does not wrap. */
    public val connection: HaTransport = customTransport ?: HaConnection(config, rootScope)

    /** Live mirror of every entity state. */
    public val states: StateStore = StateStore(connection)

    /** Areas, floors, labels, devices and entity registrations. */
    public val registry: HaRegistry = HaRegistry(connection)

    /** Home Assistant's REST API. */
    public val rest: HaRestClient = HaRestClient(config)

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
            registry.start(rootScope)
        } catch (e: Throwable) {
            stop()
            throw e
        }
        log.info("Hearth connected; supervising {} app(s)", apps.size)
        apps.forEach { definition ->
            appScope.launch { AppSupervisor(this@Hearth, definition).supervise() }
        }
    }

    /**
     * Starts everything and blocks the calling thread until interrupted or until the
     * connection fails permanently, in which case the cause is thrown.
     */
    public fun run(): Unit = runBlocking {
        try {
            start()
            connection.awaitFailure()
        } finally {
            stop()
        }
    }

    /** Stops all apps, then closes the connection. */
    public suspend fun stop(): Unit = withContext(NonCancellable) {
        appScope.coroutineContext.job.cancelAndJoin()
        connection.close()
        rest.close()
        rootScope.coroutineContext.job.cancelAndJoin()
    }

    /** The `input_boolean` entity that enables or disables the app named [appName]. */
    public fun appToggleEntityId(appName: String): String = toggleEntityId(appName)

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
        connection.command("fire_event", buildJsonObject {
            put("event_type", eventType)
            if (data.isNotEmpty()) put("event_data", data)
        })
    }

    /**
     * Events from the Home Assistant bus. Omit [eventType] to receive every event.
     * The subscription exists only while collected.
     *
     * @see dev.hearth.event.dataAs
     */
    public fun events(eventType: String? = null): Flow<Event> =
        connection.subscribe("subscribe_events", buildJsonObject {
            if (eventType != null) put("event_type", eventType)
        }).decodeEvents()

    /**
     * Firings of a native Home Assistant trigger (`subscribe_trigger`). Debounce, `for:`
     * durations, templates and zones are evaluated by HA. The subscription exists only
     * while collected. Requires an admin token.
     *
     * @see dev.hearth.trigger.Triggers
     */
    public fun onTrigger(trigger: JsonObject): Flow<TriggerFiring> = subscribeTrigger(trigger)

    /** Like [onTrigger], firing when any of [triggers] matches. */
    public fun onTrigger(triggers: JsonArray): Flow<TriggerFiring> = subscribeTrigger(triggers)

    private fun subscribeTrigger(trigger: JsonElement): Flow<TriggerFiring> =
        connection.subscribe("subscribe_trigger", triggerPayload(trigger)).decodeTriggerFirings()
}
