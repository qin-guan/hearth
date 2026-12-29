package io.github.qin_guan.hearth.test

import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.flow.turnedOn
import io.github.qin_guan.hearth.flow.whenStateIsFor
import io.github.qin_guan.hearth.mqtt.MqttEntityManager
import io.github.qin_guan.hearth.protocol.Target
import io.github.qin_guan.hearth.protocol.isOff
import io.github.qin_guan.hearth.tts.TtsEngine
import io.github.qin_guan.hearth.tts.TtsQueue
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val MOTION = "binary_sensor.hallway_motion"
private const val LAMP = "light.hallway"
private const val TOGGLE = "input_boolean.hearth_motion_lights"

private fun HearthApp.motionLights() {
    val motion = binarySensor(MOTION)
    val lamp = light(LAMP)

    motion.stateChanges()
        .turnedOn()
        .onEach { lamp.turnOn(brightness = 200) }
        .launchIn(this)

    motion.stateChanges()
        .whenStateIsFor(5.minutes) { it.isOff }
        .onEach { lamp.turnOff() }
        .launchIn(this)
}

private fun motionTest(block: suspend HearthTestScope.() -> Unit) = runHearthTest(
    configure = { app("motion lights") { motionLights() } },
    given = {
        simulateServices = true
        setState(MOTION, "off")
        setState(LAMP, "off")
    },
    block = block,
)

class ExampleAutomationsTest {

    @Test
    fun `motion light turns off only after five quiet minutes`() = motionTest {
        ha.setState(MOTION, "on")
        runCurrent()
        val call = assertServiceCalled("light", "turn_on", LAMP)
        assertEquals("200", call.data.getValue("brightness").jsonPrimitive.content)
        assertEquals("on", ha.state(LAMP)?.state)

        ha.setState(MOTION, "off")
        advanceTimeBy(4.minutes)
        ha.setState(MOTION, "on")
        advanceTimeBy(10.minutes)
        assertServiceNotCalled("light", "turn_off")

        ha.setState(MOTION, "off")
        advanceTimeBy(5.minutes - 1.seconds)
        assertServiceNotCalled("light", "turn_off")
        advanceTimeBy(1.seconds)
        assertServiceCalled("light", "turn_off", LAMP)
        awaitState(LAMP, "off")
    }

    @Test
    fun `an app can be disabled and enabled with its toggle`() = motionTest {
        assertEquals("on", ha.state(TOGGLE)?.state)

        hearth.callService("input_boolean", "turn_off", target = Target.entities(TOGGLE))
        runCurrent()
        ha.setState(MOTION, "on")
        runCurrent()
        assertServiceNotCalled("light", "turn_on")

        ha.setState(MOTION, "off")
        ha.setState(TOGGLE, "on")
        runCurrent()
        ha.setState(MOTION, "on")
        runCurrent()
        assertServiceCalled("light", "turn_on", LAMP)
    }

    @Test
    fun `a daily schedule fires at its virtual time`() = runHearthTest(
        configure = { app("reminder") { schedule.daily("22:30") { notify("Doors check") } } },
        start = Instant.parse("2026-01-01T22:00:00Z"),
    ) {
        advanceTimeBy(29.minutes)
        assertServiceNotCalled("notify", "notify")
        advanceTimeBy(1.minutes)
        assertEquals(Instant.parse("2026-01-01T22:30:00Z"), now)
        assertServiceCalled("notify", "notify")

        advanceTimeBy(24.hours)
        assertEquals(2, serviceCalls("notify", "notify").size)
    }

    @Test
    fun `schedules follow the time zone Home Assistant reports`() = runHearthTest(
        configure = { app("reminder") { schedule.daily("22:30") { notify("Doors check") } } },
        given = { config = buildJsonObject { put("time_zone", "Asia/Singapore") } },
        start = Instant.parse("2026-01-01T14:00:00Z"), // 22:00 there
    ) {
        assertEquals(ZoneId.of("Asia/Singapore"), hearth.timeZone)
        advanceTimeBy(30.minutes)
        assertServiceCalled("notify", "notify")
    }

    @Test
    fun `states are reloaded after a reconnect`() = motionTest {
        ha.disconnect()
        runCurrent()
        ha.setState(MOTION, "on")
        runCurrent()
        assertServiceNotCalled("light", "turn_on")

        ha.reconnect()
        runCurrent()
        assertServiceCalled("light", "turn_on", LAMP)
    }

    @Test
    fun `mqtt commands and announcements work end to end`() = runHearthTest(
        configure = {
            app("pump") {
                val mqtt = MqttEntityManager(hearth)
                val tts = TtsQueue(hearth, this)
                mqtt.create("switch.pump")
                mqtt.commands("switch.pump")
                    .onEach {
                        mqtt.setState("switch.pump", it)
                        tts.speak("media_player.kitchen", "Pump $it", TtsEngine.Speak("tts.piper"))
                    }
                    .launchIn(this)
            }
        },
    ) {
        ha.receiveMqtt("homeassistant/switch/pump/set", "ON")
        runCurrent()

        assertEquals(2, serviceCalls("mqtt", "publish").size)
        assertServiceCalled("tts", "speak", "tts.piper")
    }
}
