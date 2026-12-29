package io.github.qin_guan.hearth.codegen

import io.github.qin_guan.hearth.codegen.golden.Entities
import io.github.qin_guan.hearth.codegen.golden.Services
import io.github.qin_guan.hearth.codegen.golden.turnOff
import io.github.qin_guan.hearth.protocol.Target
import io.github.qin_guan.hearth.test.runHearthTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

/** The golden sources, run against a fake Home Assistant. */
class GeneratedCodeTest {

    @Test
    fun servicesSendTheirFieldsInHomeAssistantsFormats() = runHearthTest {
        val services = Services(hearth)
        val vacuum = Target.entities("vacuum.robot")

        services.light.turnOn(Target.areas("kitchen"), brightness = 10, rgbColor = listOf(1, 2, 3))
        services.vacuum.sendCommand(
            vacuum,
            command = "go",
            `when` = LocalTime.of(7, 30),
            rooms = listOf("hall"),
            days = listOf(LocalDate.of(2030, 1, 7)),
            `class` = false,
        )
        services.calendar.getEvents(
            Target.entities("calendar.family"),
            startDateTime = LocalDateTime.of(2030, 1, 7, 8, 0),
        )
        services.homeassistant.restart()

        val (light, command, events, restart) = ha.serviceCalls
        assertEquals(json("""{"brightness":10,"rgb_color":[1,2,3]}"""), light.data)
        assertEquals(Target.areas("kitchen"), light.target)
        assertEquals(
            json("""{"command":"go","when":"07:30:00","rooms":["hall"],"days":["2030-01-07"],"class":false}"""),
            command.data,
        )
        assertEquals(json("""{"start_date_time":"2030-01-07 08:00:00"}"""), events.data)
        assertEquals(true, events.returnResponse)
        assertEquals(JsonObject(emptyMap()), restart.data)
        assertNull(restart.target)
    }

    @Test
    fun entitiesTargetThemselvesAndListsMakeOneCall() = runHearthTest {
        val entities = Entities(hearth)
        ha.onService("weather", "get_forecasts") { JsonPrimitive("sunny") }

        entities.light.livingRoom.musicAssistantToggle()
        listOf(entities.light.kitchen, entities.light.desk).turnOff(transition = 2)
        val forecast = entities.weather.home.getForecasts(type = "daily")
        emptyList<io.github.qin_guan.hearth.codegen.golden.LightEntity>().turnOff()

        assertEquals(JsonPrimitive("sunny"), forecast)
        val (cross, both, weather) = ha.serviceCalls
        assertEquals("music_assistant" to Target.entities("light.living_room"), cross.domain to cross.target)
        assertEquals(Target.entities("light.kitchen", "light.desk"), both.target)
        assertEquals(json("""{"transition":2}"""), both.data)
        assertEquals("weather" to json("""{"type":"daily"}"""), weather.domain to weather.data)
        assertEquals(3, ha.serviceCalls.size)
    }

    @Test
    fun attributesAndNumericValuesDecode() = runHearthTest(
        given = {
            // A fraction where only whole numbers were seen must not spoil the other attributes.
            setState("light.living_room", "on", json("""{"brightness":12.6,"color_mode":"xy","new":1}"""))
            setState("sensor.power_usage", "41.5", json("""{"unit_of_measurement":"W"}"""))
            setState("sensor.odd_attributes", "x", json("""{"class":"B","Friendly Name":"f","2nd value":4}"""))
        },
    ) {
        val entities = Entities(hearth)
        val light = entities.light.livingRoom
        assertEquals(13L, light.attributes?.brightness)
        assertEquals("xy", light.attributes?.colorMode)
        assertEquals(true, light.isOn)
        val power = entities.sensor.powerUsage
        assertEquals(41.5, power.value)
        assertEquals("W", power.attributes?.unitOfMeasurement)
        assertEquals("B", entities.sensor.oddAttributes.attributes?.`class`)
        assertEquals(4L, entities.sensor.oddAttributes.attributes?._2ndValue)
        assertNull(entities.light.hallway.attributes)
        assertEquals(entities.sensor.text.size + entities.sensor.numeric.size, entities.sensor.all.size)
    }
}
