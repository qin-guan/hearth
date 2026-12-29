package io.github.qin_guan.hearth.trigger

import io.github.qin_guan.hearth.json.HaJson
import io.github.qin_guan.hearth.json.obj
import io.github.qin_guan.hearth.json.string
import io.github.qin_guan.hearth.protocol.Context
import io.github.qin_guan.hearth.protocol.EntityState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory

/**
 * One firing of a trigger, built from the `variables.trigger` object Home Assistant
 * sends. Which properties are set depends on the trigger's kind; everything else it
 * sent (MQTT `payload`, webhook `json`, a trigger's `event`, ...) is in [raw].
 */
public data class TriggerFiring(
    /** The kind of trigger that fired, e.g. `state` or `time_pattern`. */
    val platform: String,
    /** The entity that fired a state, numeric state or zone trigger. */
    val entityId: String? = null,
    /** The state before the change, for triggers driven by a state change. */
    val fromState: EntityState? = null,
    /** The state after the change, for triggers driven by a state change. */
    val toState: EntityState? = null,
    /** Home Assistant's human readable description. */
    val description: String? = null,
    /** The context of whatever caused the firing. */
    val context: Context? = null,
    /** The complete trigger object. */
    val raw: JsonObject,
)

private val log = LoggerFactory.getLogger(TriggerFiring::class.java)

/** Decodes `subscribe_trigger` payloads. */
internal fun Flow<JsonObject>.decodeTriggerFirings(): Flow<TriggerFiring> = mapNotNull { payload ->
    val trigger = payload.obj("variables")?.obj("trigger")
    if (trigger == null) {
        log.warn("Ignoring trigger event without trigger variables")
        return@mapNotNull null
    }
    TriggerFiring(
        platform = trigger.string("platform").orEmpty(),
        entityId = trigger.string("entity_id"),
        fromState = trigger.decode("from_state", EntityState.serializer()),
        toState = trigger.decode("to_state", EntityState.serializer()),
        description = trigger.string("description"),
        context = payload.decode("context", Context.serializer()),
        raw = trigger,
    )
}

/** The object under [key], or null if it is absent or unreadable. */
private fun <T> JsonObject.decode(key: String, deserializer: DeserializationStrategy<T>): T? {
    val element = obj(key) ?: return null
    return try {
        HaJson.decodeFromJsonElement(deserializer, element)
    } catch (e: IllegalArgumentException) {
        log.warn("Ignoring unreadable trigger field '{}': {}", key, e.message)
        null
    }
}
