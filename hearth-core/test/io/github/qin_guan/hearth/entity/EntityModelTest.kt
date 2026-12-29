@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.entity

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.flow.numericValues
import io.github.qin_guan.hearth.json.HaJson
import io.github.qin_guan.hearth.protocol.EntityState
import io.github.qin_guan.hearth.protocol.StateChange
import io.github.qin_guan.hearth.protocol.isAvailable
import io.github.qin_guan.hearth.protocol.newValue
import io.github.qin_guan.hearth.protocol.oldValue
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private fun attributes(json: String) = Json.parseToJsonElement(json).jsonObject

@Serializable
private data class Battery(
    @SerialName("battery_level") val level: Int? = null,
    val mode: Mode = Mode.Auto,
) {
    @Serializable
    enum class Mode { Auto, Manual }
}

class EntityModelTest {
    private val fake = FakeHaTransport()

    @Test
    fun `context is decoded from a state`() {
        val state = HaJson.decodeFromString(
            EntityState.serializer(),
            """{"entity_id":"a.b","state":"on","context":{"id":"1","parent_id":null,"user_id":"u"}}""",
        )

        assertEquals(io.github.qin_guan.hearth.protocol.Context("1", null, "u"), state.context)
    }

    @Test
    fun `isAvailable excludes unknown entities, unavailable and unknown`() {
        fun state(value: String) = EntityState("a.b", value)
        assertTrue(state("off").isAvailable)
        assertTrue(!state("unavailable").isAvailable)
        assertTrue(!state("unknown").isAvailable)
        assertTrue(!(null as EntityState?).isAvailable)
    }

    @Test
    fun `attributesAs ignores unknown keys, coerces and returns null on a mismatch`() = runTest {
        withHearth(fake) { hearth ->
            val entity = Entity("sensor.phone", hearth)
            assertNull(entity.attributesAs<Battery>())

            fake.setState("sensor.phone", "x", attributes("""{"battery_level":"80","mode":"Turbo","icon":"i"}"""))
            runCurrent()
            assertEquals(Battery(80, Battery.Mode.Auto), entity.attributesAs<Battery>())

            fake.setState("sensor.phone", "y", attributes("""{"battery_level":[1]}"""))
            runCurrent()
            assertNull(entity.attributesAs<Battery>())
        }
    }

    @Test
    fun `typed entities decode once per state`() = runTest {
        withHearth(fake) { hearth ->
            val lamp = LightEntity("light.desk", hearth)
            assertNull(lamp.attributes)
            assertNull(lamp.friendlyName)

            fake.setState(
                "light.desk",
                "on",
                attributes("""{"friendly_name":"Desk","brightness":128,"supported_color_modes":["color_temp"]}"""),
            )
            runCurrent()

            val first = lamp.attributes
            assertEquals(128, first?.brightness)
            assertEquals(listOf("color_temp"), first?.supportedColorModes)
            assertSame(first, lamp.attributes)
            assertEquals("Desk", lamp.friendlyName)

            fake.setState("light.desk", "off")
            runCurrent()
            assertNull(lamp.attributes?.brightness)
        }
    }

    @Test
    fun `numeric entities expose value, unit and numeric changes`() = runTest {
        withHearth(fake) { hearth ->
            val sensor = SensorEntity("sensor.temp", hearth)
            val changes = mutableListOf<StateChange>()
            val job = launch { sensor.stateChanges().toList(changes) }
            val numbers = mutableListOf<Double>()
            val numberJob = launch { sensor.stateChanges().numericValues().toList(numbers) }
            runCurrent()

            fake.setState("sensor.temp", "21.5", attributes("""{"unit_of_measurement":"C"}"""))
            runCurrent()
            assertEquals(21.5, sensor.value)
            assertEquals(21.5, sensor.valueAsDouble)
            assertEquals("C", sensor.unitOfMeasurement)

            fake.setState("sensor.temp", "unavailable")
            fake.setState("sensor.temp", "22")
            fake.setState("sensor.temp", null)
            runCurrent()

            assertEquals(listOf(21.5, 22.0), numbers)
            assertEquals(listOf(null, 21.5, null, 22.0), changes.map { it.oldValue })
            assertEquals(listOf(21.5, null, 22.0, null), changes.map { it.newValue })
            job.cancel()
            numberJob.cancel()
        }
    }

    @Test
    fun `withCurrent emits the current state first`() = runTest {
        fake.setState("switch.a", "on")
        withHearth(fake) { hearth ->
            val entity = Entity("switch.a", hearth)
            val all = mutableListOf<StateChange>()
            val values = mutableListOf<StateChange>()
            val missing = mutableListOf<StateChange>()
            val jobs = listOf(
                launch { entity.stateChangesWithCurrent().toList(all) },
                launch { entity.stateValueChangesWithCurrent().toList(values) },
                launch { Entity("switch.missing", hearth).stateChangesWithCurrent().toList(missing) },
            )
            runCurrent()
            assertNull(all.single().old)
            assertEquals("on", all.single().new?.state)

            fake.setState("switch.a", "on", attributes("""{"x":1}"""))
            fake.setState("switch.a", "off")
            runCurrent()

            assertEquals(listOf("on", "on", "off"), all.map { it.new?.state })
            assertEquals(listOf("on", "off"), values.map { it.new?.state })
            assertEquals(emptyList(), missing)
            jobs.forEach { it.cancel() }
        }
    }

    @Test
    fun `several entities share one subscription`() = runTest {
        fake.setState("light.a", "off")
        withHearth(fake) { hearth ->
            val entities = listOf(LightEntity("light.a", hearth), LightEntity("light.b", hearth))
            val live = mutableListOf<StateChange>()
            val current = mutableListOf<StateChange>()
            val jobs = listOf(
                launch { entities.stateChanges().toList(live) },
                launch { entities.stateChangesWithCurrent().toList(current) },
            )
            runCurrent()

            fake.setState("light.b", "on")
            fake.setState("light.other", "on")
            fake.setState("light.a", "on")
            runCurrent()

            assertEquals(listOf("light.b", "light.a"), live.map { it.entityId })
            assertEquals(listOf("light.a", "light.b", "light.a"), current.map { it.entityId })
            assertEquals(emptyList(), emptyList<Entity>().stateChanges().toList())
            jobs.forEach { it.cancel() }
        }
    }

    @Test
    fun `calling a service on several entities makes one call per domain`() = runTest {
        withHearth(fake) { hearth ->
            listOf(
                Entity("light.a", hearth),
                Entity("switch.a", hearth),
                Entity("light.b", hearth),
                Entity("light.a", hearth),
            ).callService("turn_off")
            emptyList<Entity>().callService("turn_off")

            assertEquals(
                listOf(
                    """{"domain":"light","service":"turn_off","target":{"entity_id":["light.a","light.b"]}}""",
                    """{"domain":"switch","service":"turn_off","target":{"entity_id":["switch.a"]}}""",
                ),
                fake.serviceCalls().map { it.toString() },
            )
        }
    }
}
