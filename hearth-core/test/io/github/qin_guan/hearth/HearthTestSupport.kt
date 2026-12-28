@file:OptIn(HearthInternalApi::class, ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import java.time.ZoneOffset
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** A wall clock that follows the test's virtual time. */
fun TestScope.virtualClock(start: Instant): Clock = object : Clock {
    override fun now(): Instant = start + currentTime.milliseconds
}

/** Runs [test] against a started Hearth backed by [fake], and stops it afterwards. */
suspend fun TestScope.withHearth(
    fake: FakeHaTransport,
    start: Instant = Instant.parse("2026-03-01T12:00:00Z"),
    configure: HearthBuilder.() -> Unit = {},
    test: suspend (Hearth) -> Unit,
) {
    val hearth = hearth {
        transport = fake
        dispatcher = StandardTestDispatcher(testScheduler)
        clock = virtualClock(start)
        timeZone = ZoneOffset.UTC
        configure()
    }
    hearth.start()
    runCurrent()
    try {
        test(hearth)
    } finally {
        hearth.stop()
    }
}
