package io.github.qin_guan.hearth.codegen

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val FIXTURE = "hearth-codegen/testResources"

/** Where the golden output lives. It is part of the test sources, so it must compile. */
private const val GOLDEN = "hearth-codegen/test/io/github/qin_guan/hearth/codegen/golden"

class GeneratorTest {
    private val generated = generate(snapshotOf(FIXTURE), "io.github.qin_guan.hearth.codegen.golden")
    private val sources = generated.files.associate { it.name to it.toString().flatten() }
    private val attributes = sources.getValue("Attributes")
    private val entities = sources.getValue("Entities")
    private val services = sources.getValue("Services")

    /** Ignores line wrapping. */
    private fun String.flatten() = replace(Regex("\\s+"), " ").replace("( ", "(").replace(", )", ")")

    private fun classBody(source: String, name: String): String {
        val start = source.indexOf("public class $name(")
        assertTrue(start >= 0, "class $name")
        val end = source.indexOf("public class ", start + 1)
        return source.substring(start, if (end < 0) source.length else end)
    }

    @Test
    fun goldenFilesAreUpToDate() = assertUpToDate(generated, GOLDEN)

    @Test
    fun exampleSourcesAreUpToDate() = assertUpToDate(
        generate(snapshotOf("example/codegen"), "com.example.home"),
        "example/src/com/example/home",
    )

    @Test
    fun attributesAreTypedFromAllEntitiesOfADomain() {
        assertContains(attributes, "public data class LightAttributes(")
        assertContains(attributes, "brightness: @Serializable(with = RoundingLongSerializer::class) Long? = null")
        assertContains(attributes, "@SerialName(\"color_mode\") public val colorMode: String? = null")
        assertContains(attributes, "public val xyColor: List<Double>? = null")
        assertContains(attributes, "public val supportedColorModes: List<String>? = null")
        // Null on every light: nothing is known about it.
        assertContains(attributes, "public val effect: JsonElement? = null")
        assertContains(attributes, "public val temperature: Double? = null")
        assertContains(attributes, "public val isVolumeMuted: Boolean? = null")
    }

    @Test
    fun awkwardAttributeNamesAreSanitised() {
        assertContains(attributes, "public val _2ndValue")
        assertContains(attributes, "public val `class`: String? = null")
        assertContains(attributes, "@SerialName(\"friendly_name\") public val friendlyName: String? = null")
        assertContains(attributes, "@SerialName(\"Friendly Name\") public val friendlyName2: String? = null")
        assertContains(attributes, "public val ünïcodeKey: Boolean? = null")
        // A number on one entity and text on another.
        assertContains(attributes, "public val mixed: JsonElement? = null")
        assertContains(attributes, "public val nested: JsonElement? = null")
        assertContains(attributes, "public val listOfLists: List<List<")
    }

    @Test
    fun awkwardEntityAndCommentNamesAreSanitised() {
        val switches = classBody(entities, "SwitchEntities")
        assertContains(switches, "public val all2: SwitchEntity")
        assertContains(switches, "public val `when`: SwitchEntity")
        assertContains(switches, "public val aB: SwitchEntity")
        assertContains(switches, "public val aB2: SwitchEntity")
        assertContains(classBody(entities, "SensorEntities"), "public val _0x54efLinkQuality: NumericSensorEntity")
        assertContains(switches, "Named *&#47; like /&#42; a comment")
    }

