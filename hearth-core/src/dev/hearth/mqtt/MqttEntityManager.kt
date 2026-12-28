package dev.hearth.mqtt

import dev.hearth.Hearth
import dev.hearth.json.EmptyJsonObject
import dev.hearth.json.HaJson
import dev.hearth.json.obj
import dev.hearth.json.putIfNotNull
import dev.hearth.json.string
import dev.hearth.trigger.triggerPayload
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/**
 * Creates and drives real Home Assistant entities through
 * [MQTT discovery](https://www.home-assistant.io/integrations/mqtt/#mqtt-discovery).
 * Unlike states written through the REST API, they are registered entities that can be
 * edited in the UI and survive restarts.
 *
 * No MQTT client is involved: messages are published with the `mqtt.publish` service and
 * commands arrive through an `mqtt` trigger. Home Assistant's MQTT integration must be
 * set up, and the access token needs admin rights to receive commands.
 *
 * Entity ids are `domain.object_id`, where the domain is an MQTT platform such as
 * `sensor`, `binary_sensor`, `switch` or `button`. Topics are
 * `{discoveryPrefix}/{domain}/{object_id}/{config|state|attributes|availability|set}`.
 *
 * @param discoveryPrefix Must match the discovery prefix of the MQTT integration.
 */
public class MqttEntityManager(
    private val hearth: Hearth,
    discoveryPrefix: String = "homeassistant",
) {
    private val prefix = discoveryPrefix.trimEnd('/')

    /** Options given to [create], for the availability payloads. */
    private val created = ConcurrentHashMap<String, MqttEntityOptions>()

    /**
     * Creates the entity, or updates its configuration if it exists.
     *
     * @param additionalConfig Further discovery keys, such as `icon` or
     *   `unit_of_measurement`. They override the generated ones.
     */
    public suspend fun create(
        entityId: String,
        options: MqttEntityOptions = MqttEntityOptions(),
        additionalConfig: JsonObject = EmptyJsonObject,
    ) {
        val topics = topics(entityId)
        val config = buildJsonObject {
            put("name", options.name ?: topics.objectId)
            putIfNotNull("device_class", options.deviceClass)
            put("unique_id", options.uniqueId ?: topics.config.replace('/', '_'))
            put("default_entity_id", entityId)
            put("command_topic", topics.command)
            put("state_topic", topics.state)
            put("json_attributes_topic", topics.attributes)
            if (options.availability) put("availability_topic", topics.availability)
            putIfNotNull("payload_available", options.payloadAvailable)
            putIfNotNull("payload_not_available", options.payloadNotAvailable)
            putIfNotNull("payload_on", options.payloadOn)
            putIfNotNull("payload_off", options.payloadOff)
            options.device?.let { put("device", HaJson.encodeToJsonElement(MqttDevice.serializer(), it)) }
            additionalConfig.forEach { (key, value) -> put(key, value) }
        }
        created[entityId] = options
        publish(topics.config, config.toString(), retain = options.persist)
    }

    /** Removes the entity and clears its retained messages. */
    public suspend fun remove(entityId: String) {
        val topics = topics(entityId)
        // An empty retained message deletes the retained one.
        listOf(topics.config, topics.state, topics.attributes, topics.availability)
            .forEach { publish(it, "", retain = true) }
        created -= entityId
    }

    /** Publishes the entity's state. */
    public suspend fun setState(entityId: String, state: String): Unit =
        publish(topics(entityId).state, state, retain = true)

    /** Replaces the entity's extra attributes. */
    public suspend fun setAttributes(entityId: String, attributes: JsonObject): Unit =
        publish(topics(entityId).attributes, attributes.toString(), retain = true)

    /** Like [setAttributes], from any `@Serializable` value that encodes to a JSON object. */
    public suspend inline fun <reified T> setAttributes(entityId: String, attributes: T) {
        setAttributes(entityId, attributesJson.encodeToJsonElement(attributes).jsonObject)
    }

    /**
     * Marks the entity available or unavailable, using the payloads given to [create].
     * Has an effect only if it was created with [MqttEntityOptions.availability].
     */
    public suspend fun setAvailability(entityId: String, available: Boolean) {
        val options = created[entityId]
        val payload = if (available) {
            options?.payloadAvailable ?: "online"
        } else {
            options?.payloadNotAvailable ?: "offline"
        }
        publish(topics(entityId).availability, payload, retain = true)
    }

    /**
     * Payloads Home Assistant sends to the entity's command topic, for example `ON` when
     * a switch is turned on. The entity's state does not change until you report it with
     * [setState]. The subscription exists only while collected.
     */
    public fun commands(entityId: String): Flow<String> {
        val trigger = buildJsonObject {
            put("platform", "mqtt")
            put("topic", topics(entityId).command)
        }
        return hearth.connection.subscribe("subscribe_trigger", triggerPayload(trigger))
            .mapNotNull { it.obj("variables")?.obj("trigger")?.string("payload") }
    }

    private suspend fun publish(topic: String, payload: String, retain: Boolean) {
        hearth.callService("mqtt", "publish", buildJsonObject {
            put("topic", topic)
            put("payload", payload)
            put("retain", retain)
            put("qos", 0)
        })
    }

    private class Topics(prefix: String, domain: String, val objectId: String) {
        private val root = "$prefix/$domain/$objectId"
        val config = "$root/config"
        val state = "$root/state"
        val attributes = "$root/attributes"
        val availability = "$root/availability"
        val command = "$root/set"
    }

    private fun topics(entityId: String): Topics {
        val match = requireNotNull(ENTITY_ID.matchEntire(entityId)) {
            "Expected an entity id like 'sensor.my_value', was '$entityId'"
        }
        val (domain, objectId) = match.destructured
        return Topics(prefix, domain, objectId)
    }

    @PublishedApi
    internal companion object {
        private val ENTITY_ID = Regex("([a-z0-9_]+)\\.([A-Za-z0-9_-]+)")

        @PublishedApi
        internal val attributesJson: Json = Json { encodeDefaults = true }
    }
}
