@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.event

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.protocol.Context
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

@Serializable
private data class Button(val command: String, val press: Int = 1)

class EventTest {
    private val fake = FakeHaTransport()

    @Test
    fun `events are decoded and unreadable ones skipped`() = runTest {
        withHearth(fake) { hearth ->
            val events = mutableListOf<Event>()
            val job = launch { hearth.events().toList(events) }
            runCurrent()

            fake.emit("subscribe_events", json("""{"data":{}}"""))
            fake.emit(
                "subscribe_events",
                json(
                    """{"event_type":"zha_event","data":{"command":"on"},"origin":"REMOTE",
                        "time_fired":"2026-03-01T12:00:00.123456+00:00","context":{"id":"c"}}""",
                ),
            )
            runCurrent()

            val expected = Event(
                type = "zha_event",
                data = json("""{"command":"on"}"""),
                origin = "REMOTE",
                timeFired = Instant.parse("2026-03-01T12:00:00.123456Z"),
                context = Context("c"),
            )
            assertEquals(listOf(expected), events)
            job.cancel()
        }
    }

    @Test
    fun `dataAs skips payloads that do not fit and keeps going`() = runTest {
        withHearth(fake) { hearth ->
            val buttons = mutableListOf<Button>()
            val job = launch { hearth.events("press").dataAs<Button>().toList(buttons) }
            runCurrent()

            listOf("""{"command":"a","extra":true}""", """{"press":2}""", """{"command":"b","press":[]}""", """{"command":"c","press":3}""")
                .forEach { fake.emit("subscribe_events", json("""{"event_type":"press","data":$it}""")) }
            runCurrent()

            assertEquals(listOf(Button("a"), Button("c", 3)), buttons)
            job.cancel()
        }
    }

    @Test
    fun `several types use one subscription each`() = runTest {
        val received = mutableListOf<String>()
        withHearth(fake, configure = {
            app("multi") {
                events("a", "b", "a").collect { received += it.type }
            }
        }) {
            // The state store holds one more; registry watchers are left out.
            val appAndStore = fake.subscriptionPayloads("subscribe_events")
                .count { it["event_type"]?.toString()?.contains("_registry_updated") != true }
            assertEquals(3, appAndStore)

            listOf("b", "c", "a").forEach { fake.emit("subscribe_events", json("""{"event_type":"$it"}""")) }
            runCurrent()

            assertEquals(listOf("a", "b"), received.sorted())
        }
    }
}