    @Test
    fun numericSensorsHaveTheirOwnClass() {
        assertContains(entities, "class NumericSensorEntity(entityId: String, hearth: Hearth) : TypedNumericEntity<NumericSensorAttributes>")
        assertContains(entities, "class SensorEntity(entityId: String, hearth: Hearth) : TypedEntity<SensorAttributes>")
        assertContains(entities, "class NumberEntity(entityId: String, hearth: Hearth) : TypedNumericEntity<NumberAttributes>")
        val sensors = classBody(entities, "SensorEntities")
        assertContains(sensors, "public val outdoorTemperature: NumericSensorEntity")
        assertContains(sensors, "public val washingMachineStatus: SensorEntity")
        assertContains(sensors, "public val nextAlarm: SensorEntity")
        // Unavailable and without a unit, but it has a state class.
        assertContains(sensors, "public val flakyMeter: NumericSensorEntity")
        assertContains(sensors, "public val numeric: List<NumericSensorEntity>")
        assertContains(sensors, "public val text: List<SensorEntity>")
        assertContains(sensors, "public val all: List<Entity>")
    }

    @Test
    fun servicesCoverEveryDomainAndHonourTargets() {
        val root = classBody(services, "Services")
        for (domain in listOf("light", "notify", "persistentNotification", "script", "shoppingList", "homeassistant")) {
            assertContains(root, "public val $domain: ")
        }
        assertContains(services, "public suspend fun turnOn(target: Target, transition: Long? = null, ")
        // Fields of collapsed sections are included.
        assertContains(services, "rgbColor: List<Int>? = null, colorTempKelvin: Long? = null, flash: String? = null")
        assertContains(services, "public suspend fun mobileAppPhone(message: String, title: String? = null, `data`: JsonElement? = null)")
        assertContains(services, "public suspend fun restart() {")
        assertContains(services, "public suspend fun turnOn(target: Target) {")
    }

    @Test
    fun selectorsBecomeKotlinTypesWithRequiredFieldsFirst() {
        assertContains(
            services,
            "public suspend fun sendCommand(target: Target, command: String, params: JsonElement? = null, " +
                "`when`: LocalTime? = null, rooms: List<String>? = null, days: List<LocalDate>? = null, " +
                "`class`: Boolean? = null, `data`: JsonElement? = null, entityIdField: String? = null, firstField: String? = null)",
        )
        assertContains(services, "volumeLevel: Double)")
        assertContains(services, "groupMembers: List<String>)")
        assertContains(services, "startDateTime: LocalDateTime? = null")
        // A field called `target` next to a service target.
        assertContains(services, "public suspend fun play(target: Target, query: String, targetField: String? = null)")
    }

    @Test
    fun responsesFollowWhetherTheyAreOptional() {
        assertContains(services, "public suspend fun getForecasts(target: Target, type: String): JsonElement")
        assertFalse("getForecastsWithResponse" in services)
        assertContains(services, "public suspend fun join(target: Target, groupMembers: List<String>) {")
        assertContains(services, "public suspend fun joinWithResponse(target: Target, groupMembers: List<String>): JsonElement")
        assertContains(services, "public suspend fun bedtimeRoutineWithResponse(minutes: Long? = null): JsonElement")
    }

    @Test
    fun entityMethodsFollowTargetDomains() {
        val light = classBody(entities, "LightEntity")
        assertContains(light, "public suspend fun turnOn(")
        // Cross-domain: another integration's service that targets lights.
        assertContains(light, "public suspend fun toggle() { LightServices(client)")
        assertContains(light, "public suspend fun musicAssistantToggle() { MusicAssistantServices(client)")
        assertContains(classBody(entities, "MediaPlayerEntity"), "public suspend fun play(")
        // homeassistant.* targets name no domain, and timers have no entities here.
        assertFalse("HomeassistantServices(" in entities)
        assertFalse("TimerServices(" in entities)
        assertFalse("fun restart" in entities)
    }

    @Test
    fun listExtensionsHaveDistinctJvmNames() {
        assertContains(entities, "@JvmName(\"turnOnLightEntity\") public suspend fun Iterable<LightEntity>.turnOn(")
        assertContains(entities, "public suspend fun Iterable<WeatherEntity>.getForecasts(type: String): JsonElement")
    }

