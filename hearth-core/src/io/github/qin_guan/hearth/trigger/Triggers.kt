package io.github.qin_guan.hearth.trigger

import io.github.qin_guan.hearth.json.putIfNotNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration

/**
 * Builders for Home Assistant's native trigger syntax, used with `onTrigger`. Anything
 * expressible as a YAML automation trigger works; HA evaluates it server-side and only
 * the firings are sent to Hearth.
 *
 * The trigger kind is sent as `platform`. Current Home Assistant documents it as
 * `trigger` but accepts both, and only `platform` also works before 2024.10.
 */
public object Triggers {

    /** When a [sun] trigger fires. */
    public enum class SunEvent(internal val wireName: String) {
        Sunrise("sunrise"),
        Sunset("sunset"),
    }

    /** When a [homeassistant] trigger fires. */
    public enum class LifecycleEvent(internal val wireName: String) {
        Start("start"),
        Shutdown("shutdown"),
    }

    /**
     * `state` trigger, optionally requiring the state to be [heldFor] some time. With
     * [attribute], [to], [from], [notTo] and [notFrom] match that attribute instead of
     * the state. [to] excludes [notTo], and [from] excludes [notFrom].
     */
    public fun state(
        entityId: String,
        to: String? = null,
        from: String? = null,
        heldFor: Duration? = null,
        attribute: String? = null,
        notTo: List<String> = emptyList(),
        notFrom: List<String> = emptyList(),
    ): JsonObject = stateTrigger(JsonPrimitive(entityId), to, from, heldFor, attribute, notTo, notFrom)

    /** `state` trigger watching any of [entityIds]; see the single-entity overload. */
    public fun state(
        entityIds: List<String>,
        to: String? = null,
        from: String? = null,
        heldFor: Duration? = null,
        attribute: String? = null,
        notTo: List<String> = emptyList(),
        notFrom: List<String> = emptyList(),
    ): JsonObject {
        require(entityIds.isNotEmpty()) { "A state trigger needs at least one entity" }
        return stateTrigger(entityIds.toJsonArray(), to, from, heldFor, attribute, notTo, notFrom)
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

    /**
     * `time_pattern` trigger. Each part is a number, `*`, or `/n` for every n-th, e.g.
     * `timePattern(minutes = "/5")`. Units smaller than the largest one given default to 0.
     */
    public fun timePattern(
        hours: String? = null,
        minutes: String? = null,
        seconds: String? = null,
    ): JsonObject {
        require(hours != null || minutes != null || seconds != null) {
            "A time pattern needs hours, minutes or seconds"
        }
        return trigger("time_pattern") {
            putIfNotNull("hours", hours)
            putIfNotNull("minutes", minutes)
            putIfNotNull("seconds", seconds)
        }
    }

    /** `event` trigger, optionally matching only events whose data contains [data]. */
    public fun event(type: String, data: JsonObject? = null): JsonObject = trigger("event") {
        put("event_type", type)
        if (data != null) put("event_data", data)
    }

    /**
     * `mqtt` trigger, optionally matching one [payload]. The message arrives in
     * [TriggerFiring.raw] under `payload`.
     */
    public fun mqtt(topic: String, payload: String? = null): JsonObject = trigger("mqtt") {
        put("topic", topic)
        putIfNotNull("payload", payload)
    }

    /** `sun` trigger; a negative [offset] fires before the event. */
    public fun sun(event: SunEvent, offset: Duration? = null): JsonObject = trigger("sun") {
        put("event", event.wireName)
        if (offset != null) put("offset", offset.toOffsetString())
    }

    /** `homeassistant` start or shutdown trigger. */
    public fun homeassistant(event: LifecycleEvent): JsonObject = trigger("homeassistant") {
        put("event", event.wireName)
    }

    /**
     * `webhook` trigger. Left unset, [allowedMethods] and [localOnly] use Home
     * Assistant's defaults (`POST` and `PUT`, local network only).
     */
    public fun webhook(
        id: String,
        allowedMethods: List<String> = emptyList(),
        localOnly: Boolean? = null,
    ): JsonObject = trigger("webhook") {
        put("webhook_id", id)
        if (allowedMethods.isNotEmpty()) put("allowed_methods", allowedMethods.toJsonArray())
        if (localOnly != null) put("local_only", localOnly)
    }

    /** `zone` enter/leave trigger. */
    public fun zone(entityId: String, zone: String, event: String = "enter"): JsonObject = trigger("zone") {
        put("entity_id", entityId)
        put("zone", zone)
        put("event", event)
    }

    /** Combines triggers, firing when any of them matches. */
    public fun anyOf(vararg triggers: JsonObject): JsonArray = JsonArray(triggers.toList())

    private fun stateTrigger(
        entityId: JsonElement,
        to: String?,
        from: String?,
        heldFor: Duration?,
        attribute: String?,
        notTo: List<String>,
        notFrom: List<String>,
    ): JsonObject {
        require(to == null || notTo.isEmpty()) { "Use either 'to' or 'notTo'" }
        require(from == null || notFrom.isEmpty()) { "Use either 'from' or 'notFrom'" }
        return trigger("state") {
            put("entity_id", entityId)
            putIfNotNull("attribute", attribute)
            putIfNotNull("to", to)
            putIfNotNull("from", from)
            if (notTo.isNotEmpty()) put("not_to", notTo.toJsonArray())
            if (notFrom.isNotEmpty()) put("not_from", notFrom.toJsonArray())
            putHeldFor(heldFor)
        }
    }

    private fun trigger(platform: String, fields: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        put("platform", platform)
        fields()
    }

    private fun JsonObjectBuilder.putHeldFor(duration: Duration?) {
        if (duration != null) putJsonObject("for") { put("seconds", duration.inWholeSeconds) }
    }

    private fun List<String>.toJsonArray(): JsonArray = JsonArray(map(::JsonPrimitive))

    /** Home Assistant's `[-]HH:MM:SS` time period syntax. */
    private fun Duration.toOffsetString(): String {
        val sign = if (isNegative()) "-" else ""
        return absoluteValue.toComponents { hours, minutes, seconds, _ ->
            "%s%02d:%02d:%02d".format(sign, hours, minutes, seconds)
        }
    }
}

/** The payload of a `subscribe_trigger` command. */
internal fun triggerPayload(trigger: JsonElement): JsonObject = buildJsonObject { put("trigger", trigger) }
