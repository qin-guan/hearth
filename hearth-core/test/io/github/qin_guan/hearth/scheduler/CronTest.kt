package io.github.qin_guan.hearth.scheduler

import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

private val BERLIN = ZoneId.of("Europe/Berlin")

class CronTest {
    private fun runs(expression: String, after: String, count: Int = 1, zone: ZoneId = ZoneOffset.UTC): List<String> {
        val cron = CronExpression.parse(expression)
        var time = ZonedDateTime.parse(after).withZoneSameInstant(zone)
        return List(count) {
            time = checkNotNull(cron.next(time))
            time.toOffsetDateTime().toString()
        }
    }

    private fun next(expression: String, after: String = "2026-03-01T12:00:00Z") = runs(expression, after).single()

    @Test
    fun `five and six fields`() {
        assertEquals("2026-03-01T12:01Z", next("* * * * *"))
        assertEquals("2026-03-01T12:00:01Z", next("* * * * * *"))
        assertEquals("2026-03-02T07:30Z", next("30 7 * * *"))
        assertEquals("2026-03-01T12:00:30Z", next("30 * * * * *"))
    }

    @Test
    fun `next is strictly after, ignoring fractions of a second`() {
        assertEquals("2026-03-01T13:00Z", next("0 * * * *", "2026-03-01T12:00:00Z"))
        assertEquals("2026-03-01T12:00:01Z", next("* * * * * *", "2026-03-01T12:00:00.500Z"))
    }

    @Test
    fun `ranges, steps and lists`() {
        assertEquals(
            listOf("2026-03-01T12:15Z", "2026-03-01T12:30Z", "2026-03-01T12:45Z", "2026-03-01T13:00Z"),
            runs("*/15 * * * *", "2026-03-01T12:00:00Z", 4),
        )
        assertEquals(
            listOf("2026-03-01T12:20Z", "2026-03-01T12:40Z", "2026-03-01T13:00Z"),
            runs("0-59/20 * * * *", "2026-03-01T12:00:00Z", 3),
        )
        assertEquals(
            listOf("2026-03-01T12:05Z", "2026-03-01T12:35Z", "2026-03-01T13:05Z"),
            runs("5/30 * * * *", "2026-03-01T12:00:00Z", 3),
        )
        assertEquals(
            listOf("2026-03-01T14:00Z", "2026-03-01T17:00Z", "2026-03-01T18:00Z", "2026-03-01T19:00Z"),
            runs("0 14,17-19 * * ?", "2026-03-01T12:00:00Z", 4),
        )
    }

    @Test
    fun `month and weekday names, with Sunday as 0 or 7`() {
        // 1 March 2026 is a Sunday.
        assertEquals("2026-03-02T09:00Z", next("0 9 * * MON-fri"))
        assertEquals("2026-03-08T09:00Z", next("0 9 * * sun"))
        assertEquals("2026-03-08T09:00Z", next("0 9 * * 7"))
        assertEquals("2026-03-06T09:00Z", next("0 9 * * fri-sun"))
        assertEquals("2026-06-01T00:00Z", next("0 0 1 JUN *"))
        assertEquals("2026-04-01T00:00Z", next("0 0 1 apr-may *"))
    }

    @Test
    fun `restricted day fields match either, wildcards match both`() {
        assertEquals(
            listOf("2026-03-06T00:00Z", "2026-03-13T00:00Z", "2026-03-15T00:00Z"),
            runs("0 0 15 * fri", "2026-03-01T12:00:00Z", 3),
        )
        assertEquals("2026-03-15T00:00Z", next("0 0 15 * ?"))
        assertEquals("2026-03-06T00:00Z", next("0 0 ? * fri"))
    }

    @Test
    fun aliases() {
        assertEquals("2026-03-01T13:00Z", next("@hourly"))
        assertEquals("2026-03-02T00:00Z", next("@daily"))
        assertEquals("2026-03-08T00:00Z", next("@weekly"))
        assertEquals("2026-04-01T00:00Z", next("@monthly"))
        assertEquals("2027-01-01T00:00Z", next("@yearly"))
    }

    @Test
    fun `leap days are found and impossible dates are not`() {
        assertEquals("2028-02-29T00:00Z", next("0 0 29 2 *"))
        assertNull(CronExpression.parse("0 0 30 2 *").next(ZonedDateTime.parse("2026-01-01T00:00Z")))
    }

    @Test
    fun `invalid expressions are rejected`() {
        listOf(
            "", "* * * *", "* * * * * * *", "60 * * * *", "* 24 * * *", "* * 0 * *", "* * * 13 *", "* * * * 8",
            "5-1 * * * *", "*/0 * * * *", "1//2 * * * *", "a * * * *", "? * * * *", "@reboot", "* * * mon *",
        ).forEach { assertFailsWith<IllegalArgumentException>(it) { CronExpression.parse(it) } }
    }

    // Berlin jumps from 02:00 to 03:00 on 29 March 2026, and from 03:00 back to 02:00 on 25 October.

    @Test
    fun `a time of day skipped in spring runs at the jump`() {
        assertEquals(
            listOf("2026-03-28T02:30+01:00", "2026-03-29T03:00+02:00", "2026-03-30T02:30+02:00"),
            runs("30 2 * * *", "2026-03-28T00:00:00+01:00", 3, BERLIN),
        )
        // Several skipped times collapse into one run.
        assertEquals(
            listOf("2026-03-29T03:00+02:00", "2026-03-30T02:00+02:00"),
            runs("*/15 2 * * *", "2026-03-29T00:00:00+01:00", 2, BERLIN),
        )
    }

    @Test
    fun `a time of day repeated in autumn runs once`() {
        assertEquals(
            listOf("2026-10-25T02:30+02:00", "2026-10-26T02:30+01:00"),
            runs("30 2 * * *", "2026-10-25T00:00:00+02:00", 2, BERLIN),
        )
        assertEquals(
            listOf("2026-10-26T02:30+01:00"),
            runs("30 2 * * *", "2026-10-25T02:10:00+01:00", 1, BERLIN),
        )
    }

    @Test
    fun `frequencies follow elapsed time across both transitions`() {
        assertEquals(
            listOf("2026-03-29T01:30+01:00", "2026-03-29T03:00+02:00", "2026-03-29T03:30+02:00"),
            runs("*/30 * * * *", "2026-03-29T01:00:00+01:00", 3, BERLIN),
        )
        assertEquals(
            listOf(
                "2026-10-25T02:00+02:00",
                "2026-10-25T02:30+02:00",
                "2026-10-25T02:00+01:00",
                "2026-10-25T02:30+01:00",
                "2026-10-25T03:00+01:00",
            ),
            runs("*/30 * * * *", "2026-10-25T01:30:00+02:00", 5, BERLIN),
        )
        assertEquals(
            listOf("2026-10-25T02:00+01:00"),
            runs("0 * * * *", "2026-10-25T02:59:00+02:00", 1, BERLIN),
        )
    }
}
