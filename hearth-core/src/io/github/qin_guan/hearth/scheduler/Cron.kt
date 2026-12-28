package io.github.qin_guan.hearth.scheduler

import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * A parsed cron expression.
 *
 * Five fields (`minute hour day-of-month month day-of-week`) or six, with a leading
 * `second` field. Each field accepts `*`, values, ranges (`1-5`), steps (`*&#47;15`,
 * `10-40/10`, `5/20` meaning "from 5 every 20") and comma-separated lists of those.
 * Months and weekdays also accept English three-letter names; weekdays run from 0 to 7,
 * where both 0 and 7 are Sunday. `?` is a synonym for `*` in the two day fields. The
 * aliases `@yearly`, `@annually`, `@monthly`, `@weekly`, `@daily`, `@midnight` and
 * `@hourly` are supported. `L`, `W` and `#` are not.
 *
 * As in Vixie cron, when both day fields are restricted (neither starts with `*` or is
 * `?`), a day matching *either* one matches.
 *
 * Daylight saving time:
 * - If the hour field starts with `*`, the expression describes a frequency and follows
 *   elapsed time: times skipped in spring do not fire, repeated autumn times fire twice.
 * - Otherwise it names times of day: a skipped time fires once, at the moment the clocks
 *   jump, and a repeated time fires only the first time round.
 */
