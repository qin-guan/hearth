@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.qin_guan.hearth.flow

import io.github.qin_guan.hearth.protocol.EntityState
import io.github.qin_guan.hearth.protocol.StateChange
import io.github.qin_guan.hearth.protocol.isOn
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes

private fun state(value: String, level: Int = 0, id: String = "switch.a") =
    EntityState(id, value, buildJsonObject { put("level", level) })

private fun change(old: EntityState?, new: EntityState?) = StateChange((new ?: old)!!.entityId, old, new)

class StateChangeFlowsTest {
    private val on = change(state("off"), state("on"))
    private val off = change(state("on"), state("off"))
    private val attributeOnly = change(state("on", 1), state("on", 2))
    private val added = change(null, state("on"))
    private val removed = change(state("on"), null)
    private val all = flowOf(on, off, attributeOnly, added, removed)

    @Test
    fun `turnedOn and turnedOff match transitions only`() = runTest {
        assertEquals(listOf(on, added), all.turnedOn().toList())
        assertEquals(listOf(off, removed), all.turnedOff().toList())
    }

    @Test
    fun `toState and fromState match the new and old value`() = runTest {
        assertEquals(listOf(on, attributeOnly, added), all.toState("on").toList())
        assertEquals(listOf(on), all.fromState("off").toList())
    }

    private class Harness(scope: TestScope) {
        val source = MutableSharedFlow<StateChange>()
        val results = mutableListOf<StateChange>()
        val job = scope.launch { source.whenStateIsFor(5.minutes) { it.isOn }.toList(results) }
    }

    private suspend fun TestScope.harness(test: suspend Harness.() -> Unit) {
        val harness = Harness(this)
        runCurrent()
        harness.test()
        harness.job.cancel()
    }

    @Test
    fun `whenStateIsFor emits the triggering change after the duration`() = runTest {
        harness {
            source.emit(on)
            advanceTimeBy(4.minutes)
            assertEquals(emptyList(), results)
            advanceTimeBy(2.minutes)
            assertEquals(listOf(on), results)
        }
    }

    @Test
    fun `whenStateIsFor is cancelled when the predicate turns false`() = runTest {
        harness {
            source.emit(on)
            advanceTimeBy(4.minutes)
            source.emit(off)
            advanceTimeBy(10.minutes)
            assertEquals(emptyList(), results)
        }
    }

    @Test
    fun `attribute updates neither restart nor start a timer`() = runTest {
        harness {
            source.emit(attributeOnly) // already matching: no timer
            advanceTimeBy(10.minutes)
            assertEquals(emptyList(), results)

            source.emit(on)
            advanceTimeBy(4.minutes)
            source.emit(attributeOnly)
            advanceTimeBy(1.minutes)
            runCurrent()
            assertEquals(listOf(on), results)
        }
    }

    @Test
    fun `entities are timed independently`() = runTest {
        harness {
            val a = change(state("off", id = "switch.a"), state("on", id = "switch.a"))
            val b = change(state("off", id = "switch.b"), state("on", id = "switch.b"))
            val bOff = change(state("on", id = "switch.b"), state("off", id = "switch.b"))
            val c = change(state("off", id = "switch.c"), state("on", id = "switch.c"))
            source.emit(a)
            source.emit(b)
            advanceTimeBy(1.minutes)
            source.emit(bOff)
            source.emit(c)
            advanceTimeBy(10.minutes)
            assertEquals(listOf(a, c), results)
        }
    }
}
