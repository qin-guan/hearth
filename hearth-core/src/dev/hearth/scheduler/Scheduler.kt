package dev.hearth.scheduler

import dev.hearth.json.string
import dev.hearth.state.StateStore
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.time.LocalTime
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant

/**
 * Time-based automations. Every schedule returns a [Job] that can be cancelled, and
 * is cancelled with the app that created it.
 *
 * Times of day are interpreted in the zone configured on the builder (the JVM's zone
 * by default), which is not necessarily the one configured in Home Assistant. Sun
 * events come from the `sun.sun` entity, so they follow HA's configured location.
 */
public class Scheduler internal constructor(
    private val states: StateStore,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val zone: ZoneId,
) {
    private val log = LoggerFactory.getLogger(Scheduler::class.java)

    /** Runs [block] every day at [time]. */
    public fun daily(time: LocalTime, block: suspend () -> Unit): Job = scope.launch {
        while (true) {
            sleepUntil(nextOccurrence(time))
            runGuarded("daily@$time", block)
        }
    }

    /** Runs [block] every day at [time], given as `HH:mm` or `HH:mm:ss`. */
    public fun daily(time: String, block: suspend () -> Unit): Job = daily(LocalTime.parse(time), block)

    /** Runs [block] repeatedly, waiting [every] before each run. */
    public fun interval(every: Duration, block: suspend () -> Unit): Job {
        require(every.isPositive()) { "Interval must be positive, was $every" }
        return scope.launch {
            while (true) {
                delay(every)
                runGuarded("interval@$every", block)
            }
        }
    }

    /** Runs [block] at sunrise every day. A negative [offset] runs before sunrise. */
    public fun atSunrise(offset: Duration = Duration.ZERO, block: suspend () -> Unit): Job =
        solar("next_rising", offset, block)

    /** Runs [block] at sunset every day. A negative [offset] runs before sunset. */
    public fun atSunset(offset: Duration = Duration.ZERO, block: suspend () -> Unit): Job =
        solar("next_setting", offset, block)

    private fun nextOccurrence(time: LocalTime): Instant {
        val now = clock.now().toJavaInstant()
        val today = now.atZone(zone).toLocalDate()
        val candidate = today.atTime(time).atZone(zone).toInstant()
        val next = if (candidate.isAfter(now)) candidate else today.plusDays(1).atTime(time).atZone(zone).toInstant()
        return next.toKotlinInstant()
    }

    /** Sleeps in bounded steps so that jumps of the wall clock are noticed. */
    private suspend fun sleepUntil(target: Instant) {
        while (true) {
            val remaining = target - clock.now()
            if (!remaining.isPositive()) return
            delay(remaining.coerceAtMost(MAX_SLEEP))
        }
    }

    private fun solar(attribute: String, offset: Duration, block: suspend () -> Unit): Job = scope.launch {
        while (true) {
            val event = nextSolarEvent(attribute)
            if (event == null) {
                log.warn("sun.sun has no '{}' attribute yet; retrying in 1m", attribute)
                delay(1.minutes)
                continue
            }
            val target = event + offset
            if (target <= clock.now()) {
                // Already handled today; wait for HA to move on to tomorrow's event.
                delay(30.seconds)
                continue
            }
            sleepUntil(target)
            runGuarded("solar@$attribute$offset", block)
        }
    }

    private fun nextSolarEvent(attribute: String): Instant? =
        states.current("sun.sun")?.attributes?.string(attribute)?.let(Instant::parseOrNull)

    private suspend fun runGuarded(label: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val owner = currentCoroutineContext()[CoroutineName]?.name
            log.error("Scheduled task {} of {} failed", label, owner, e)
        }
    }

    private companion object {
        val MAX_SLEEP = 1.minutes
    }
}