public class CronExpression private constructor(
    private val expression: String,
    private val seconds: Long,
    private val minutes: Long,
    private val hours: Long,
    private val daysOfMonth: Long,
    private val months: Long,
    private val daysOfWeek: Long,
    private val eitherDayField: Boolean,
    private val followsElapsedTime: Boolean,
) {
    /**
     * The first matching time strictly after [after], in the same zone, or null if there
     * is none (for example `0 0 30 2 *`).
     */
    public fun next(after: ZonedDateTime): ZonedDateTime? {
        val zone = after.zone
        val rules = zone.rules
        val instant = after.toInstant()
        val local = after.toLocalDateTime()

        // During the first pass through repeated hours, earlier local times are still to come.
        val overlap = if (followsElapsedTime) rules.getTransition(local)?.takeIf { it.isOverlap } else null
        var candidate = nextLocal(overlap?.dateTimeAfter?.minusNanos(1) ?: local)
        var best: ZonedDateTime? = null

        while (candidate != null) {
            val current: LocalDateTime = candidate
            val transition = rules.getTransition(current)
            val times = when {
                transition == null -> listOf(current.atZone(zone))
                followsElapsedTime -> rules.getValidOffsets(current)
                    .map { ZonedDateTime.ofInstant(current.toInstant(it), zone) }

                transition.isGap -> listOf(ZonedDateTime.ofInstant(transition.instant, zone))
                else -> listOf(current.atZone(zone)) // atZone picks the first occurrence
            }
            // Later local times cannot be earlier than this one's first occurrence.
            val found = best
            if (found != null && times.isNotEmpty() && !times.first().toInstant().isBefore(found.toInstant())) break
            for (time in times) {
                if (time.toInstant().isAfter(instant) && (best == null || time.toInstant().isBefore(best.toInstant()))) {
                    best = time
                }
            }
            if (best != null && overlap == null) break
            candidate = nextLocal(current)
        }
        return best
    }

    /** The first matching local time strictly after [after], ignoring zones. */
    private fun nextLocal(after: LocalDateTime): LocalDateTime? {
        var time = after.truncatedTo(ChronoUnit.SECONDS).plusSeconds(1)
        val lastYear = after.year + SEARCH_YEARS
        while (time.year <= lastYear) {
            time = when {
                time.monthValue !in months ->
                    time.toLocalDate().withDayOfMonth(1).plusMonths(1).atStartOfDay()

                !matchesDay(time) -> time.toLocalDate().plusDays(1).atStartOfDay()
                time.hour !in hours -> time.truncatedTo(ChronoUnit.HOURS).plusHours(1)
                time.minute !in minutes -> time.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1)
                time.second !in seconds -> time.plusSeconds(1)
                else -> return time
            }
        }
        return null
    }

    private fun matchesDay(time: LocalDateTime): Boolean {
        val dayOfMonth = time.dayOfMonth in daysOfMonth
        val dayOfWeek = time.dayOfWeek.value % 7 in daysOfWeek
        return if (eitherDayField) dayOfMonth || dayOfWeek else dayOfMonth && dayOfWeek
    }

    /** The expression as given to [parse]. */
    override fun toString(): String = expression

    override fun equals(other: Any?): Boolean = other is CronExpression && other.expression == expression

    override fun hashCode(): Int = expression.hashCode()

    public companion object {
        // Long enough for any satisfiable date, including 29 February around 2100.
        private const val SEARCH_YEARS = 9

        private val ALIASES = mapOf(
            "@yearly" to "0 0 1 1 *",
            "@annually" to "0 0 1 1 *",
            "@monthly" to "0 0 1 * *",
            "@weekly" to "0 0 * * 0",
            "@daily" to "0 0 * * *",
            "@midnight" to "0 0 * * *",
            "@hourly" to "0 * * * *",
        )
        private val MONTHS = names("jan feb mar apr may jun jul aug sep oct nov dec", first = 1)
        private val WEEKDAYS = names("sun mon tue wed thu fri sat", first = 0)

        /**
         * Parses [expression].
         *
         * @throws IllegalArgumentException if it is not a valid cron expression.
         */
        public fun parse(expression: String): CronExpression {
            val trimmed = expression.trim()
            val expanded = if (trimmed.startsWith("@")) {
                requireNotNull(ALIASES[trimmed.lowercase()]) { "Unknown cron alias '$trimmed'" }
            } else {
                trimmed
            }
            val parts = expanded.split(Regex("\\s+"))
            require(parts.size == 5 || parts.size == 6) {
                "A cron expression has 5 or 6 fields, got ${parts.size}: '$expression'"
            }
            val fields = if (parts.size == 5) listOf("0") + parts else parts
            val (second, minute, hour, dayOfMonth, month) = fields
            val dayOfWeek = fields[5]

            var weekdays = field("day-of-week", dayOfWeek.anyIfQuestionMark(), 0..7, WEEKDAYS)
            if (weekdays and (1L shl 7) != 0L) weekdays = weekdays or 1L // 7 is Sunday too
            return CronExpression(
                expression = expression,
                seconds = field("second", second, 0..59),
                minutes = field("minute", minute, 0..59),
                hours = field("hour", hour, 0..23),
                daysOfMonth = field("day-of-month", dayOfMonth.anyIfQuestionMark(), 1..31),
                months = field("month", month, 1..12, MONTHS),
                daysOfWeek = weekdays,
                eitherDayField = dayOfMonth.isRestriction() && dayOfWeek.isRestriction(),
                followsElapsedTime = hour.startsWith("*"),
            )
        }

        private fun names(names: String, first: Int): Map<String, Int> =
            names.split(' ').withIndex().associate { (index, name) -> name to index + first }

        private fun String.anyIfQuestionMark() = if (this == "?") "*" else this

        private fun String.isRestriction() = this != "?" && !startsWith("*")

        /** Parses one field into a bit set of the values it matches. */
        private fun field(label: String, text: String, range: IntRange, names: Map<String, Int> = emptyMap()): Long {
            fun invalid(): Nothing = throw IllegalArgumentException("Invalid cron $label field: '$text'")

            fun value(token: String): Int =
                (names[token.lowercase()] ?: token.toIntOrNull())?.takeIf { it in range } ?: invalid()

            var bits = 0L
            for (item in text.split(',')) {
                val pieces = item.split('/')
                if (pieces.size > 2) invalid()
                val step = if (pieces.size == 2) pieces[1].toIntOrNull()?.takeIf { it > 0 } ?: invalid() else 1
                val span = pieces[0]
                val (from, to) = when {
                    span == "*" -> range.first to range.last
                    '-' in span -> {
                        val start = value(span.substringBefore('-'))
                        val end = value(span.substringAfter('-'))
                        // Allows "fri-sun", where Sunday closes the week.
                        start to if (end == 0 && start > 0 && names === WEEKDAYS) 7 else end
                    }

                    else -> value(span).let { it to if (pieces.size == 2) range.last else it }
                }
                if (from > to) invalid()
                for (i in from..to step step) bits = bits or (1L shl i)
            }
            return bits
        }
    }

    private operator fun Long.contains(value: Int): Boolean = this and (1L shl value) != 0L
}
