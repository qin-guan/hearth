@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.registry

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.protocol.Target
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val AREAS = "config/area_registry/list"
private const val FLOORS = "config/floor_registry/list"
private const val LABELS = "config/label_registry/list"
private const val DEVICES = "config/device_registry/list"
private const val ENTITIES = "config/entity_registry/list"

class HaRegistryTest {
    private val fake = FakeHaTransport().apply {
        json(
            AREAS,
            """[
              {"aliases":["lounge"],"area_id":"living_room","floor_id":"ground","humidity_entity_id":null,
               "icon":"mdi:sofa","labels":["comfort"],"name":"Living Room","picture":null,
               "temperature_entity_id":"sensor.living_temp","created_at":1700000000.0,"modified_at":1700000000.0},
              {"aliases":[],"area_id":"office","floor_id":null,"icon":null,"labels":[],"name":"Office"}
            ]""",
        )
        json(FLOORS, """[{"aliases":[],"floor_id":"ground","icon":null,"level":0,"name":"Ground"}]""")
        json(
            LABELS,
            """[
              {"color":"red","created_at":1.0,"description":null,"icon":null,"label_id":"night","name":"Night","modified_at":1.0},
              {"color":null,"label_id":"comfort","name":"Comfort"}
            ]""",
        )
        json(
            DEVICES,
            """[
              {"area_id":"living_room","configuration_url":null,"connections":[["mac","aa:bb"]],"disabled_by":null,
               "entry_type":null,"hw_version":null,"id":"dev1","identifiers":[["hue","1"]],"labels":[],
               "manufacturer":"Signify","model":"Bulb","model_id":"LCT","name":"Hue bulb","name_by_user":"Sofa lamp",
               "serial_number":null,"sw_version":"1.2","via_device_id":null},
              {"area_id":null,"id":"dev2","labels":[],"name":null,"name_by_user":null}
            ]""",
        )
        json(
            ENTITIES,
            """[
              ${entity("light.sofa", device = "dev1", labels = """["night"]""")},
              ${entity("sensor.desk", area = "office", device = "dev1")},
              ${entity("switch.loose", device = "dev2")},
              ${entity("light.disabled", device = "dev1", disabledBy = "\"user\"")}
            ]""",
        )
    }

    private fun entity(
        id: String,
        area: String? = null,
        device: String? = null,
        labels: String = "[]",
        disabledBy: String = "null",
    ) = """{"area_id":${area?.let { "\"$it\"" }},"categories":{},"config_entry_id":null,"device_id":${device?.let { "\"$it\"" }},
        "disabled_by":$disabledBy,"entity_category":null,"entity_id":"$id","hidden_by":null,"icon":null,"id":"r-$id",
        "labels":$labels,"name":null,"options":{},"original_name":"$id","platform":"hue","unique_id":"u-$id"}"""

    private fun FakeHaTransport.json(command: String, text: String) {
        results[command] = Json.parseToJsonElement(text)
    }

    private fun changed(registry: String) = fake.emit(
        "subscribe_events",
        buildJsonObject {
            put("event_type", "${registry}_registry_updated")
            put("data", buildJsonObject { put("action", "update") })
        },
    )

    @Test
    fun `registries are decoded before apps start`() = runTest {
        var areaNameInApp: String? = null
        withHearth(fake, configure = {
            app("a") { areaNameInApp = entity("light.sofa").area?.name }
        }) { hearth ->
            val registry = hearth.registry
            assertEquals("Living Room", areaNameInApp)
            assertEquals("sensor.living_temp", registry.area("living_room")?.temperatureEntityId)
            assertEquals(0, registry.floor("ground")?.level)
            assertEquals("red", registry.label("night")?.color)
            assertEquals("Sofa lamp", registry.device("dev1")?.displayName)
            assertNull(registry.device("dev2")?.displayName)
            assertEquals("u-light.sofa", registry.entry("light.sofa")?.uniqueId)
        }
    }

    @Test
    fun `an entity's area is its own or its device's`() = runTest {
        withHearth(fake) { hearth ->
            val registry = hearth.registry
            assertEquals("living_room", registry.areaOf("light.sofa")?.id)
            assertEquals("office", registry.areaOf("sensor.desk")?.id)
            assertNull(registry.areaOf("switch.loose"))
            assertNull(registry.areaOf("light.unregistered"))
            assertEquals("ground", registry.floorOf("light.sofa")?.id)
            assertNull(registry.floorOf("sensor.desk"))

            assertEquals(listOf("light.sofa"), registry.entitiesInArea("living_room"))
            assertEquals(listOf("sensor.desk"), registry.entitiesInArea("office"))
            assertEquals(listOf("light.sofa", "sensor.desk"), registry.entitiesOnDevice("dev1"))
            assertEquals(listOf("light.sofa"), registry.entitiesOnFloor("ground"))
            assertEquals(listOf("light.sofa"), registry.entitiesWithLabel("night"))
            assertEquals(listOf("living_room"), registry.areasOnFloor("ground").map { it.id })
            assertEquals(listOf("dev1"), registry.devicesInArea("living_room").map { it.id })
        }
    }