    @Test
    fun metadataKeepsAttributesThatAreAbsentLater() {
        fun light(attributes: String) = parseSnapshot(
            RawSnapshot("""[{"entity_id":"light.a","state":"on","attributes":$attributes}]""", "[]"),
        ).entities
        val first = Metadata.infer(light("""{"brightness":5,"color":"red","x":1}"""))
        val file = Files.createTempFile("metadata", ".json").toFile().apply { delete() }
        first.write(file)

        val second = Metadata.infer(light("""{"brightness":null,"x":1.5,"Color":"b"}"""), Metadata.read(file))

        val attributes = second.group("light", numeric = false).attributes
        assertEquals(AttributeMetadata("brightness", "long"), attributes["brightness"])
        assertEquals(AttributeMetadata("x", "double"), attributes["x"])
        assertEquals(AttributeMetadata("color", "string"), attributes["color"])
        // The older property keeps its name, the newcomer gets another.
        assertEquals("color2", assertNotNull(attributes["Color"]).name)
    }

    @Test
    fun unavailableSensorsStayNumericAndRemovedDomainsAreRemembered() {
        fun states(json: String) = parseSnapshot(RawSnapshot(json, "[]")).entities
        val first = Metadata.infer(
            states("""[{"entity_id":"sensor.a","state":"1","attributes":{"unit_of_measurement":"W"}}]"""),
        )
        val second = Metadata.infer(states("""[{"entity_id":"sensor.a","state":"unavailable"}]"""), first)
        assertEquals(setOf("sensor.a"), second.numericEntities)

        val third = Metadata.infer(states("""[{"entity_id":"light.b","state":"off"}]"""), second)
        assertEquals(emptySet(), third.numericEntities)
        assertTrue("unit_of_measurement" in third.group("sensor", numeric = true).attributes)
    }

    @Test
    fun attributeTypesMerge() {
        fun merged(a: String, b: String) = (AttributeType.decode(a) + AttributeType.decode(b)).encode()
        assertEquals("double", merged("long", "double"))
        assertEquals("string", merged("unknown", "string"))
        assertEquals("json", merged("string", "boolean"))
        assertEquals("list<long>", merged("list<unknown>", "list<long>"))
        assertEquals("json", merged("list<long>", "long"))
    }

    @Test
    fun webSocketShapedServicesAreAccepted() {
        val snapshot = parseSnapshot(RawSnapshot("[]", """{"light":{"toggle":{"target":{}}}}"""))
        assertEquals(setOf("toggle"), snapshot.services.getValue("light").keys)
    }

    @Test
    fun badInputIsReported() {
        assertFailsWith<SnapshotException> { parseSnapshot(RawSnapshot("{}", "[]")) }
        assertFailsWith<SnapshotException> { parseSnapshot(RawSnapshot("[]", "nope")) }
        assertFailsWith<UsageException> { parseOptions(listOf("--nope", "1")) }
        assertFailsWith<UsageException> { parseOptions(listOf("--output")) }
        assertFailsWith<UsageException> { run(mapOf("states-file" to "x.json")) }
    }

    @Test
    fun commandLineRunWritesSourcesDumpAndMetadata() {
        val work = Files.createTempDirectory("codegen").toFile()
        run(
            mapOf(
                "states-file" to projectRoot.resolve("$FIXTURE/states.json").path,
                "services-file" to projectRoot.resolve("$FIXTURE/services.json").path,
                "package" to "a.b",
                "output" to work.resolve("src").path,
                "dump" to work.resolve("dump").path,
                "metadata" to work.resolve("meta/hearth-entity-metadata.json").path,
            ),
        )
        for (name in listOf("Attributes", "Entities", "Services")) {
            assertTrue(work.resolve("src/a/b/$name.kt").isFile)
        }
        assertEquals(
            projectRoot.resolve("$FIXTURE/states.json").readText(),
            File(work, "dump/states.json").readText(),
        )
        assertTrue(work.resolve("meta/hearth-entity-metadata.json").readText().contains("\"brightness\""))
        work.deleteRecursively()
    }
}
