package dev.hearth.trigger

import dev.hearth.json.putIfNotNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration

/**
 * Builders for Home Assistant's native trigger syntax, used with `onTrigger`. Anything
 * expressible as a YAML automation trigger works; HA evaluates it server-side and only
 * the firings are sent to Hearth.
 */
public object Triggers {

    /** `state` trigger, optionally requiring the state to be [heldFor] some time. */
    public fun state(
        entityId: String,
        to: String? = null,
        from: String? = null,
        heldFor: Duration? = null,
    ): JsonObject = trigger("state") {
        put("entity_id", entityId)
        putIfNotNull("to", to)
        putIfNotNull("from", from)
        putHeldFor(heldFor)
    }

    /** `numeric_state` trigger. */
    public fun numericState(
        entityId: String,
        above: Double? = null,
        below: Double? = null,
        heldFor: Duration? = null,
    ): JsonObject = trigger("numeric_state") {
        put("entity_id", entityId)
        putIfNotNull("above", above)
        putIfNotNull("below", below)
        putHeldFor(heldFor)
    }

    /** `template` trigger: full Jinja2, evaluated by HA. */
    public fun template(valueTemplate: String): JsonObject = trigger("template") {
        put("value_template", valueTemplate)
    }

    /** `time` trigger, e.g. at `07:30:00`. */
    public fun time(at: String): JsonObject = trigger("time") {
        put("at", at)
    }

    /** `zone` enter/leave trigger. */
    public fun zone(entityId: String, zone: String, event: String = "enter"): JsonObject = trigger("zone") {
        put("entity_id", entityId)
        put("zone", zone)
        put("event", event)
    }

    /** Combines triggers, firing when any of them matches. */
    public fun anyOf(vararg triggers: JsonObject): JsonArray = JsonArray(triggers.toList())

    private fun trigger(platform: String, fields: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        put("platform", platform)
        fields()
    }

    private fun JsonObjectBuilder.putHeldFor(duration: Duration?) {
        if (duration != null) putJsonObject("for") { put("seconds", duration.inWholeSeconds) }
    }
}

/** The payload of a `subscribe_trigger` command. */
internal fun triggerPayload(trigger: JsonElement): JsonObject = buildJsonObject { put("trigger", trigger) }
