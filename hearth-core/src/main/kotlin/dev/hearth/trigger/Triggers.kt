package dev.hearth.trigger

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration

/**
 * Builders for Home Assistant's native trigger syntax, used with
 * `Hearth.subscribeTrigger`. Anything expressible as a YAML automation
 * trigger works here — HA evaluates it server-side (debounce, `for:`
 * durations, templates, zones) and only fires matching events at us.
 */
public object Triggers {

    /** `platform: state` trigger, optionally requiring the state be held [heldFor]. */
    public fun state(
        entityId: String,
        to: String? = null,
        from: String? = null,
        heldFor: Duration? = null,
    ): JsonObject = buildJsonObject {
        put("platform", "state")
        put("entity_id", entityId)
        to?.let { put("to", it) }
        from?.let { put("from", it) }
        heldFor?.let { put("for", buildJsonObject { put("seconds", it.inWholeSeconds) }) }
    }

    /** `platform: numeric_state` trigger. */
    public fun numericState(
        entityId: String,
        above: Double? = null,
        below: Double? = null,
        heldFor: Duration? = null,
    ): JsonObject = buildJsonObject {
        put("platform", "numeric_state")
        put("entity_id", entityId)
        above?.let { put("above", it) }
        below?.let { put("below", it) }
        heldFor?.let { put("for", buildJsonObject { put("seconds", it.inWholeSeconds) }) }
    }

    /** `platform: template` trigger — full Jinja2, evaluated by HA. */
    public fun template(valueTemplate: String): JsonObject = buildJsonObject {
        put("platform", "template")
        put("value_template", valueTemplate)
    }

    /** `platform: time` trigger (e.g. "07:30:00"). */
    public fun time(at: String): JsonObject = buildJsonObject {
        put("platform", "time")
        put("at", at)
    }

    /** `platform: zone` enter/leave trigger. */
    public fun zone(entityId: String, zone: String, event: String = "enter"): JsonObject =
        buildJsonObject {
            put("platform", "zone")
            put("entity_id", entityId)
            put("zone", zone)
            put("event", event)
        }

    /** Combine multiple triggers (fires when any matches). */
    public fun anyOf(vararg triggers: JsonObject): JsonArray = JsonArray(triggers.toList())
}

internal fun JsonObject.asTriggerPayload(): JsonObject = buildJsonObject {
    put("trigger", this@asTriggerPayload)
}

internal fun JsonArray.asTriggerPayload(): JsonObject = buildJsonObject {
    put("trigger", this@asTriggerPayload)
}
