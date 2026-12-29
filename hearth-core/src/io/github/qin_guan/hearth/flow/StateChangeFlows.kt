package io.github.qin_guan.hearth.flow

import io.github.qin_guan.hearth.protocol.EntityState
import io.github.qin_guan.hearth.protocol.StateChange
import io.github.qin_guan.hearth.protocol.isOn
import io.github.qin_guan.hearth.protocol.newValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlin.time.Duration

/** Changes into the state [value]. Attribute-only updates while already in it also match. */
public fun Flow<StateChange>.toState(value: String): Flow<StateChange> =
    filter { it.new?.state == value }

/** Changes whose previous state was [value]. */
public fun Flow<StateChange>.fromState(value: String): Flow<StateChange> =
    filter { it.old?.state == value }

/** Changes from anything else to `on`. */
public fun Flow<StateChange>.turnedOn(): Flow<StateChange> =
    filter { !it.old.isOn && it.new.isOn }

/** Changes from `on` to anything else. */
public fun Flow<StateChange>.turnedOff(): Flow<StateChange> =
    filter { it.old.isOn && !it.new.isOn }

/**
 * NetDaemon's `WhenStateIsFor`: once [predicate] turns true for an entity and stays
 * true for [duration], emits the change that made it true.
 *
 * Each entity is timed separately. Changes that keep the predicate's result, such as
 * attribute updates, neither restart nor cancel a timer. A state that already matched
 * before collection started does not start one.
 */
public fun Flow<StateChange>.whenStateIsFor(
    duration: Duration,
    predicate: (EntityState?) -> Boolean,
): Flow<StateChange> = channelFlow {
    val timers = mutableMapOf<String, Job>()
    collect { change ->
        val matches = predicate(change.new)
        if (matches != predicate(change.old)) {
            timers.remove(change.entityId)?.cancel()
            if (matches) {
                timers[change.entityId] = launch {
                    delay(duration)
                    send(change)
                }
            }
        }
    }
}

/** The new state of each change as a number, skipping removals and non-numeric states. */
public fun Flow<StateChange>.numericValues(): Flow<Double> = mapNotNull { it.newValue }
