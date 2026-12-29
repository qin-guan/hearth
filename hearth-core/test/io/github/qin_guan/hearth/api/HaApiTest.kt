@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.api

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.entity.Entity
import io.github.qin_guan.hearth.protocol.HaCommandException
import io.github.qin_guan.hearth.protocol.HaConnectionException
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private fun json(text: String) = Json.parseToJsonElement(text)

private fun obj(text: String): JsonObject = json(text).jsonObject

class HaApiTest {
    private val fake = FakeHaTransport()

    private fun payload(command: String): JsonObject = fake.commands.last { it.first == command }.second

    @Test
    fun `core config is decoded leniently`() = runTest {
        fake.results["get_config"] = json(
            """{"location_name":"Home","latitude":1.5,"longitude":-2.25,"elevation":10,"time_zone":"Europe/London",
              "unit_system":{"temperature":"°C","length":"km"},"version":"2026.12.1","state":"RUNNING",
              "components":["light","mqtt"],"currency":"GBP","country":null,"language":"en","unknown":{"a":1}}""",
        )
        withHearth(fake) { hearth ->
            val config = hearth.config()
            assertEquals("Europe/London", config.timeZone)
            assertEquals("°C", config.unitSystem["temperature"])
            assertEquals(10.0, config.elevation)
            assertEquals(setOf("light", "mqtt"), config.components)
            assertNull(config.country)
        }
    }

    @Test
    fun `service descriptions are decoded`() = runTest {
        fake.results["get_services"] = json(
            """{"light":{"turn_on":{"fields":{"brightness":{"selector":{"number":{}}}},"target":{"entity":[]}}},
              "weather":{"get_forecasts":{"name":"Get","description":"d","fields":{},"response":{"optional":false}}}}""",
        )
        withHearth(fake) { hearth ->
            val services = hearth.services()
            val turnOn = services.getValue("light").getValue("turn_on")
            assertEquals(setOf("brightness"), turnOn.fields.keys)
            assertNotNull(turnOn.target)
            assertNull(turnOn.response)
            assertEquals("Get", services.getValue("weather").getValue("get_forecasts").name)
        }
    }

    @Test
    fun `an unexpected result shape is a command error`() = runTest {
        fake.results["get_config"] = JsonPrimitive(3)
        withHearth(fake) { hearth ->
            assertFailsWith<HaCommandException> { hearth.config() }
        }
    }

    @Test
    fun `rendering a template takes the first result and unsubscribes`() = runTest {
        withHearth(fake) { hearth ->
            val rendered = async { hearth.renderTemplate("{{ x }}", obj("""{"x":1}"""), timeout = 3.seconds) }
            runCurrent()
            assertEquals(
                obj("""{"template":"{{ x }}","report_errors":true,"variables":{"x":1},"timeout":3.0}"""),
                fake.subscriptionPayloads("render_template").single(),
            )
            fake.emit("render_template", obj("""{"error":"x is undefined","level":"WARNING"}"""))
            fake.emit("render_template", obj("""{"result":"one","listeners":{}}"""))
            assertEquals("one", rendered.await())
            runCurrent()
            assertEquals(0, fake.subscriptionCount("render_template"))
        }
    }

    @Test
    fun `non-string template results are JSON text`() = runTest {
        withHearth(fake) { hearth ->
            val rendered = async { hearth.renderTemplate("{{ [1, 2] }}") }
            runCurrent()
            fake.emit("render_template", obj("""{"result":[1,2]}"""))
            assertEquals("[1,2]", rendered.await())
        }
    }

    @Test
    fun `a render error is thrown`() = runTest {
        withHearth(fake) { hearth ->
            supervisorScope {
                val rendered = async { hearth.renderTemplate("{{ 1/0 }}") }
                runCurrent()
                fake.emit("render_template", obj("""{"error":"ZeroDivisionError","level":"ERROR"}"""))
                val error = assertFailsWith<HaCommandException> { rendered.await() }
                assertEquals("ZeroDivisionError", error.message)
            }
        }
    }

    @Test
    fun `rendering gives up when nothing arrives`() = runTest {
        withHearth(fake) { hearth ->
            val before = currentTime
            assertFailsWith<HaConnectionException> { hearth.renderTemplate("{{ x }}") }
            assertEquals(10_000, currentTime - before)
            assertEquals(0, fake.subscriptionCount("render_template"))
        }
    }

    @Test
    fun `a template flow emits every result and survives render errors`() = runTest {
        val results = mutableListOf<String>()
        withHearth(fake) { hearth ->
            val job = hearth.templateFlow("{{ states('sensor.a') }}").onEach { results += it }.launchIn(this)
            runCurrent()
            fake.emit("render_template", obj("""{"result":1}"""))
            fake.emit("render_template", obj("""{"error":"boom","level":"ERROR"}"""))
            fake.emit("render_template", obj("""{"result":2}"""))
            runCurrent()
            assertEquals(listOf("1", "2"), results)
            job.cancel()
            runCurrent()
            assertEquals(0, fake.subscriptionCount("render_template"))
        }
    }

