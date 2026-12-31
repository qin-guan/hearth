@file:OptIn(ExperimentalCoroutinesApi::class, HearthInternalApi::class)

package io.github.qin_guan.hearth.app

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.HearthBuilder
import io.github.qin_guan.hearth.HearthInternalApi
import io.github.qin_guan.hearth.hearth
import io.github.qin_guan.hearth.transport.HaTransport
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** A fake that also manages input_boolean helpers. */
private class HelperTransport(
    private val fake: FakeHaTransport,
    private val helperIds: List<String>,
) : HaTransport by fake {
    val deleted = mutableListOf<JsonObject>()

    override suspend fun command(type: String, payload: JsonObject): JsonElement = when (type) {
        "input_boolean/list" -> buildJsonArray {
            helperIds.forEach { id ->
                addJsonObject {
                    put("id", id)
                    put("name", id)
                }
            }
        }

        "input_boolean/delete" -> JsonNull.also { deleted += payload }

        else -> fake.command(type, payload)
    }
}

class AppModelTest {
    private val fake = FakeHaTransport()

    private fun created() = fake.commands.filter { it.first == "input_boolean/create" }
        .map { it.second.getValue("name").jsonPrimitive.content }

    private class Recording(private val log: MutableList<String>) : Automation {
        override suspend fun HearthApp.start() {
            log += "start $name"
            onStop { log += "stop $name" }
        }
    }

    @Test
    fun `class-based apps and app values can be registered`() = runTest {
        val log = mutableListOf<String>()
        val evening = automation("evening") { log += "start $name" }
        val morning = automation("morning", Recording(log))
        withHearth(fake, configure = {
            app("class", Recording(log))
            apps(evening, morning)
        }) {}
        assertEquals(listOf("start class", "start evening", "start morning"), log.filter { it.startsWith("start") })
        assertEquals(setOf("stop class", "stop morning"), log.filter { it.startsWith("stop") }.toSet())
    }

    @Test
    fun `names and toggle ids must be unique`() {
        assertFailsWith<IllegalArgumentException> {
            hearth {
                token = "t"
                app("a") {}
                apps(automation("a") {})
            }
        }
        assertFailsWith<IllegalArgumentException> {
            hearth {
                token = "t"
                app("my app") {}
                app("my-app") {}
            }
        }
    }

    @Test
    fun `stop hooks run in reverse order, after the app's coroutines, despite failures and hangs`() = runTest {
        val log = mutableListOf<String>()
        var hungFor = 0L
        withHearth(fake, configure = {
            stopTimeout = 3.seconds
            app("a") {
                onStop { log += "first" }
                onStop {
                    val from = testScheduler.currentTime
                    try {
                        awaitCancellation()
                    } finally {
                        hungFor = testScheduler.currentTime - from
                    }
                }
                onStop { error("boom") }
                onStop {
                    delay(1.seconds)
                    fireEvent("bye")
                    log += "last"
                }
                launch {
                    try {
                        awaitCancellation()
                    } finally {
                        log += "cancelled"
                    }
                }
            }
        }) {}
        assertEquals(listOf("cancelled", "last", "first"), log)
        assertEquals(3000, hungFor)
        assertTrue(fake.commands.any { it.first == "fire_event" })
    }

    @Test
    fun `disabling an app runs its hooks once`() = runTest {
        val log = mutableListOf<String>()
        withHearth(fake, configure = { app("a", Recording(log)) }) {
            fake.setState("input_boolean.hearth_a", "off")
            runCurrent()
            assertEquals(listOf("start a", "stop a"), log)
        }
        assertEquals(listOf("start a", "stop a"), log)
    }

    @Test
    fun `app states follow the lifecycle`() = runTest {
        lateinit var states: kotlinx.coroutines.flow.StateFlow<Map<String, AppState>>
        var stopped = false
        var cancelled = false
        withHearth(fake, configure = {
            app("slow") { delay(10.seconds) }
            app("broken") {
                onStop { stopped = true }
                launch {
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }
                runCurrent()
                error("nope")
            }
        }) { hearth ->
            states = hearth.appStates
            assertEquals(AppState.Starting, states.value["slow"])
            assertEquals(AppState.Failed, states.value["broken"])
            assertEquals("nope", hearth.appFailure("broken")?.message)
            assertTrue(stopped && cancelled)
            advanceTimeBy(11.seconds)
            assertEquals(AppState.Running, states.value["slow"])
            fake.setState("input_boolean.hearth_slow", "off")
            runCurrent()
            assertEquals(AppState.Disabled, states.value["slow"])
            fake.setState("input_boolean.hearth_slow", "on")
            runCurrent()
            assertEquals(AppState.Starting, states.value["slow"])
        }
        assertEquals(mapOf("slow" to AppState.Stopped, "broken" to AppState.Stopped), states.value)
    }

