@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.test

import io.github.qin_guan.hearth.protocol.HaCommandException
import io.github.qin_guan.hearth.protocol.HaConnectionException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class FakeHomeAssistantTest {
    private val ha = FakeHomeAssistant()

    private fun serviceCall(domain: String, service: String, entityId: String, returnResponse: Boolean = false) =
        buildJsonObject {
            put("domain", domain)
            put("service", service)
            putJsonObject("service_data") { put("entity_id", entityId) }
            if (returnResponse) put("return_response", true)
        }

    @Test
    fun `unknown commands and subscriptions fail`() = runTest {
        assertEquals("unknown_command", assertFailsWith<HaCommandException> { ha.command("nope") }.code)
        assertFailsWith<HaCommandException> { ha.subscribe("nope").first() }
        ha.disconnect()
        assertFailsWith<HaConnectionException> { ha.command("ping") }
    }

    @Test
    fun `services are only simulated on request, except for toggles`() = runTest {
        ha.setState("switch.a", "off")
        ha.setState("input_boolean.a", "off")
        ha.command("call_service", serviceCall("switch", "turn_on", "switch.a"))
        ha.command("call_service", serviceCall("homeassistant", "toggle", "input_boolean.a"))
        assertEquals("off", ha.state("switch.a")?.state)
        assertEquals("on", ha.state("input_boolean.a")?.state)

        ha.simulateServices = true
        ha.command("call_service", serviceCall("switch", "toggle", "switch.a"))
        assertEquals("on", ha.state("switch.a")?.state)
        assertEquals(listOf("switch.a"), ha.serviceCalls.last().entityIds)

        ha.command("call_service", serviceCall("switch", "turn_off", "switch.missing"))
        assertNull(ha.state("switch.missing"))
    }

    @Test
    fun `a service handler answers calls that ask for a response`() = runTest {
        ha.onService("weather", "get_forecasts") { buildJsonObject { put("entity", it.entityIds.single()) } }

        val result = ha.command("call_service", serviceCall("weather", "get_forecasts", "weather.home", true))

        val response = result.jsonObject.getValue("response").jsonObject
        assertEquals("weather.home", response.getValue("entity").jsonPrimitive.content)
    }

    @Test
    fun `events are filtered by type`() = runTest {
        val received = mutableListOf<JsonObject>()
        val job = launch { received += ha.subscribe("subscribe_events", buildJsonObject { put("event_type", "b") }).first() }
        runCurrent()

        ha.command("fire_event", buildJsonObject { put("event_type", "a") })
        ha.fireEvent("b", buildJsonObject { put("n", 1) })
        job.join()

        assertEquals("b", received.single().getValue("event_type").jsonPrimitive.content)
        assertEquals(listOf("a"), ha.firedEvents.map { it.first })
    }

    @Test
    fun `triggers, templates, registries and toggle helpers`() = runTest {
        var variables: JsonObject? = null
        val job = launch {
            variables = ha.subscribe("subscribe_trigger", buildJsonObject { putJsonObject("trigger") {} }).first()
        }
        runCurrent()
        ha.fireTrigger(buildJsonObject { put("x", 1) })
        job.join()
        assertEquals("""{"x":1}""", variables?.get("variables").toString())

        ha.templateRenderer = { template, _ -> JsonPrimitive(template.uppercase()) }
        val rendered = ha.subscribe("render_template", buildJsonObject { put("template", "hi") }).first()
        assertEquals("HI", rendered.getValue("result").jsonPrimitive.content)

        assertEquals(JsonArray(emptyList()), ha.command("config/area_registry/list"))
        ha.command("input_boolean/create", buildJsonObject { put("name", "My Flag") })
        assertEquals("off", ha.state("input_boolean.my_flag")?.state)
        ha.command("input_boolean/delete", buildJsonObject { put("input_boolean_id", "my_flag") })
        assertNull(ha.state("input_boolean.my_flag"))
    }
}
