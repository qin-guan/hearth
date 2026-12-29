@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.state

import io.github.qin_guan.hearth.FakeHaTransport
import io.github.qin_guan.hearth.protocol.EntityState
import io.github.qin_guan.hearth.protocol.StateChange
import io.github.qin_guan.hearth.stateChangedEvent
import io.github.qin_guan.hearth.withHearth
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class StateStoreTest {
    private val fake = FakeHaTransport().apply {
        setState("switch.kept", "off")
        setState("switch.changed", "off")
        setState("switch.removed", "on")
    }

    private fun reconnect() {
        fake.connected.value = false
        fake.connected.value = true
    }

    @Test
    fun `initial snapshot fills the cache without emitting changes`() = runTest {
        val seen = mutableListOf<StateChange>()
        withHearth(fake) { hearth ->
            val job = launch { hearth.states.changes.toList(seen) }
            runCurrent()
            assertEquals("on", hearth.states.current("switch.removed")?.state)
            assertEquals(emptyList(), seen)
            job.cancel()
        }
    }

    @Test
    fun `resync publishes differences including removals`() = runTest {
        withHearth(fake) { hearth ->
            val seen = mutableListOf<StateChange>()
            val job = launch { hearth.states.changes.toList(seen) }
            runCurrent()

            // Changed while offline: no events are delivered.
            fake.connected.value = false
            runCurrent()
            fake.states["switch.changed"] = EntityState("switch.changed", "on")
            fake.states["switch.added"] = EntityState("switch.added", "on")
            fake.states -= "switch.removed"
            fake.connected.value = true
            runCurrent()

            assertEquals(
                setOf("switch.changed" to "on", "switch.added" to "on", "switch.removed" to null),
                seen.map { it.entityId to it.new?.state }.toSet(),
            )
            assertEquals("off", seen.single { it.entityId == "switch.changed" }.old?.state)
            assertNull(hearth.states.current("switch.removed"))
            assertEquals(setOf("switch.kept", "switch.changed", "switch.added"), hearth.states.entityIds())
            job.cancel()
        }
    }

    @Test
    fun `an event that arrives during a resync is not overwritten by the older snapshot`() = runTest {
        withHearth(fake) { hearth ->
            val gate = CompletableDeferred<Unit>()
            fake.statesGate = gate
            reconnect()
            runCurrent() // snapshot taken, response still in flight
            fake.setState("switch.kept", "on")
            runCurrent()
            gate.complete(Unit)
            runCurrent()
            assertEquals("on", hearth.states.current("switch.kept")?.state)
        }
    }

    @Test
    fun `stale events are ignored`() = runTest {
        val older = EntityState("sensor.t", "1", lastUpdated = Instant.parse("2026-01-01T00:00:00Z"))
        val newer = EntityState("sensor.t", "2", lastUpdated = Instant.parse("2026-01-01T00:00:01.5+00:00"))
        fake.states["sensor.t"] = newer
        withHearth(fake) { hearth ->
            fake.emit("subscribe_events", stateChangedEvent("sensor.t", null, older))
            runCurrent()
            assertEquals(newer, hearth.states.current("sensor.t"))
        }
    }

    @Test
    fun `a stalled collector does not delay other collectors`() = runTest {
        withHearth(fake) { hearth ->
            val stalled = launch { hearth.states.changes.collect { awaitCancellation() } }
            val seen = mutableListOf<StateChange>()
            val job = launch { hearth.states.changes("switch.kept").toList(seen) }
            runCurrent()
            repeat(3000) { fake.setState("switch.kept", "v$it") }
            runCurrent()
            assertEquals("v2999", hearth.states.current("switch.kept")?.state)
            assertEquals("v0", seen.first().new?.state)
            stalled.cancel()
            job.cancel()
        }
    }
}