    @Test
    fun `focus limits which apps run`() = runTest {
        val started = mutableListOf<String>()
        withHearth(fake, configure = {
            cleanupOrphanToggles = true
            getenv = { name -> "c, ".takeIf { name == "HEARTH_FOCUS" } }
            focus("a")
            listOf("a", "b", "c").forEach { app(it) { started += it } }
        }) { hearth ->
            assertEquals(listOf("a", "c"), started)
            assertEquals(AppState.Disabled, hearth.appStates.value["b"])
        }
        assertEquals(listOf("hearth_a", "hearth_c"), created())
        assertTrue(fake.commands.none { it.first == "input_boolean/list" })
    }

    @Test
    fun `unmanaged toggles are neither created nor watched`() = runTest {
        fake.setState("input_boolean.hearth_a", "off")
        var started = false
        withHearth(fake, configure = {
            manageAppToggles = false
            app("a") { started = true }
        }) {
            assertTrue(started)
        }
        assertEquals(emptyList(), created())
    }

    @Test
    fun `an environment prefixes toggle ids`() = runTest {
        var starts = 0
        withHearth(fake, configure = {
            environment = "Dev"
            app("My App") { starts++ }
        }) { hearth ->
            assertEquals("input_boolean.dev_hearth_my_app", hearth.appToggleEntityId("My App"))
            fake.setState("input_boolean.hearth_my_app", "off")
            runCurrent()
            assertEquals(AppState.Running, hearth.appStates.value["My App"])
        }
        assertEquals(1, starts)
        assertEquals(listOf("dev_hearth_my_app"), created())
    }

    private suspend fun kotlinx.coroutines.test.TestScope.deletedHelpers(
        configure: HearthBuilder.() -> Unit,
    ): List<String> {
        val transport = HelperTransport(
            fake,
            listOf("hearth_kept", "hearth_old", "dev_hearth_kept", "dev_hearth_old", "vacation_mode"),
        )
        withHearth(fake, configure = {
            this.transport = transport
            app("kept") {}
            configure()
        }) {}
        return transport.deleted.map { it.getValue("input_boolean_id").jsonPrimitive.content }
    }

    @Test
    fun `orphaned toggles are removed only when asked`() = runTest {
        assertEquals(emptyList(), deletedHelpers {})
        assertEquals(listOf("hearth_old"), deletedHelpers { cleanupOrphanToggles = true })
        assertEquals(
            listOf("dev_hearth_old"),
            deletedHelpers {
                cleanupOrphanToggles = true
                environment = "dev"
            },
        )
        assertEquals(
            emptyList(),
            deletedHelpers {
                cleanupOrphanToggles = true
                manageAppToggles = false
            },
        )
    }

    @Test
    fun `apps restart around a reconnect when configured`() = runTest {
        val log = mutableListOf<String>()
        withHearth(fake, configure = {
            restartAppsOnReconnect = true
            app("a", Recording(log))
        }) { hearth ->
            fake.connected.value = false
            runCurrent()
            assertEquals(listOf("start a", "stop a"), log)
            assertEquals(AppState.Stopped, hearth.appStates.value["a"])
            fake.statesGate = kotlinx.coroutines.CompletableDeferred()
            fake.connected.value = true
            runCurrent()
            assertEquals(2, log.size, "waits for the state resync")
            fake.statesGate?.complete(Unit)
            runCurrent()
            assertEquals(listOf("start a", "stop a", "start a"), log)
            assertEquals(AppState.Running, hearth.appStates.value["a"])
        }
    }

    @Test
    fun `apps keep running through a reconnect by default`() = runTest {
        val log = mutableListOf<String>()
        withHearth(fake, configure = { app("a", Recording(log)) }) {
            fake.connected.value = false
            runCurrent()
            fake.connected.value = true
            runCurrent()
            assertEquals(listOf("start a"), log)
        }
    }

    @Test
    fun `a healthy app has no failure`() = runTest {
        withHearth(fake, configure = { app("a") {} }) { hearth ->
            assertNull(hearth.appFailure("a"))
            assertIs<AppState>(hearth.appStates.value["a"])
        }
    }
}
