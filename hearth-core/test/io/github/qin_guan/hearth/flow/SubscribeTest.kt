@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.flow

// Star imports on purpose: kotlinx has its own (hidden-away) `subscribe`, which must not clash.
import io.github.qin_guan.hearth.*
import io.github.qin_guan.hearth.flow.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class SubscribeTest {
    @Test
    fun `a failing action, including a timeout, does not end the subscription`() = runTest {
        val source = MutableSharedFlow<Int>()
        val handled = mutableListOf<Int>()
        val job = source.subscribe(this) {
            when (it) {
                1 -> error("boom")
                2 -> withTimeout(1.seconds) { awaitCancellation() }
                else -> handled += it
            }
        }

        // Subscribed already: nothing is lost even without running the dispatcher first.
        (1..3).forEach { source.emit(it) }
        advanceTimeBy(2.seconds)
        runCurrent()

        assertEquals(listOf(3), handled)
        assertTrue(job.isActive)
        job.cancel()
    }

    @Test
    fun `actions run one at a time in order`() = runTest {
        val log = mutableListOf<String>()
        flowOf(1, 2).subscribe(this) {
            log += "start $it"
            delay(1.seconds)
            log += "end $it"
        }.join()

        assertEquals(listOf("start 1", "end 1", "start 2", "end 2"), log)
    }

    @Test
    fun `cancelling the subscription cancels the running action`() = runTest {
        var cancelled = false
        val job = flowOf(1).subscribe(this) {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        runCurrent()

        job.cancelAndJoin()

        assertTrue(cancelled)
    }

    @Test
    fun `concurrent subscriptions are bounded and isolate failures`() = runTest {
        var running = 0
        var peak = 0
        var finished = 0
        val job = (1..10).asFlow().subscribeConcurrent(this, maxConcurrency = 3) {
            running++
            peak = maxOf(peak, running)
            try {
                delay(1.seconds)
                if (it == 2) error("boom")
                finished++
            } finally {
                running--
            }
        }

        job.join()

        assertEquals(3, peak)
        assertEquals(9, finished)
        assertEquals(4_000, currentTime)
    }

    @Test
    fun `inside an app, subscriptions belong to the app`() = runTest {
        val fake = FakeHaTransport()
        val toggle = "input_boolean.hearth_motion"
        var turnedOn = 0
        var concurrent = 0
        withHearth(fake, configure = {
            app("motion") {
                binarySensor("binary_sensor.motion").stateChanges()
                    .turnedOn()
                    .subscribe {
                        turnedOn++
                        error("still subscribed afterwards")
                    }
                // Also from a child coroutine of the app.
                launch {
                    entity("binary_sensor.motion").stateChanges().subscribeConcurrent { concurrent++ }
                }
            }
        }) {
            fun motion() {
                fake.setState("binary_sensor.motion", "on")
                fake.setState("binary_sensor.motion", "off")
                runCurrent()
            }
            motion()
            motion()
            assertEquals(2, turnedOn)
            assertEquals(4, concurrent)

            fake.setState(toggle, "off")
            runCurrent()
            motion()
            assertEquals(2, turnedOn)
            assertEquals(4, concurrent)
        }
    }
}
