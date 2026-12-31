@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.mqtt

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MqttEntityManagerTest {
    private val fake = FakeHaTransport()

    private fun published(): List<Triple<String, String, Boolean>> = fake.serviceCalls()
        .filter { it["domain"]?.jsonPrimitive?.content == "mqtt" }
        .map { call ->
            assertEquals("publish", call.getValue("service").jsonPrimitive.content)
            val data = call.getValue("service_data") as JsonObject
            assertEquals("0", data.getValue("qos").jsonPrimitive.content)
            Triple(
                data.getValue("topic").jsonPrimitive.content,
                data.getValue("payload").jsonPrimitive.content,
                data.getValue("retain").jsonPrimitive.content.toBoolean(),
            )
        }

    @Test
    fun `create publishes a retained discovery payload`() = runTest {
        withHearth(fake) { hearth ->
            MqttEntityManager(hearth).create("sensor.answer")

            val (topic, payload, retain) = published().single()
            assertEquals("homeassistant/sensor/answer/config", topic)
            assertEquals(
                """{"name":"answer","unique_id":"homeassistant_sensor_answer_config",""" +
                    """"default_entity_id":"sensor.answer","command_topic":"homeassistant/sensor/answer/set",""" +
                    """"state_topic":"homeassistant/sensor/answer/state",""" +
                    """"json_attributes_topic":"homeassistant/sensor/answer/attributes"}""",
                payload,
            )
            assertEquals(true, retain)
        }
    }

    @Test
    fun `options, device and additional config are included`() = runTest {
        withHearth(fake) { hearth ->
            MqttEntityManager(hearth, discoveryPrefix = "ha/").create(
                "switch.pump",
                MqttEntityOptions(
                    name = "Pump",
                    deviceClass = "outlet",
                    uniqueId = "pump-1",
                    payloadAvailable = "up",
                    payloadNotAvailable = "down",
                    payloadOn = "1",
                    payloadOff = "0",
                    persist = false,
                    device = MqttDevice(listOf("garden"), name = "Garden", softwareVersion = "2"),
                ),
                additionalConfig = buildJsonObject {
                    put("icon", "mdi:water")
                    put("name", "Override")
                },
            )

            val (topic, payload, retain) = published().single()
            assertEquals("ha/switch/pump/config", topic)
            assertEquals(
                """{"name":"Override","device_class":"outlet","unique_id":"pump-1",""" +
                    """"default_entity_id":"switch.pump","command_topic":"ha/switch/pump/set",""" +
                    """"state_topic":"ha/switch/pump/state","json_attributes_topic":"ha/switch/pump/attributes",""" +
                    """"availability_topic":"ha/switch/pump/availability","payload_available":"up",""" +
                    """"payload_not_available":"down","payload_on":"1","payload_off":"0",""" +
                    """"device":{"identifiers":["garden"],"name":"Garden","sw_version":"2"},"icon":"mdi:water"}""",
                payload,
            )
            assertEquals(false, retain)
        }
    }

    @Serializable
    private data class Attributes(val count: Int = 3, val label: String)

    @Test
    fun `state, attributes, availability and removal`() = runTest {
        withHearth(fake) { hearth ->
            val mqtt = MqttEntityManager(hearth)
            mqtt.setState("sensor.a", "42")
            mqtt.setAttributes("sensor.a", buildJsonObject { put("unit", "W") })
            mqtt.setAttributes("sensor.a", Attributes(label = "x"))
            mqtt.setAvailability("sensor.a", true)
            mqtt.setAvailability("sensor.a", false)
            mqtt.create("sensor.b", MqttEntityOptions(payloadAvailable = "yes", payloadNotAvailable = "no"))
            mqtt.setAvailability("sensor.b", true)
            mqtt.setAvailability("sensor.b", false)
            mqtt.remove("sensor.a")

            val root = "homeassistant/sensor/a"
            val messages = published().filterNot { it.first.endsWith("b/config") }
            assertEquals(
                listOf(
                    Triple("$root/state", "42", true),
                    Triple("$root/attributes", """{"unit":"W"}""", true),
                    Triple("$root/attributes", """{"count":3,"label":"x"}""", true),
                    Triple("$root/availability", "online", true),
                    Triple("$root/availability", "offline", true),
                    Triple("homeassistant/sensor/b/availability", "yes", true),
                    Triple("homeassistant/sensor/b/availability", "no", true),
                    Triple("$root/config", "", true),
                    Triple("$root/state", "", true),
                    Triple("$root/attributes", "", true),
                    Triple("$root/availability", "", true),
                ),
                messages,
            )
        }
    }

    @Test
    fun `commands are decoded from an mqtt trigger`() = runTest {
        withHearth(fake) { hearth ->
            val received = mutableListOf<String>()
            val job = launch { MqttEntityManager(hearth).commands("switch.pump").toList(received) }
            runCurrent()

            assertEquals(
                """{"trigger":{"platform":"mqtt","topic":"homeassistant/switch/pump/set"}}""",
                fake.subscriptionPayload("subscribe_trigger").toString(),
            )
            fake.emit(
                "subscribe_trigger",
                buildJsonObject {
                    putJsonObject("variables") { putJsonObject("trigger") { put("payload", "ON") } }
                },
            )
            fake.emit("subscribe_trigger", buildJsonObject { put("context", JsonNull) })
            runCurrent()

            assertEquals(listOf("ON"), received)
            job.cancel()
        }
    }

    @Test
    fun `malformed entity ids are rejected`() = runTest {
        withHearth(fake) { hearth ->
            val mqtt = MqttEntityManager(hearth)
            listOf("sensor", "sensor.", "sensor.a/b", "sensor.a.b", "sensor.#").forEach {
                assertFailsWith<IllegalArgumentException>(it) { mqtt.setState(it, "1") }
            }
        }
    }
}
