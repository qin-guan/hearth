@file:OptIn(HearthInternalApi::class, ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class HearthLifecycleTest {
    private val fake = FakeHaTransport().apply { rejectHelperCreation = true }

    private fun homeAssistantZone(name: String) {
        fake.results["get_config"] = buildJsonObject { put("time_zone", name) }
    }

    /** A started Hearth that has no `timeZone` set, unlike the one of [withHearth]. */
    private suspend fun TestScope.started(configure: HearthBuilder.() -> Unit = {}): Hearth {
        val hearth = hearth {
            transport = fake
            dispatcher = StandardTestDispatcher(testScheduler)
            clock = virtualClock(Instant.parse("2026-03-01T12:00:00Z"))
            configure()
        }
        hearth.start()
        runCurrent()
        return hearth
    }

    @Test
    fun `schedules run in the time zone of Home Assistant`() = runTest {
        homeAssistantZone("Asia/Singapore") // UTC+8, so it is 20:00 there
        var seenAtStart: ZoneId? = null
        var runs = 0
        val hearth = started {
            app("a") {
                seenAtStart = hearth.timeZone
                schedule.daily("21:00") { runs++ }
            }
        }
        assertEquals(ZoneId.of("Asia/Singapore"), seenAtStart)
        advanceTimeBy(59.minutes)
        assertEquals(0, runs)
        advanceTimeBy(2.minutes)
        assertEquals(1, runs)
        hearth.stop()
    }

    @Test
    fun `an explicit time zone wins and Home Assistant is not asked`() = runTest {
        homeAssistantZone("Asia/Singapore")
        val hearth = started { timeZone = ZoneOffset.UTC }
        assertEquals(ZoneOffset.UTC, hearth.timeZone)
        assertEquals(0, fake.commandCount("get_config"))
        hearth.stop()
    }

    @Test
    fun `an unreadable time zone falls back to the JVM's`() = runTest {
        for (broken in listOf<() -> Unit>(
            { homeAssistantZone("Mars/Olympus_Mons") },
            { fake.results.remove("get_config") },
            { fake.failingCommands += "get_config" },
        )) {
            broken()
            val hearth = started()
            assertEquals(ZoneId.systemDefault(), hearth.timeZone)
            hearth.stop()
        }
    }

    @Test
    fun `run returns once stop is called from elsewhere`() {
        val running = CompletableDeferred<Unit>()
        assertRunReturnsAfterStop(running) {
            manageAppToggles = false
            app("a") { running.complete(Unit) }
        }
    }

    @Test
    fun `stop also ends a run that is still connecting`() {
        val connecting = CompletableDeferred<Unit>()
        fake.statesGate = CompletableDeferred()
        fake.onCommand = { if (it == "get_states") connecting.complete(Unit) }
        assertRunReturnsAfterStop(connecting) {}
    }

    private fun assertRunReturnsAfterStop(reached: CompletableDeferred<Unit>, configure: HearthBuilder.() -> Unit) {
        val hearth = hearth {
            transport = fake
            timeZone = ZoneOffset.UTC
            configure()
        }
        var failure: Throwable? = null
        val runner = thread(isDaemon = true) { failure = runCatching { hearth.run() }.exceptionOrNull() }
        runBlocking {
            withTimeout(10.seconds) { reached.await() }
            hearth.stop()
        }
        runner.join(10_000)
        assertFalse(runner.isAlive)
        assertNull(failure)
    }
}
