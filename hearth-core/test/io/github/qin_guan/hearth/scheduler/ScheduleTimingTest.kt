@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.scheduler

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.HearthBuilder
import io.github.qin_guan.hearth.app.HearthApp
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ScheduleTimingTest {
    private val fake = FakeHaTransport().apply { rejectHelperCreation = true }
    private val runs = mutableListOf<String>()

    private suspend fun TestScope.schedules(
        start: String = "2026-03-01T12:00:00Z",
        configure: HearthBuilder.() -> Unit = {},
        schedule: HearthApp.() -> Unit,
        test: suspend () -> Unit,
    ) = withHearth(fake, Instant.parse(start), {
        app("a") { schedule() }
        configure()
    }) { test() }

    private fun HearthApp.record(): suspend () -> Unit = { runs += hearth.clock.now().toString() }

    @Test
    fun `runIn runs once after the delay and can be cancelled`() = runTest {
        schedules(schedule = {
            schedule.runIn(90.seconds, record())
            schedule.runIn(1.minutes, record()).cancel()
        }) {
            advanceTimeBy(89.seconds)
            assertEquals(emptyList(), runs)
            advanceTimeBy(1.days)
            assertEquals(listOf("2026-03-01T12:01:30Z"), runs)
        }
    }

    @Test
    fun `runAt accepts instants and local times, and runs past ones at once`() = runTest {
        schedules(
            configure = { timeZone = ZoneId.of("Europe/Berlin") },
            schedule = {
                schedule.runAt(Instant.parse("2026-03-01T11:00:00Z")) { runs += "past" }
                schedule.runAt(Instant.parse("2026-03-01T14:00:00Z"), record())
                schedule.runAt(LocalDateTime.parse("2026-03-01T13:30:00"), record())
            },
        ) {
            runCurrent()
            assertEquals(listOf("past"), runs)
            advanceTimeBy(3.hours)
            assertEquals(listOf("past", "2026-03-01T12:30:00Z", "2026-03-01T14:00:00Z"), runs)
        }
    }

    @Test
    fun `every defaults to one period from now`() = runTest {
        schedules(schedule = { schedule.every(10.minutes, block = record()) }) {
            advanceTimeBy(25.minutes)
            assertEquals(listOf("2026-03-01T12:10:00Z", "2026-03-01T12:20:00Z"), runs)
        }
    }

    @Test
    fun `every keeps to the start time's phase and skips missed runs`() = runTest {
        schedules(schedule = {
            schedule.every(1.hours, startingAt = Instant.parse("2026-03-01T08:15:00Z")) {
                runs += hearth.clock.now().toString()
                if (runs.size == 1) delay(150.minutes)
            }
        }) {
            advanceTimeBy(4.hours)
            assertEquals(
                listOf("2026-03-01T12:15:00Z", "2026-03-01T15:15:00Z"),
                runs,
            )
        }
    }

    @Test
    fun `every rejects a non-positive period`() = runTest {
        schedules(schedule = { assertFailsWith<IllegalArgumentException> { schedule.every(0.seconds) {} } }) {}
    }

    @Test
    fun `cron runs on each match and survives failures`() = runTest {
        schedules(schedule = {
            schedule.cron("*/20 * * * *") {
                runs += hearth.clock.now().toString()
                error("boom")
            }
        }) {
            advanceTimeBy(1.hours + 1.milliseconds)
            assertEquals(
                listOf("2026-03-01T12:20:00Z", "2026-03-01T12:40:00Z", "2026-03-01T13:00:00Z"),
                runs,
            )
        }
    }

    @Test
    fun `cron uses the configured zone across the spring transition`() = runTest {
        schedules(
            start = "2026-03-28T00:00:00Z",
            configure = { timeZone = ZoneId.of("Europe/Berlin") },
            schedule = { schedule.cron("0 7 * * *", record()) },
        ) {
            advanceTimeBy(2.days)
            assertEquals(listOf("2026-03-28T06:00:00Z", "2026-03-29T05:00:00Z"), runs)
        }
    }

    @Test
    fun `an invalid cron expression fails at once`() = runTest {
        schedules(schedule = { assertFailsWith<IllegalArgumentException> { schedule.cron("nope") {} } }) {}
    }

    private fun sun(vararg events: Pair<String, String>) = fake.setState(
        "sun.sun",
        "above_horizon",
        buildJsonObject {
            events.forEach { (attribute, time) -> put(attribute, time) }
        },
    )

    @Test
    fun `dawn, dusk, solar noon and solar midnight follow their attributes`() = runTest {
        sun(
            "next_dawn" to "2026-03-02T05:00:00+00:00",
            "next_dusk" to "2026-03-01T19:00:00+00:00",
            "next_noon" to "2026-03-02T11:00:00+00:00",
            "next_midnight" to "2026-03-01T23:00:00+00:00",
        )
        schedules(schedule = {
            schedule.atDawn((-10).minutes, record())
            schedule.atDusk(block = record())
            schedule.atSolarNoon(block = record())
            schedule.atSolarMidnight(5.minutes, record())
        }) {
            advanceTimeBy(23.hours + 30.minutes)
            assertEquals(
                listOf("2026-03-01T19:00:00Z", "2026-03-01T23:05:00Z", "2026-03-02T04:50:00Z", "2026-03-02T11:00:00Z"),
                runs,
            )
        }
    }

    @Test
    fun `starting between an event and its positive offset still runs that day`() = runTest {
        // Today's sunset was about 11:50; HA already reports tomorrow's.
        sun("next_setting" to "2026-03-02T11:51:00+00:00")
        schedules(schedule = { schedule.atSunset(30.minutes, record()) }) {
            advanceTimeBy(21.minutes + 1.seconds)
            assertEquals(listOf("2026-03-01T12:21:00Z"), runs)
            advanceTimeBy(1.days)
            assertEquals(listOf("2026-03-01T12:21:00Z", "2026-03-02T12:21:00Z"), runs)
        }
    }

    @Test
    fun `a positive offset that has already elapsed waits for the next event`() = runTest {
        sun("next_setting" to "2026-03-02T11:00:00+00:00")
        schedules(schedule = { schedule.atSunset(30.minutes, record()) }) {
            advanceTimeBy(22.hours)
            assertEquals(emptyList(), runs)
            advanceTimeBy(2.hours)
            assertEquals(listOf("2026-03-02T11:30:00Z"), runs)
        }
    }

    @Test
    fun `a jump of the wall clock is noticed within a minute`() = runTest {
        var jump = 0.hours
        schedules(
            configure = {
                val base = clock
                clock = object : kotlin.time.Clock {
                    override fun now() = base.now() + jump
                }
            },
            schedule = { schedule.runAt(Instant.parse("2026-03-01T18:00:00Z"), record()) },
        ) {
            jump = 7.hours
            advanceTimeBy(1.minutes + 1.seconds)
            assertEquals(1, runs.size)
        }
    }
}
