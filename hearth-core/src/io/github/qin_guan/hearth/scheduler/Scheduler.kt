package io.github.qin_guan.hearth.scheduler

import io.github.qin_guan.hearth.json.string
import io.github.qin_guan.hearth.state.StateStore
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant

/**
 * Time-based automations. Every schedule returns a [Job] that can be cancelled, and
 * is cancelled with the app that created it.
 *
 * Times of day are interpreted in [io.github.qin_guan.hearth.Hearth.timeZone]: the one configured in
 * Home Assistant unless the builder overrides it. Sun events come from the `sun.sun`
 * entity, so they follow HA's configured location.
 * HA only publishes the next occurrence of each: when started between an event and a
 * positive offset from it, today's event is estimated as 24 hours before the next, which
 * is typically within a few minutes. Offsets should be well under a day.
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

    /**
     * Runs [block] once, after [delay]. A delay of zero or less runs it straight away.
     * The delay is elapsed time, unaffected by changes to the wall clock.
     */
    public fun runIn(delay: Duration, block: suspend () -> Unit): Job = scope.launch {
        delay(delay)
        runGuarded("runIn@$delay", block)
    }

    /** Runs [block] once at [at], or straight away if that has passed. */
    public fun runAt(at: Instant, block: suspend () -> Unit): Job = scope.launch {
        sleepUntil(at)
        runGuarded("runAt@$at", block)
    }

    /** Runs [block] once at [at], a wall-clock time in the configured zone. */
    public fun runAt(at: LocalDateTime, block: suspend () -> Unit): Job = runAt(at.atZone(zone), block)

    /** Runs [block] once at [at]. */
    public fun runAt(at: ZonedDateTime, block: suspend () -> Unit): Job =
        runAt(at.toInstant().toKotlinInstant(), block)

    /**
     * Runs [block] at a fixed rate: at [startingAt] (one [period] from now if omitted),
     * then every [period] after that. A [startingAt] in the past only sets the phase.
     *
     * Unlike [interval], the time [block] takes does not shift later runs. Runs that are
     * missed, because [block] overran or the clock jumped, are skipped rather than queued.
     */
    public fun every(period: Duration, startingAt: Instant? = null, block: suspend () -> Unit): Job {
        require(period.isPositive()) { "Period must be positive, was $period" }
        val first = startingAt ?: (clock.now() + period)
        return scope.launch {
            var next = first.alignedTo(period, notBefore = clock.now())
            while (true) {
                sleepUntil(next)
                runGuarded("every@$period", block)
                next = (next + period).alignedTo(period, notBefore = clock.now())
            }
        }
    }

    /**
     * Runs [block] whenever the cron [expression] matches, in the configured zone.
     *
     * @see CronExpression for the syntax and the daylight saving rules.
     * @throws IllegalArgumentException if [expression] is invalid.
     */
    public fun cron(expression: String, block: suspend () -> Unit): Job {
        val cron = CronExpression.parse(expression)
        return scope.launch {
            var last = clock.now()
            while (true) {
                // Never before the previous run, should the clock be set back slightly.
                val after = maxOf(last, clock.now()).toJavaInstant().atZone(zone)
                val next = cron.next(after)?.toInstant()?.toKotlinInstant()
                if (next == null) {
                    log.warn("Cron expression '{}' never matches", expression)
                    return@launch
                }
                sleepUntil(next)
                last = next
                runGuarded("cron@$expression", block)
            }
        }
    }

    /** Runs [block] at sunrise every day. A negative [offset] runs before sunrise. */
    public fun atSunrise(offset: Duration = Duration.ZERO, block: suspend () -> Unit): Job =
        solar("next_rising", offset, block)

    /** Runs [block] at sunset every day. A negative [offset] runs before sunset. */
    public fun atSunset(offset: Duration = Duration.ZERO, block: suspend () -> Unit): Job =
        solar("next_setting", offset, block)

    /** Runs [block] at civil dawn every day, shifted by [offset]. */
    public fun atDawn(offset: Duration = Duration.ZERO, block: suspend () -> Unit): Job =
        solar("next_dawn", offset, block)

    /** Runs [block] at civil dusk every day, shifted by [offset]. */
    public fun atDusk(offset: Duration = Duration.ZERO, block: suspend () -> Unit): Job =
        solar("next_dusk", offset, block)

    /** Runs [block] when the sun is highest, shifted by [offset]. Not 12:00 on the clock. */
    public fun atSolarNoon(offset: Duration = Duration.ZERO, block: suspend () -> Unit): Job =
        solar("next_noon", offset, block)

    /** Runs [block] when the sun is lowest, shifted by [offset]. Not 00:00 on the clock. */
    public fun atSolarMidnight(offset: Duration = Duration.ZERO, block: suspend () -> Unit): Job =
        solar("next_midnight", offset, block)

    private fun nextOccurrence(time: LocalTime): Instant {
        val now = clock.now().toJavaInstant()
        val today = now.atZone(zone).toLocalDate()
        val candidate = today.atTime(time).atZone(zone).toInstant()
        val next = if (candidate.isAfter(now)) candidate else today.plusDays(1).atTime(time).atZone(zone).toInstant()
        return next.toKotlinInstant()
    }

    /** The first of `this + n * period` (n >= 0) that is not before [notBefore]. */
    private fun Instant.alignedTo(period: Duration, notBefore: Instant): Instant {
        if (this >= notBefore) return this
        val step = period.inWholeNanoseconds
        val behind = (notBefore - this).inWholeNanoseconds
        return this + (((behind + step - 1) / step) * step).nanoseconds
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
        var handled: Instant? = null
        var first = true
        while (true) {
            var event = nextSolarEvent(attribute)
            if (event == null) {
                log.warn("sun.sun has no '{}' attribute yet; retrying in 1m", attribute)
                delay(1.minutes)
                continue
            }
            if (first) {
                // HA only publishes the next event. When starting between an event and a
                // later offset from it, estimate that event as a day before the next one.
                val previous = event - 24.hours
                val now = clock.now()
                if (previous <= now && previous + offset > now) event = previous
                first = false
            }
            val target = event + offset
            if (event == handled || target <= clock.now()) {
                // Already dealt with; wait for HA to move on to the following event.
                delay(30.seconds)
                continue
            }
            sleepUntil(target)
            handled = event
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
