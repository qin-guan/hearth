package dev.hearth.scheduler

import dev.hearth.Hearth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.time.Duration as JDuration
import java.time.Instant
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration

/**
 * Time-based automations: fixed daily times, fixed intervals, and solar
 * events (sunrise/sunset with offsets, resolved from the `sun.sun` entity
 * so they track your Home Assistant instance's configured location).
 */
public class Scheduler internal constructor(
    private val hearth: Hearth,
    private val scope: CoroutineScope,
) {
    private val log = LoggerFactory.getLogger(Scheduler::class.java)

    /** Runs [block] every day at [time] (Home Assistant server local time is assumed). */
    public fun daily(time: LocalTime, block: suspend () -> Unit): Job = scope.launch {
        while (isActive) {
            val now = ZonedDateTime.now()
            var next = now.with(time)
            if (!next.isAfter(now)) next = next.plusDays(1)
            delay(JDuration.between(now, next).toKotlinDuration())
            runGuarded("daily@$time", block)
        }
    }

    public fun daily(time: String, block: suspend () -> Unit): Job =
        daily(LocalTime.parse(time), block)

    /** Runs [block] every [every], starting one interval from now. */
    public fun interval(every: Duration, block: suspend () -> Unit): Job = scope.launch {
        while (isActive) {
            delay(every)
            runGuarded("interval@$every", block)
        }
    }

    /** Runs [block] at sunrise every day. Negative [offset] runs before sunrise. */
    public fun atSunrise(offset: Duration = Duration.ZERO, block: suspend () -> Unit): Job =
        solar("next_rising", offset, block)

    /** Runs [block] at sunset every day. Negative [offset] runs before sunset. */
    public fun atSunset(offset: Duration = Duration.ZERO, block: suspend () -> Unit): Job =
        solar("next_setting", offset, block)

    private fun solar(attribute: String, offset: Duration, block: suspend () -> Unit): Job =
        scope.launch {
            while (isActive) {
                val nextEvent = nextSolarInstant(attribute)
                if (nextEvent == null) {
                    log.warn("sun.sun has no '{}' attribute yet; retrying in 1m", attribute)
                    delay(1.minutes)
                    continue
                }
                val target = nextEvent.plusMillis(offset.inWholeMilliseconds)
                val wait = JDuration.between(Instant.now(), target).toKotlinDuration()
                if (wait.isNegative()) {
                    // Offset pushed us past an event that already occurred;
                    // wait for HA to roll the attribute to tomorrow's event.
                    delay(30.seconds)
                    continue
                }
                delay(wait)
                runGuarded("solar@$attribute$offset", block)
                // Step past the event so we pick up tomorrow's attribute value.
                delay(60.seconds)
            }
        }

    private fun nextSolarInstant(attribute: String): Instant? {
        val raw = hearth.states.current("sun.sun")
            ?.attributes?.get(attribute)?.jsonPrimitive?.content ?: return null
        return runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrNull()
    }

    private suspend fun runGuarded(label: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            log.error("Scheduled task {} failed", label, e)
        }
    }
}
