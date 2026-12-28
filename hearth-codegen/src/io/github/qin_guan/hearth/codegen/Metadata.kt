package io.github.qin_guan.hearth.codegen

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/** The inferred Kotlin shape of an attribute value. */
internal sealed interface AttributeType {
    /** Only nulls or empty lists seen so far. */
    data object Unknown : AttributeType
    data object Text : AttributeType
    data object Integer : AttributeType
    data object Decimal : AttributeType
    data object Bool : AttributeType

    /** Objects, or values of differing types. */
    data object Json : AttributeType
    data class ListOf(val element: AttributeType) : AttributeType

    /** The narrowest type holding values of both. */
    operator fun plus(other: AttributeType): AttributeType = when {
        this == other || other == Unknown -> this
        this == Unknown -> other
        this is ListOf && other is ListOf -> ListOf(element + other.element)
        setOf(this, other) == setOf(Integer, Decimal) -> Decimal
        else -> Json
    }

    fun encode(): String = when (this) {
        Unknown -> "unknown"
        Text -> "string"
        Integer -> "long"
        Decimal -> "double"
        Bool -> "boolean"
        Json -> "json"
        is ListOf -> "list<${element.encode()}>"
    }

    companion object {
        fun decode(text: String): AttributeType = when (text) {
            "unknown" -> Unknown
            "string" -> Text
            "long" -> Integer
            "double" -> Decimal
            "boolean" -> Bool
            else -> if (text.startsWith("list<") && text.endsWith(">")) {
                ListOf(decode(text.removePrefix("list<").removeSuffix(">")))
            } else {
                Json
            }
        }

        fun of(value: JsonElement): AttributeType = when (value) {
            JsonNull -> Unknown
            is JsonObject -> Json
            // A null inside a list cannot go into a List of non-null elements.
            is JsonArray -> ListOf(
                if (JsonNull in value) Json else value.fold(Unknown as AttributeType) { type, it -> type + of(it) },
            )

            is JsonPrimitive -> when {
                value.isString -> Text
                value.content == "true" || value.content == "false" -> Bool
                value.content.toLongOrNull() != null -> Integer
                else -> Decimal
            }
        }
    }
}

/** One attribute: the Kotlin property name it was given, and its type. */
@Serializable
internal data class AttributeMetadata(val name: String, val type: String)

/** What is known about the entities sharing one attribute class. */
@Serializable
internal data class GroupMetadata(
    val domain: String,
    /** Numeric entities get their own classes, e.g. numeric and text sensors. */
    val numeric: Boolean = false,
    /** Attribute name in Home Assistant to what was inferred. */
    val attributes: Map<String, AttributeMetadata> = emptyMap(),
)

/**
 * Everything inferred from the states, optionally persisted between runs so that
 * attributes Home Assistant only reports sometimes (the brightness of a light that is
 * on) are not lost when regenerating while they are absent.
 */
@Serializable
internal data class Metadata(
    val groups: List<GroupMetadata> = emptyList(),
    /** Ids of numeric entities, so that one that is unavailable keeps its class. */
    val numericEntities: Set<String> = emptySet(),
) {
    fun group(domain: String, numeric: Boolean): GroupMetadata =
        groups.firstOrNull { it.domain == domain && it.numeric == numeric } ?: GroupMetadata(domain, numeric)

    fun write(file: File) {
        file.absoluteFile.parentFile?.mkdirs()
        file.writeText(format.encodeToString(serializer(), this) + "\n")
    }

    companion object {
        private val format = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
        }

        fun read(file: File): Metadata = try {
            if (file.exists()) format.decodeFromString(serializer(), file.readText()) else Metadata()
        } catch (e: SerializationException) {
            throw SnapshotException("${file.path} is not a hearth-codegen metadata file: ${e.message}")
        }

        /** [previous], widened with what [entities] show now. */
        fun infer(entities: List<EntitySnapshot>, previous: Metadata = Metadata()): Metadata {
            val present = entities.mapTo(HashSet()) { it.entityId }
            val numericNow = entities.filter { it.isNumeric(previous) }.mapTo(HashSet()) { it.entityId }
            val grouped = entities.groupBy { it.domain to (it.entityId in numericNow) }
            val keys = grouped.keys + previous.groups.map { it.domain to it.numeric }
            val groups = keys.sortedWith(compareBy({ it.first }, { it.second })).map { (domain, numeric) ->
                merge(previous.group(domain, numeric), grouped[domain to numeric].orEmpty())
            }
            // Entities that are gone are forgotten.
            return Metadata(groups, numericNow.intersect(present).toSortedSet())
        }

        private fun merge(previous: GroupMetadata, entities: List<EntitySnapshot>): GroupMetadata {
            val current = mutableMapOf("friendly_name" to (AttributeType.Text as AttributeType))
            for (entity in entities) {
                for ((key, value) in entity.attributes) {
                    current.merge(key, AttributeType.of(value)) { a, b -> a + b }
                }
            }
            // Names given in earlier runs stay, so that regenerating does not rename properties.
            val names = Names(previous.attributes.values.map { it.name })
            // friendly_name comes first so that no look-alike takes its name.
            val keys = (previous.attributes.keys + current.keys).sortedWith(
                compareBy<String>({ it != "friendly_name" }, { it }),
            )
            val attributes = keys.associateWith { key ->
                val old = previous.attributes[key]
                val type = (old?.let { AttributeType.decode(it.type) } ?: AttributeType.Unknown) +
                    (current[key] ?: AttributeType.Unknown)
                AttributeMetadata(old?.name ?: names.claim(key.toCamelCase()), type.encode())
            }
            return previous.copy(attributes = attributes)
        }

        private val numericDomains = setOf("number", "input_number", "counter")
        private val textDeviceClasses = setOf("date", "enum", "timestamp")

        private fun EntitySnapshot.isNumeric(previous: Metadata): Boolean {
            if (domain in numericDomains) return true
            if (domain != "sensor") return false
            val deviceClass = attributes.string("device_class")
            if ("unit_of_measurement" in attributes || "state_class" in attributes) return true
            if (deviceClass != null) return deviceClass !in textDeviceClasses
            return (state == "unavailable" || state == "unknown") && entityId in previous.numericEntities
        }
    }
}
