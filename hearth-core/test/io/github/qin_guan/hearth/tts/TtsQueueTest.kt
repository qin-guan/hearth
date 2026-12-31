@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.tts

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val PLAYER = "media_player.kitchen"

class TtsQueueTest {
    private val fake = FakeHaTransport()
    private val piper = TtsEngine.Speak("tts.piper")

    private fun calls() = fake.serviceCalls().map { it.toString() }

    private fun playing(duration: Int? = null) = fake.setState(
        PLAYER,
        "playing",
        buildJsonObject { if (duration != null) put("media_duration", duration) },
    )

    @Test
    fun `tts speak targets the engine and names the player`() = runTest {
        withHearth(fake) { hearth ->
            TtsQueue(hearth, backgroundScope).speak(
                PLAYER,
                "hi",
                piper,
                language = "en",
                cache = false,
                options = buildJsonObject { put("voice", "amy") },
            )
            runCurrent()

            assertEquals(
                """{"domain":"tts","service":"speak","service_data":{"message":"hi","cache":false,""" +
                    """"language":"en","options":{"voice":"amy"},"media_player_entity_id":"$PLAYER"},""" +
                    """"target":{"entity_id":["tts.piper"]}}""",
                calls().single(),
            )
        }
    }

    @Test
    fun `legacy say targets the player`() = runTest {
        withHearth(fake) { hearth ->
            TtsQueue(hearth, backgroundScope).speak(PLAYER, "hi", TtsEngine.Say("google_translate_say"))
            runCurrent()

            assertEquals(
                """{"domain":"tts","service":"google_translate_say",""" +
                    """"service_data":{"message":"hi","cache":true},"target":{"entity_id":["$PLAYER"]}}""",
                calls().single(),
            )
        }
    }

    @Test
    fun `the next announcement waits until the player stops`() = runTest {
        withHearth(fake) { hearth ->
            val queue = TtsQueue(hearth, backgroundScope)
            val first = queue.speak(PLAYER, "one", piper)
            val second = queue.speak(PLAYER, "two", piper)
            runCurrent()

            playing()
            advanceTimeBy(30.seconds)
            assertEquals(1, calls().size)
            fake.setState(PLAYER, "idle")
            runCurrent()

            assertTrue(first.isCompleted && !first.isCancelled)
            assertEquals(2, calls().size)
            assertEquals(false, second.isCompleted)
        }
    }

    @Test
    fun `media duration ends the wait if the player keeps playing`() = runTest {
        withHearth(fake) { hearth ->
            fake.setState(PLAYER, "playing", buildJsonObject { put("media_title", "music") })
            runCurrent()
            val queue = TtsQueue(hearth, backgroundScope)
            queue.speak(PLAYER, "one", piper)
            queue.speak(PLAYER, "two", piper)
            runCurrent()

            playing(duration = 4)
            advanceTimeBy(4.seconds)
            assertEquals(1, calls().size)
            advanceTimeBy(1.seconds)
            assertEquals(2, calls().size)
        }
    }

    @Test
    fun `a player that never starts or never stops does not block the queue`() = runTest {
        withHearth(fake) { hearth ->
            val queue = TtsQueue(hearth, backgroundScope, startTimeout = 5.seconds, playbackTimeout = 20.seconds)
            queue.speak(PLAYER, "one", piper)
            queue.speak(PLAYER, "two", piper)
            queue.speak(PLAYER, "three", piper)
            advanceTimeBy(6.seconds)
            assertEquals(2, calls().size)

            playing()
            advanceTimeBy(19.seconds)
            assertEquals(2, calls().size)
            advanceTimeBy(2.seconds)
            assertEquals(3, calls().size)
        }
    }

    @Test
    fun `cancelled and overflowing announcements are not spoken`() = runTest {
        withHearth(fake) { hearth ->
            val queue = TtsQueue(hearth, backgroundScope, capacity = 2, startTimeout = 1.seconds)
            queue.speak(PLAYER, "one", piper)
            runCurrent()
            val dropped = queue.speak(PLAYER, "two", piper)
            queue.speak(PLAYER, "three", piper)
            val overflow = queue.speak(PLAYER, "four", piper)
            assertTrue(overflow.isCancelled)
            dropped.cancel()
            advanceTimeBy(10.seconds)

            assertEquals(listOf("one", "three"), calls().map { it.substringAfter("\"message\":\"").substringBefore('"') })
        }
    }

    @Test
    fun `a failed call is skipped and cancelling the queue cancels what is pending`() = runTest {
        withHearth(fake) { hearth ->
            val scope = CoroutineScope(coroutineContext + Job())
            val queue = TtsQueue(hearth, scope)
            fake.failingServiceCalls = 1
            val failed = queue.speak(PLAYER, "one", piper)
            val current = queue.speak(PLAYER, "two", piper)
            val pending = queue.speak(PLAYER, "three", piper)
            runCurrent()
            assertTrue(failed.isCancelled)
            assertEquals(2, calls().size)

            scope.cancel()
            runCurrent()

            assertTrue(current.isCancelled)
            assertTrue(pending.isCancelled)
            assertTrue(queue.speak(PLAYER, "four", piper).isCancelled)
        }
    }
}
