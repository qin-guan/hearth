@file:OptIn(HearthInternalApi::class)

package io.github.qin_guan.hearth.app

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.HearthInternalApi
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

@Serializable
private data class LampConfig(
    val lamp: String,
    val brightness: Int = 100,
    val sensors: List<String> = emptyList(),
    val mode: String = "auto",
) {
    init {
        require(brightness in 0..255) { "brightness out of range" }
    }
}

@Serializable
private data class Defaults(val delay: Int = 5)

class AppConfigTest {
    private val directory: Path = Files.createTempDirectory("hearth-config").also {
        it.resolve("apps").createDirectories()
    }

    @AfterTest
    @OptIn(kotlin.io.path.ExperimentalPathApi::class)
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    private fun file(name: String, text: String) = directory.resolve(name).writeText(text)

    private fun <C : Any> ConfigSource<C>.load(env: Map<String, String> = emptyMap()) =
        load(ConfigContext("lamps", directory, env::get))

    @Test
    fun `YAML is read from the default path`() {
        file(
            "apps/lamps.yaml",
            """
            # comment
            lamp: light.desk
            brightness: 42
            mode: on
            sensors:
              - binary_sensor.a
              - "binary_sensor.b"
            """.trimIndent(),
        )
        assertEquals(
            LampConfig("light.desk", 42, listOf("binary_sensor.a", "binary_sensor.b"), "on"),
            ConfigSource.file<LampConfig>().load(),
        )
    }

    @Test
    fun `JSON is read by extension, from the default or a given path`() {
        file("apps/lamps.json", """{"lamp": "light.json"}""")
        file("other.json", """{"lamp": "light.other"}""")
        assertEquals("light.json", ConfigSource.file<LampConfig>().load().lamp)
        assertEquals("light.other", ConfigSource.file<LampConfig>("other.json").load().lamp)
    }

    @Test
    fun `environment variables and values are sources too`() {
        val env = mapOf("LAMPS" to """{"lamp": "light.env"}""")
        assertEquals("light.env", ConfigSource.env<LampConfig>("LAMPS").load(env).lamp)
        assertEquals("x", ConfigSource.value(LampConfig("x")).load().lamp)
        assertContains(
            assertFailsWith<ConfigException> { ConfigSource.env<LampConfig>("MISSING").load() }.message!!,
            "MISSING is not set",
        )
    }

    @Test
    fun `an empty file means all defaults`() {
        file("apps/lamps.yaml", "# nothing yet\n")
        assertEquals(Defaults(5), ConfigSource.file<Defaults>().load())
    }

    @Test
    fun `problems are reported with the app and the file`() {
        fun failure() = assertFailsWith<ConfigException> { ConfigSource.file<LampConfig>().load() }.message!!

        assertContains(failure(), "No config file for app 'lamps'")
        listOf(
            "lamp: [unclosed",
            "brightness: 3",
            "lamp: a\ntypo: 1",
            "lamp: a\nbrightness: bright",
            "lamp: a\nbrightness: 900",
            "lamp: a\nlamp: b",
        ).forEach {
            file("apps/lamps.yaml", it)
            assertContains(failure(), "Invalid config of app 'lamps'", message = it)
        }
    }

    @Test
    fun `an app receives its config, and bad config fails only that app`() = runTest {
        file("apps/good.yaml", "lamp: light.good")
        file("apps/bad.yaml", "lamps: typo")
        val lamps = mutableListOf<String>()
        val fake = FakeHaTransport()
        withHearth(fake, configure = {
            configDirectory = directory
            app("good", ConfigSource.file<LampConfig>()) { lamps += it.lamp }
            app("bad", ConfigSource.file<LampConfig>()) { lamps += it.lamp }
        }) { hearth ->
            assertEquals(listOf("light.good"), lamps)
            assertEquals(AppState.Running, hearth.appStates.value["good"])
            assertEquals(AppState.Failed, hearth.appStates.value["bad"])
            assertIs<ConfigException>(hearth.appFailure("bad"))
        }
    }
}
