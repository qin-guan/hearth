package io.github.qin_guan.hearth.api

import io.github.qin_guan.hearth.Hearth
import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.json.string
import io.github.qin_guan.hearth.protocol.HaCommandException
import io.github.qin_guan.hearth.protocol.HaConnectionException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

private val log = LoggerFactory.getLogger("io.github.qin_guan.hearth.api.Templates")

private val DEFAULT_RENDER_TIMEOUT = 10.seconds

/** Extra time allowed for the reply beyond Home Assistant's own render limit. */
private val REPLY_GRACE = 5.seconds

/**
 * Renders a Jinja [template] on Home Assistant and returns the result. Non-string
 * results (numbers, lists, ...) are returned as JSON text.
 *
 * @param timeout how long Home Assistant may spend rendering; 10 seconds are allowed
 *   for the reply if omitted.
 * @throws HaCommandException if the template is invalid or fails to render.
 * @throws HaConnectionException if no result arrives in time.
 */
public suspend fun Hearth.renderTemplate(
    template: String,
    variables: JsonObject? = null,
    timeout: Duration? = null,
): String {
    val limit = timeout?.plus(REPLY_GRACE) ?: DEFAULT_RENDER_TIMEOUT
    return withTimeoutOrNull(limit) {
        renderEvents(template, variables, timeout)
            .mapNotNull { event -> event.renderedOrNull { throw HaCommandException("template_error", it) } }
            .first()
    } ?: throw HaConnectionException("No template result within $limit")
}

/**
 * The value of a Jinja [template], emitted now and again whenever an entity it uses
 * changes. The subscription exists only while collected. A render error after
 * subscribing is logged and skipped, since the template may recover; an invalid
 * template makes the flow throw [HaCommandException].
 */
public fun Hearth.templateFlow(template: String, variables: JsonObject? = null): Flow<String> =
    renderEvents(template, variables, timeout = null).mapNotNull { event ->
        event.renderedOrNull { log.warn("Template failed to render: {}", it) }
    }

/** @see Hearth.renderTemplate */
public suspend fun HearthApp.renderTemplate(
    template: String,
    variables: JsonObject? = null,
    timeout: Duration? = null,
): String = hearth.renderTemplate(template, variables, timeout)

/** @see Hearth.templateFlow */
public fun HearthApp.templateFlow(template: String, variables: JsonObject? = null): Flow<String> =
    hearth.templateFlow(template, variables)

private fun Hearth.renderEvents(template: String, variables: JsonObject?, timeout: Duration?): Flow<JsonObject> =
    connection.subscribe("render_template", buildJsonObject {
        put("template", template)
        // Without this Home Assistant stays silent about render errors.
        put("report_errors", true)
        if (variables != null) put("variables", variables)
        if (timeout != null) put("timeout", timeout.toDouble(DurationUnit.SECONDS))
    })

/** The result carried by a `render_template` event; errors go to [onError], warnings are logged. */
private inline fun JsonObject.renderedOrNull(onError: (String) -> Unit): String? {
    val result = get("result")
    if (result != null) return if (result is JsonPrimitive) result.content else result.toString()
    val error = string("error") ?: return null
    if (string("level") == "WARNING") log.warn("Template warning: {}", error) else onError(error)
    return null
}
