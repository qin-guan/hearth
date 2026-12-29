@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.trigger

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class TriggersTest {
    private val fake = FakeHaTransport()

    @Test
    fun `builders produce Home Assistant's trigger syntax`() {
        val cases = mapOf(
            Triggers.state("a.b", to = "on") to """{"platform":"state","entity_id":"a.b","to":"on"}""",
            Triggers.state(
                listOf("a.b", "a.c"),
                attribute = "brightness",
                notTo = listOf("1"),
                notFrom = listOf("2", "3"),
                heldFor = 1.minutes,
            ) to """{"platform":"state","entity_id":["a.b","a.c"],"attribute":"brightness",""" +
                """"not_to":["1"],"not_from":["2","3"],"for":{"seconds":60}}""",
            Triggers.event("zha_event") to """{"platform":"event","event_type":"zha_event"}""",
            Triggers.event("e", buildJsonObject { put("k", "v") }) to
                """{"platform":"event","event_type":"e","event_data":{"k":"v"}}""",
            Triggers.timePattern(minutes = "/5") to """{"platform":"time_pattern","minutes":"/5"}""",
            Triggers.timePattern("1", "2", "3") to
                """{"platform":"time_pattern","hours":"1","minutes":"2","seconds":"3"}""",
            Triggers.mqtt("home/button") to """{"platform":"mqtt","topic":"home/button"}""",
            Triggers.mqtt("t", "p") to """{"platform":"mqtt","topic":"t","payload":"p"}""",
            Triggers.sun(Triggers.SunEvent.Sunrise) to """{"platform":"sun","event":"sunrise"}""",
            Triggers.sun(Triggers.SunEvent.Sunset, (-90).minutes) to
                """{"platform":"sun","event":"sunset","offset":"-01:30:00"}""",
            Triggers.sun(Triggers.SunEvent.Sunset, 45.seconds) to
                """{"platform":"sun","event":"sunset","offset":"00:00:45"}""",
            Triggers.homeassistant(Triggers.LifecycleEvent.Shutdown) to
                """{"platform":"homeassistant","event":"shutdown"}""",
            Triggers.webhook("hook") to """{"platform":"webhook","webhook_id":"hook"}""",
            Triggers.webhook("hook", listOf("GET"), localOnly = false) to
                """{"platform":"webhook","webhook_id":"hook","allowed_methods":["GET"],"local_only":false}""",
        )

        cases.forEach { (trigger, expected) -> assertEquals(expected, trigger.toString()) }
    }

    @Test
    fun `builders reject impossible triggers`() {
        assertFailsWith<IllegalArgumentException> { Triggers.timePattern() }
        assertFailsWith<IllegalArgumentException> { Triggers.state(emptyList()) }
        assertFailsWith<IllegalArgumentException> { Triggers.state("a.b", to = "x", notTo = listOf("y")) }
        assertFailsWith<IllegalArgumentException> { Triggers.state("a.b", from = "x", notFrom = listOf("y")) }
    }

    @Test
    fun `firings are parsed`() = runTest {
        withHearth(fake) { hearth ->
            val firings = mutableListOf<TriggerFiring>()
            val job = launch { hearth.onTrigger(Triggers.state("a.b")).toList(firings) }
            runCurrent()

            fun emit(text: String) =
                fake.emit("subscribe_trigger", Json.parseToJsonElement(text).jsonObject)
            emit("""{"variables":{}}""")
            emit(
                """{"variables":{"trigger":{"platform":"state","entity_id":"a.b",
                    "from_state":{"entity_id":"a.b","state":"off","last_reported":"2026-03-01T12:00:00+00:00"},
                    "to_state":{"entity_id":"a.b","state":"on"},"for":null,"description":"state of a.b"}},
                    "context":{"id":"c","parent_id":"p","user_id":null}}""",
            )
            emit("""{"variables":{"trigger":{"platform":"mqtt","payload":"hi","from_state":null}},"context":null}""")
            runCurrent()

            val (state, mqtt) = firings
            assertEquals("state", state.platform)
            assertEquals("a.b", state.entityId)
            assertEquals("off", state.fromState?.state)
            assertEquals("on", state.toState?.state)
            assertEquals("state of a.b", state.description)
            assertEquals("p", state.context?.parentId)
            assertEquals("mqtt", mqtt.platform)
            assertNull(mqtt.fromState)
            assertNull(mqtt.context)
            assertEquals("hi", mqtt.raw["payload"]?.jsonPrimitive?.content)
            job.cancel()
        }
    }
}
