@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.scheduler

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class SchedulerTest {
    private val fake = FakeHaTransport().apply {
        rejectHelperCreation = true
    }

    @Test
    fun `daily runs at the given time each day`() = runTest {
        var runs = 0
        // The virtual clock starts at 12:00 UTC.
        withHearth(fake, configure = { app("a") { schedule.daily("12:30") { runs++ } } }) {
            advanceTimeBy(29.minutes)
            assertEquals(0, runs)
            advanceTimeBy(1.minutes + 1.seconds)
            assertEquals(1, runs)
            advanceTimeBy(23.hours)
            assertEquals(1, runs)
            advanceTimeBy(1.hours)
            assertEquals(2, runs)
        }
    }

    @Test
    fun `a time already past today runs tomorrow`() = runTest {
        var runs = 0
        withHearth(fake, configure = { app("a") { schedule.daily("11:00") { runs++ } } }) {
            advanceTimeBy(22.hours)
            assertEquals(0, runs)
            advanceTimeBy(1.hours + 1.seconds)
            assertEquals(1, runs)
        }
    }

    @Test
    fun `interval repeats and survives a failing run`() = runTest {
        var runs = 0
        withHearth(fake, configure = {
            app("a") {
                schedule.interval(10.minutes) {
                    runs++
                    error("boom")
                }
            }
        }) {
            advanceTimeBy(31.minutes)
            assertEquals(3, runs)
        }
    }

    @Test
    fun `interval rejects a non-positive period`() = runTest {
        var failure: Throwable? = null
        withHearth(fake, configure = {
            app("a") { failure = assertFailsWith<IllegalArgumentException> { schedule.interval(0.seconds) {} } }
        }) {
            assertEquals("Interval must be positive, was 0s", failure?.message)
        }
    }

    @Test
    fun `sunset runs with its offset and then waits for the next event`() = runTest {
        fun sun(setting: String) = fake.setState(
            "sun.sun",
            "above_horizon",
            buildJsonObject {
                put("next_setting", setting)
            },
        )
        sun("2026-03-01T18:00:00.000123+00:00")
        val runs = mutableListOf<Instant>()
        withHearth(fake, configure = {
            app("a") { schedule.atSunset((-30).minutes) { runs += hearth.clock.now() } }
        }) {
            advanceTimeBy(5.hours + 29.minutes)
            assertEquals(0, runs.size)
            advanceTimeBy(1.minutes + 1.seconds)
            assertEquals(1, runs.size)
            advanceTimeBy(1.hours)
            sun("2026-03-02T18:00:00+00:00")
            advanceTimeBy(22.hours)
            assertEquals(1, runs.size)
            advanceTimeBy(1.hours)
            assertEquals(2, runs.size)
        }
    }
}