    @Test
    fun `entities and apps navigate the registry`() = runTest {
        var inArea = emptyList<String>()
        var labelled = emptyList<String>()
        var onFloor = emptyList<String>()
        var onDevice = emptyList<String>()
        withHearth(fake, configure = {
            app("a") {
                inArea = entitiesInArea("living_room").map { it.entityId }
                labelled = entitiesWithLabel("night").map { it.entityId }
                onFloor = entitiesOnFloor("ground").map { it.entityId }
                onDevice = entitiesOnDevice("dev2").map { it.entityId }
            }
        }) { hearth ->
            val light = io.github.qin_guan.hearth.entity.Entity("light.sofa", hearth)
            assertEquals("dev1", light.device?.id)
            assertEquals("Ground", light.floor?.name)
            assertEquals(listOf("Night"), light.labels.map { it.name })
            assertEquals("hue", light.registration?.platform)
            assertEquals(Target.areas("living_room"), light.area?.target)
            assertEquals(Target.devices("dev1"), light.device?.target)
            assertEquals(Target.labels("night"), light.labels.single().target)

            assertEquals(listOf("light.sofa"), inArea)
            assertEquals(listOf("light.sofa"), labelled)
            assertEquals(listOf("light.sofa"), onFloor)
            assertEquals(listOf("switch.loose"), onDevice)
        }
    }

    @Test
    fun `a burst of registry changes causes one reload`() = runTest {
        withHearth(fake) { hearth ->
            assertEquals(1, fake.commandCount(AREAS))
            var renamed: String? = null
            val watcher = launch {
                renamed = hearth.registry.snapshot.first { it.area("office")?.name == "Study" }.area("office")?.name
            }

            fake.json(AREAS, """[{"area_id":"office","name":"Study","labels":null}]""")
            listOf("area", "device", "entity", "floor", "label").forEach(::changed)
            advanceTimeBy(999)
            assertEquals(1, fake.commandCount(AREAS))
            advanceTimeBy(2)
            runCurrent()

            assertEquals(2, fake.commandCount(AREAS))
            assertEquals("Study", renamed)
            assertNull(hearth.registry.area("living_room"))
            watcher.join()
            advanceTimeBy(60_000)
            assertEquals(2, fake.commandCount(AREAS))
        }
    }

    @Test
    fun `registries are reloaded after a reconnect`() = runTest {
        withHearth(fake) { hearth ->
            fake.connected.value = false
            runCurrent()
            fake.json(AREAS, """[{"area_id":"garage","name":"Garage"}]""")
            fake.connected.value = true
            advanceTimeBy(1_100)
            assertEquals("Garage", hearth.registry.area("garage")?.name)
        }
    }

    @Test
    fun `unreadable registries do not prevent startup`() = runTest {
        fake.failingCommands += listOf(AREAS, FLOORS, LABELS, DEVICES, ENTITIES)
        var started = false
        withHearth(fake, configure = { app("a") { started = true } }) { hearth ->
            assertTrue(started)
            assertEquals(RegistrySnapshot(), hearth.registry.snapshot.value)
        }
    }

    @Test
    fun `one failing registry keeps its previous content`() = runTest {
        fake.failingCommands += LABELS
        withHearth(fake) { hearth ->
            assertEquals(2, hearth.registry.snapshot.value.areas.size)
            assertTrue(hearth.registry.snapshot.value.labels.isEmpty())

            fake.failingCommands += AREAS
            hearth.registry.refresh()
            assertEquals(2, hearth.registry.snapshot.value.areas.size)
        }
    }

    @Test
    fun `unreadable entries are skipped`() = runTest {
        fake.json(AREAS, """[{"name":"no id"},42,{"area_id":"ok","name":"Fine","future_field":{}}]""")
        withHearth(fake) { hearth ->
            assertEquals(setOf("ok"), hearth.registry.snapshot.value.areas.keys)
        }
    }

    @Test
    fun `the registry stops watching when hearth stops`() = runTest {
        withHearth(fake) {
            assertEquals(6, fake.subscriptionCount("subscribe_events"))
        }
        assertEquals(0, fake.subscriptionCount("subscribe_events"))
    }
}
