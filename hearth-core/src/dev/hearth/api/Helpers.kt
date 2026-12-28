package dev.hearth.api

import dev.hearth.Hearth
import dev.hearth.json.EmptyJsonObject
import dev.hearth.json.putIfNotNull
import dev.hearth.json.string
import dev.hearth.protocol.HaCommandException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// UI helpers ("input_*" entities). Creating, updating and deleting them needs an admin token.

/** The helper domains Hearth can manage. */
public enum class HelperType(public val domain: String) {
    InputBoolean("input_boolean"),
    InputNumber("input_number"),
    InputText("input_text"),
    InputSelect("input_select"),
    InputButton("input_button"),
}

/** A stored helper. */
public data class Helper(
    val type: HelperType,
    /** Storage id, derived from the name the helper was created with. */
    val id: String,
    val name: String,
    /** The full stored configuration. */
    val config: JsonObject = EmptyJsonObject,
) {
    /**
     * The entity id Home Assistant assigns by default. It differs if the user renamed the
     * entity or the id was already taken.
     */
    val defaultEntityId: String get() = "${type.domain}.$id"
}

public enum class NumberMode(internal val wireName: String) { Box("box"), Slider("slider") }

public enum class TextMode(internal val wireName: String) { Text("text"), Password("password") }

public suspend fun Hearth.createInputBoolean(name: String, icon: String? = null, initial: Boolean? = null): Helper =
    createHelper(HelperType.InputBoolean, name, icon) {
        if (initial != null) put("initial", initial)
    }

public suspend fun Hearth.createInputNumber(
    name: String,
    min: Double,
    max: Double,
    step: Double? = null,
    initial: Double? = null,
    unitOfMeasurement: String? = null,
    mode: NumberMode? = null,
    icon: String? = null,
): Helper = createHelper(HelperType.InputNumber, name, icon) {
    put("min", min)
    put("max", max)
    putIfNotNull("step", step)
    putIfNotNull("initial", initial)
    putIfNotNull("unit_of_measurement", unitOfMeasurement)
    putIfNotNull("mode", mode?.wireName)
}

public suspend fun Hearth.createInputText(
    name: String,
    minLength: Int? = null,
    maxLength: Int? = null,
    initial: String? = null,
    pattern: String? = null,
    mode: TextMode? = null,
    icon: String? = null,
): Helper = createHelper(HelperType.InputText, name, icon) {
    putIfNotNull("min", minLength)
    putIfNotNull("max", maxLength)
    putIfNotNull("initial", initial)
    putIfNotNull("pattern", pattern)
    putIfNotNull("mode", mode?.wireName)
}

public suspend fun Hearth.createInputSelect(
    name: String,
    options: List<String>,
    initial: String? = null,
    icon: String? = null,
): Helper = createHelper(HelperType.InputSelect, name, icon) {
    put("options", JsonArray(options.map(::JsonPrimitive)))
    putIfNotNull("initial", initial)
}

public suspend fun Hearth.createInputButton(name: String, icon: String? = null): Helper =
    createHelper(HelperType.InputButton, name, icon) {}

/** The stored helpers of [type]. Helpers defined in YAML are not included. */
public suspend fun Hearth.helpers(type: HelperType): List<Helper> {
    val command = "${type.domain}/list"
    val result = connection.command(command) as? JsonArray ?: throw unexpected(command)
    return result.map { toHelper(type, it, command) }
}

/**
 * Replaces the configuration of a helper. [config] takes Home Assistant's field names and
 * must include all required ones, such as `name`.
 */
public suspend fun Hearth.updateHelper(type: HelperType, id: String, config: JsonObject): Helper {
    val command = "${type.domain}/update"
    val payload = JsonObject(config + ("${type.domain}_id" to JsonPrimitive(id)))
    return toHelper(type, connection.command(command, payload), command)
}

public suspend fun Hearth.deleteHelper(type: HelperType, id: String) {
    connection.command("${type.domain}/delete", buildJsonObject { put("${type.domain}_id", id) })
}

public suspend fun Hearth.deleteHelper(helper: Helper): Unit = deleteHelper(helper.type, helper.id)

private suspend fun Hearth.createHelper(
    type: HelperType,
    name: String,
    icon: String?,
    fields: JsonObjectBuilder.() -> Unit,
): Helper {
    val command = "${type.domain}/create"
    val payload = buildJsonObject {
        put("name", name)
        putIfNotNull("icon", icon)
        fields()
    }
    return toHelper(type, connection.command(command, payload), command)
}

private fun toHelper(type: HelperType, element: JsonElement, command: String): Helper {
    val item = element as? JsonObject ?: throw unexpected(command)
    val id = item.string("id") ?: throw unexpected(command)
    return Helper(type, id, item.string("name") ?: id, item)
}

private fun unexpected(command: String) =
    HaCommandException("invalid_response", "Unexpected result of '$command'")
