package io.github.qin_guan.hearth.app

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.HearthDsl
import io.github.qin_guan.hearth.entity.BinarySensorEntity
import io.github.qin_guan.hearth.entity.ClimateEntity
import io.github.qin_guan.hearth.entity.Entity
import io.github.qin_guan.hearth.entity.LightEntity
import io.github.qin_guan.hearth.entity.SensorEntity
import io.github.qin_guan.hearth.entity.SwitchEntity
import io.github.qin_guan.hearth.event.Event
import io.github.qin_guan.hearth.json.EmptyJsonObject
import io.github.qin_guan.hearth.json.putIfNotNull
import io.github.qin_guan.hearth.protocol.Target
import io.github.qin_guan.hearth.scheduler.Scheduler
import io.github.qin_guan.hearth.state.StateStore
import io.github.qin_guan.hearth.trigger.TriggerFiring
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import kotlin.time.Duration

/**
 * One running automation app, and the receiver of its `app { }` block.
 *
 * It is a [CoroutineScope]: everything launched into it, including schedules, is
 * cancelled when the app is disabled or Hearth stops. An exception escaping one
 * coroutine is logged with the app name and leaves its siblings running.
 */
@HearthDsl
public class HearthApp internal constructor(
    /** The name the app was registered with. */
    public val name: String,
    /** The owning Hearth instance, e.g. to construct generated `Entities(hearth)`. */
    public val hearth: Hearth,
    scope: CoroutineScope,
) : CoroutineScope by scope {

    /** Schedules bound to this app's lifetime. */
    public val schedule: Scheduler =
        Scheduler(hearth.states, scope, hearth.clock, hearth.timeZone)

    /** Live mirror of every entity state. */
    public val states: StateStore get() = hearth.states

    public fun entity(entityId: String): Entity = Entity(entityId, hearth)
    public fun light(entityId: String): LightEntity = LightEntity(entityId, hearth)
    public fun switch(entityId: String): SwitchEntity = SwitchEntity(entityId, hearth)
    public fun binarySensor(entityId: String): BinarySensorEntity = BinarySensorEntity(entityId, hearth)
    public fun sensor(entityId: String): SensorEntity = SensorEntity(entityId, hearth)
    public fun climate(entityId: String): ClimateEntity = ClimateEntity(entityId, hearth)

    /** @see Hearth.callService */
    public suspend fun callService(
        domain: String,
        service: String,
        data: JsonObject = EmptyJsonObject,
        target: Target? = null,
    ): Unit = hearth.callService(domain, service, data, target)

    /** @see Hearth.fireEvent */
    public suspend fun fireEvent(eventType: String, data: JsonObject = EmptyJsonObject): Unit = hearth.fireEvent(eventType, data)

    /** @see Hearth.events */
    public fun events(eventType: String? = null): Flow<Event> = hearth.events(eventType)

    /** @see Hearth.onTrigger */
    public fun onTrigger(trigger: JsonObject): Flow<TriggerFiring> = hearth.onTrigger(trigger)

    /** @see Hearth.onTrigger */
    public fun onTrigger(triggers: JsonArray): Flow<TriggerFiring> = hearth.onTrigger(triggers)

    /** Sends a message through the `notify.notify` service. */
    public suspend fun notify(message: String, title: String? = null) {
        callService(
            "notify",
            "notify",
            buildJsonObject {
                put("message", message)
                putIfNotNull("title", title)
            },
        )
    }

    private val stopHooks = mutableListOf<suspend () -> Unit>()

    /**
     * Runs [block] when this run of the app ends: it is disabled, Hearth stops, its
     * startup fails or (with `restartAppsOnReconnect`) the connection drops.
     *
     * By then the app's coroutines and schedules are cancelled, so don't launch from
     * [block]. Hooks run one at a time, last registered first, each limited to the
     * builder's `stopTimeout`. A failing hook is logged and does not stop the others.
     */
    public fun onStop(block: suspend () -> Unit) {
        synchronized(stopHooks) { stopHooks += block }
    }

    /** Must be called from a non-cancellable context. */
    internal suspend fun runStopHooks(timeout: Duration) {
        val hooks = synchronized(stopHooks) { stopHooks.asReversed().toList().also { stopHooks.clear() } }
        for (hook in hooks) {
            try {
                withTimeout(timeout) { hook() }
            } catch (e: TimeoutCancellationException) {
                log.warn("A stop hook of app '{}' did not finish within {}", name, timeout, e)
            } catch (e: Exception) {
                log.error("A stop hook of app '{}' failed", name, e)
            }
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(HearthApp::class.java)
    }
}
