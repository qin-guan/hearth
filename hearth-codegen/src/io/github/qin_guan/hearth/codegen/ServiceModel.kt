package io.github.qin_guan.hearth.codegen

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** The Kotlin type of one service field value, from its selector. */
internal enum class ValueKind { Text, Integer, Decimal, Bool, Date, Time, DateTime, RgbColor, Json }

/** A service field as a future function parameter. */
internal data class Field(
    val name: String,
    val kind: ValueKind,
    val multiple: Boolean,
    val required: Boolean,
    val documentation: String?,
)

internal enum class Response { None, Optional, Only }

/** One service of one domain, reduced to what code generation needs. */
internal data class Service(
    val domain: String,
    val name: String,
    val description: String?,
    val fields: List<Field>,
    val takesTarget: Boolean,
    /** Entity domains named by the target's entity filters. */
    val targetDomains: Set<String>,
    val response: Response,
) {
    /**
     * Whether entities of [entityDomain] get a method for this service: the target names
     * their domain, or names no domain at all and the service is their own domain's.
     * The latter rule keeps catch-alls such as `homeassistant.turn_on` off every entity.
     */
    fun appliesTo(entityDomain: String): Boolean = takesTarget &&
        if (targetDomains.isEmpty()) domain == entityDomain else entityDomain in targetDomains
}

internal fun parseService(domain: String, name: String, definition: JsonObject): Service {
    val target = definition["target"] as? JsonObject
    val response = definition["response"] as? JsonObject
    return Service(
        domain = domain,
        name = name,
        description = definition.string("description"),
        fields = parseFields(definition["fields"] as? JsonObject ?: JsonObject(emptyMap()))
            .distinctBy { it.name },
        takesTarget = target != null,
        targetDomains = target?.get("entity").asList()
            .flatMap { (it as? JsonObject)?.get("domain").asList() }
            .mapNotNullTo(sortedSetOf()) { (it as? JsonPrimitive)?.contentOrNull },
        response = when {
            response == null -> Response.None
            (response["optional"] as? JsonPrimitive)?.booleanOrNull == true -> Response.Optional
            else -> Response.Only
        },
    )
}

/** Home Assistant writes many lists as a bare value when there is only one. */
private fun JsonElement?.asList(): List<JsonElement> = when (this) {
    null -> emptyList()
    is JsonArray -> this
    else -> listOf(this)
}

/** Fields, with those in collapsible sections such as `advanced_fields` lifted out. */
private fun parseFields(fields: JsonObject): List<Field> = fields.flatMap { (name, raw) ->
    val field = raw as? JsonObject ?: JsonObject(emptyMap())
    val nested = field["fields"] as? JsonObject
    if (nested != null) parseFields(nested) else listOf(parseField(name, field))
}

private fun parseField(name: String, field: JsonObject): Field {
    val selector = (field["selector"] as? JsonObject)?.entries?.firstOrNull()
    val options = selector?.value as? JsonObject ?: JsonObject(emptyMap())
    val kind = when (selector?.key) {
        "number" -> if (options.isFractional()) ValueKind.Decimal else ValueKind.Integer

        "color_temp" -> ValueKind.Integer

        "boolean" -> ValueKind.Bool

        "constant" -> if ((options["value"] as? JsonPrimitive)?.booleanOrNull != null) ValueKind.Bool else ValueKind.Text

        "date" -> ValueKind.Date

        "time" -> ValueKind.Time

        "datetime" -> ValueKind.DateTime

        "color_rgb" -> ValueKind.RgbColor

        "text", "select", "entity", "device", "area", "floor", "label", "theme", "icon", "template",
        "addon", "config_entry", "conversation_agent", "attribute", "state", "language", "country",
        -> ValueKind.Text

        else -> ValueKind.Json
    }
    val choices = options["options"].asList().mapNotNull {
        when (it) {
            is JsonPrimitive -> it.contentOrNull
            is JsonObject -> it.string("value")
            else -> null
        }
    }
    val documentation = listOfNotNull(
        field.string("description")?.takeIf { it.isNotBlank() } ?: field.string("name"),
        choices.takeIf { it.isNotEmpty() }?.let { "Options: ${it.joinToString()}." },
    ).joinToString(" ").ifBlank { null }
    return Field(
        name = name,
        kind = kind,
        multiple = (options["multiple"] as? JsonPrimitive)?.booleanOrNull == true && kind != ValueKind.Json,
        required = (field["required"] as? JsonPrimitive)?.booleanOrNull == true,
        documentation = documentation,
    )
}

private fun JsonObject.isFractional(): Boolean {
    if ((get("step") as? JsonPrimitive)?.contentOrNull == "any") return true
    return listOf("step", "min", "max").any { key ->
        val number = (get(key) as? JsonPrimitive)?.doubleOrNull
        number != null && number % 1.0 != 0.0
    }
}
