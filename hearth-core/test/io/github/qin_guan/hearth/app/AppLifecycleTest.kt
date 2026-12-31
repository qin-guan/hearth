@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.app

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.minutes

private const val TOGGLE = "input_boolean.hearth_my_app"

class AppLifecycleTest {
    private val fake = FakeHaTransport()

    @Test
    fun `a missing toggle is created and switched on`() = runTest {
        var started = false
        withHearth(fake, configure = { app("My App!") { started = true } }) { hearth ->
            assertEquals(TOGGLE, hearth.appToggleEntityId("My App!"))
            assertEquals("on", hearth.states.current(TOGGLE)?.state)
            assertEquals(true, started)
        }
    }

    @Test
    fun `an app still runs when the toggle cannot be created`() = runTest {
        fake.rejectHelperCreation = true
        var started = false
        withHearth(fake, configure = { app("My App") { started = true } }) {
            assertEquals(true, started)
        }
    }

    @Test
    fun `disabling stops jobs, schedules and subscriptions, and enabling restarts them`() = runTest {
        var starts = 0
        var ticks = 0
        var stopped = 0
        val events = mutableListOf<String>()
        withHearth(fake, configure = {
            app("My App") {
                starts++
                schedule.interval(1.minutes) { ticks++ }
                events("ping").onEach { events += it.data.getValue("n").jsonPrimitive.content }
                    .launchIn(this)
                launch {
                    try {
                        awaitCancellation()
                    } finally {
                        stopped++
                    }
                }
            }
        }) {
            fun ping(n: String) = fake.emit(
                "subscribe_events",
                buildJsonObject {
                    put("event_type", "ping")
                    put("data", buildJsonObject { put("n", n) })
                },
            )
            // The state store holds one subscription, the app a second one.
            assertEquals(2, fake.subscriptionCount)

            fake.setState(TOGGLE, "off")
            runCurrent()
            assertEquals(1, stopped)
            assertEquals(1, fake.subscriptionCount)
            advanceTimeBy(10.minutes)
            assertEquals(0, ticks)

            fake.setState(TOGGLE, "on")
            runCurrent()
            assertEquals(2, starts)
            assertEquals(2, fake.subscriptionCount)
            ping("after")
            runCurrent()
            assertEquals("after", events.last())
            advanceTimeBy(1.minutes + 1.minutes / 2)
            assertEquals(1, ticks)
        }
        assertEquals(2, stopped)
        assertEquals(0, fake.subscriptionCount)
    }

    @Test
    fun `failures in one coroutine or app do not affect the others`() = runTest {
        var alive = 0
        var healthy: HearthApp? = null
        withHearth(fake, configure = {
            app("broken") { error("startup failure") }
            app("healthy") {
                healthy = this
                launch { error("collector failure") }
                schedule.interval(1.minutes) { alive++ }
            }
        }) {
            advanceTimeBy(2.minutes + 1.minutes / 2)
            assertEquals(2, alive)
            assertNotNull(healthy)
        }
    }

    @Test
    fun `app helpers send service calls with targets`() = runTest {
        withHearth(fake, configure = {
            app("lights") {
                light("light.desk").turnOn(brightness = 10)
                notify("hi")
            }
        }) {
            val calls = fake.serviceCalls().map { it.toString() }
            val turnOn = """{"domain":"light","service":"turn_on","service_data":{"brightness":10},""" +
                """"target":{"entity_id":["light.desk"]}}"""
            val notify = """{"domain":"notify","service":"notify","service_data":{"message":"hi"}}"""
            assertEquals(true, turnOn in calls)
            assertEquals(true, notify in calls)
        }
    }
}