    @Test
    fun `helpers are created with Home Assistant's field names`() = runTest {
        for (domain in HelperType.entries.map { it.domain }) {
            fake.results["$domain/create"] = json("""{"id":"my_helper","name":"My helper"}""")
        }
        withHearth(fake) { hearth ->
            val flag = hearth.createInputBoolean("My helper", icon = "mdi:flag", initial = true)
            assertEquals("input_boolean.my_helper", flag.defaultEntityId)
            assertEquals(
                obj("""{"name":"My helper","icon":"mdi:flag","initial":true}"""),
                payload("input_boolean/create"),
            )

            hearth.createInputNumber("n", min = 0.0, max = 10.0, step = 0.5, unitOfMeasurement = "°C", mode = NumberMode.Box)
            assertEquals(
                obj("""{"name":"n","min":0.0,"max":10.0,"step":0.5,"unit_of_measurement":"°C","mode":"box"}"""),
                payload("input_number/create"),
            )

            hearth.createInputText("t", maxLength = 20, mode = TextMode.Password)
            assertEquals(obj("""{"name":"t","max":20,"mode":"password"}"""), payload("input_text/create"))

            hearth.createInputSelect("s", listOf("a", "b"), initial = "b")
            assertEquals(
                obj("""{"name":"s","options":["a","b"],"initial":"b"}"""),
                payload("input_select/create"),
            )

            hearth.createInputButton("b")
            assertEquals(obj("""{"name":"b"}"""), payload("input_button/create"))
        }
    }

    @Test
    fun `helpers are listed, updated and deleted by id`() = runTest {
        fake.results["input_number/list"] = json("""[{"id":"a","name":"A","min":0,"max":1}]""")
        fake.results["input_number/update"] = json("""{"id":"a","name":"B","min":0,"max":2}""")
        withHearth(fake) { hearth ->
            val helper = hearth.helpers(HelperType.InputNumber).single()
            assertEquals("A", helper.name)
            assertEquals(JsonPrimitive(1), helper.config["max"])

            val updated = hearth.updateHelper(HelperType.InputNumber, "a", obj("""{"name":"B","min":0,"max":2}"""))
            assertEquals("B", updated.name)
            assertEquals(obj("""{"name":"B","min":0,"max":2,"input_number_id":"a"}"""), payload("input_number/update"))

            hearth.deleteHelper(helper)
            assertEquals(obj("""{"input_number_id":"a"}"""), payload("input_number/delete"))
        }
    }

    @Test
    fun `history expands compressed states`() = runTest {
        fake.results["history/history_during_period"] = json(
            """{"sensor.a":[
              {"s":"1","a":{"unit_of_measurement":"W"},"lu":1767225600.5},
              {"s":"2","a":{},"lu":1767225700.0,"lc":1767225650.0}
            ]}""",
        )
        withHearth(fake) { hearth ->
            val start = Instant.parse("2026-01-01T00:00:00Z")
            val (first, second) = Entity("sensor.a", hearth).history(start, start + 3600.seconds)

            assertEquals("1", first.state)
            assertEquals(JsonPrimitive("W"), first.attributes["unit_of_measurement"])
            assertEquals(Instant.parse("2026-01-01T00:00:00.500Z"), first.lastUpdated)
            assertEquals(first.lastUpdated, first.lastChanged)
            assertEquals(Instant.parse("2026-01-01T00:00:50Z"), second.lastChanged)
            assertEquals(
                obj(
                    """{"start_time":"2026-01-01T00:00:00Z","end_time":"2026-01-01T01:00:00Z","entity_ids":["sensor.a"],
                      "include_start_time_state":true,"significant_changes_only":true,"no_attributes":false}""",
                ),
                payload("history/history_during_period"),
            )
        }
    }

    @Test
    fun `history of nothing does not ask Home Assistant`() = runTest {
        withHearth(fake) { hearth ->
            assertEquals(emptyMap(), hearth.history(emptyList(), Instant.parse("2026-01-01T00:00:00Z")))
            assertEquals(0, fake.commandCount("history/history_during_period"))
        }
    }

    @Test
    fun `logbook entries are decoded`() = runTest {
        fake.results["logbook/get_events"] = json(
            """[{"when":1767225600.0,"entity_id":"light.a","state":"on","context_user_id":"u"},
              {"when":1767225601.0,"name":"Thing","message":"happened","domain":"x"},{"no":"time"}]""",
        )
        withHearth(fake) { hearth ->
            val entries = hearth.logbook(Instant.parse("2026-01-01T00:00:00Z"), entityIds = listOf("light.a"))
            assertEquals(2, entries.size)
            assertEquals("on", entries[0].state)
            assertEquals(JsonPrimitive("u"), entries[0].raw["context_user_id"])
            assertEquals("happened", entries[1].message)
            assertEquals(
                obj("""{"start_time":"2026-01-01T00:00:00Z","entity_ids":["light.a"]}"""),
                payload("logbook/get_events"),
            )
        }
    }
}
