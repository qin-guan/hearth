@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth

import io.github.qin_guan.hearth.protocol.Target
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Serializable
private data class Forecasts(val forecast: List<Forecast>)

@Serializable
private data class Forecast(val condition: String, val temperature: Double? = null)

class ServiceResponseTest {
    private val fake = FakeHaTransport()
    private val response: JsonElement = Json.parseToJsonElement(
        """{"weather.home":{"forecast":[{"condition":"sunny","temperature":21,"unknown":1}]}}""",
    )

    private fun answer() {
        fake.serviceResult = buildJsonObject {
            put("context", buildJsonObject { put("id", "c") })
            put("response", response)
        }
    }

    @Test
    fun `asks for a response and returns it`() = runTest {
        answer()
        withHearth(fake) { hearth ->
            val result = hearth.callServiceForResponse(
                "weather",
                "get_forecasts",
                data = buildJsonObject { put("type", "daily") },
                target = Target.entities("weather.home"),
            )

            assertEquals(response, result)
            val expected = """{"domain":"weather","service":"get_forecasts","service_data":{"type":"daily"},""" +
                """"target":{"entity_id":["weather.home"]},"return_response":true}"""
            assertEquals(expected, fake.serviceCalls().single().toString())
        }
    }

    @Test
    fun `plain calls do not ask for a response`() = runTest {
        withHearth(fake) { hearth ->
            hearth.callService("light", "turn_on")

            assertTrue("return_response" !in fake.serviceCalls().single())
        }
    }

    @Test
    fun `is JsonNull when the result has no response`() = runTest {
        withHearth(fake) { hearth ->
            assertEquals(JsonNull, hearth.callServiceForResponse("a", "b"))
            fake.serviceResult = buildJsonObject { put("context", JsonNull) }
            assertEquals(JsonNull, hearth.callServiceForResponse("a", "b"))
        }
    }

    @Test
    fun `decodes the response, also from an app and an entity`() = runTest {
        answer()
        var fromApp: Map<String, Forecasts>? = null
        var fromEntity: JsonElement? = null
        var rawFromApp: JsonElement? = null
        withHearth(fake, configure = {
            app("weather") {
                fromApp = callServiceForResponseAs<Map<String, Forecasts>>("weather", "get_forecasts")
                rawFromApp = callServiceForResponse("weather", "get_forecasts")
                fromEntity = entity("weather.home").callServiceForResponse("get_forecasts")
            }
        }) {
            assertEquals(Forecast("sunny", 21.0), fromApp?.getValue("weather.home")?.forecast?.single())
            assertEquals(response, rawFromApp)
            assertEquals(response, fromEntity)
            assertTrue(fake.serviceCalls().any { "\"entity_id\":[\"weather.home\"]" in it.toString() })
        }
    }
}
