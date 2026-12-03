package app.katty.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

class SpendPeriodsTest {
    private val paris = ZoneId.of("Europe/Paris")

    // When each period starts, as a local time in Paris.
    private fun starts(now: String, lastDays: Int? = null, dayStartHour: Int = 0): Map<String, LocalDateTime> =
        spendPeriods(LocalDateTime.parse(now).atZone(paris).toInstant(), paris, SpendOptions(lastDays, dayStartHour)).associate { (label, since) ->
            label to LocalDateTime.ofInstant(Instant.ofEpochMilli(since), paris)
        }

    @Test
    fun theWeekStartsOnMondayAtMidnightLikeTheDayAndTheMonth() {
        // A Tuesday afternoon: the week started the day before.
        assertEquals(
            mapOf(
                "Today" to LocalDateTime.parse("2026-12-01T00:00"),
                "This week" to LocalDateTime.parse("2026-11-30T00:00"),
                "This month" to LocalDateTime.parse("2026-12-01T00:00"),
            ),
            starts("2026-12-01T16:00"),
        )
    }

    @Test
    fun onMondayTheWeekIsToday() {
        assertEquals(LocalDateTime.parse("2026-11-30T00:00"), starts("2026-11-30T09:30").getValue("This week"))
    }

    @Test
    fun onSundayTheWeekStartedSixDaysBefore() {
        assertEquals(LocalDateTime.parse("2026-11-30T00:00"), starts("2026-12-06T23:59").getValue("This week"))
    }

    // The clocks went back on Sunday 2026-10-25 in Paris: the Monday before still starts at midnight, not at 23:00 or 01:00.
    @Test
    fun aChangeOfTheClocksDoesNotMoveMidnight() {
        assertEquals(LocalDateTime.parse("2026-10-26T00:00"), starts("2026-10-27T10:00").getValue("This week"))
        assertEquals(LocalDateTime.parse("2026-10-19T00:00"), starts("2026-10-25T12:00").getValue("This week"))
    }

    @Test
    fun theWindowOfTheLastDaysIsOffByDefault() {
        assertEquals(listOf("Today", "This week", "This month"), starts("2026-12-01T16:00").keys.toList())
    }

    // Whole days from midnight, today included: the last 7 days of a Tuesday start on the Wednesday before. It comes after the others, since the
    // rail shows the first.
    @Test
    fun theWindowOfTheLastDaysStartsAtMidnightAndComesLast() {
        val periods = starts("2026-12-01T16:20", lastDays = 7)
        assertEquals(listOf("Today", "This week", "This month", "Last 7 days"), periods.keys.toList())
        assertEquals(LocalDateTime.parse("2026-11-25T00:00"), periods.getValue("Last 7 days"))
        assertEquals(LocalDateTime.parse("2026-11-30T00:00"), starts("2026-12-01T00:00", lastDays = 2).getValue("Last 2 days"))
        assertEquals(LocalDateTime.parse("2026-11-02T00:00"), starts("2026-12-01T23:59", lastDays = 30).getValue("Last 30 days"))
    }

    // The clocks went back on Sunday 2026-10-25 in Paris: the window still starts at midnight.
    @Test
    fun aChangeOfTheClocksDoesNotMoveTheMidnightOfTheWindow() {
        assertEquals(LocalDateTime.parse("2026-10-21T00:00"), starts("2026-10-27T10:00", lastDays = 7).getValue("Last 7 days"))
    }

    // A day that starts at 4 h: Tuesday 2026-12-01 at 01:02 is still Monday, and so is the week, the month and the window.
    @Test
    fun beforeTheHourADayStartsAtItIsStillTheDayBefore() {
        assertEquals(
            mapOf(
                "Today" to LocalDateTime.parse("2026-11-30T04:00"),
                "This week" to LocalDateTime.parse("2026-11-30T04:00"),
                "This month" to LocalDateTime.parse("2026-11-01T04:00"),
                "Last 7 days" to LocalDateTime.parse("2026-11-24T04:00"),
            ),
            starts("2026-12-01T01:02", lastDays = 7, dayStartHour = 4),
        )
        // From 4 h it is Tuesday.
        assertEquals(LocalDateTime.parse("2026-12-01T04:00"), starts("2026-12-01T04:00", dayStartHour = 4).getValue("Today"))
    }

    // Monday at 01:02 is still Sunday, so still the week before; the first of a month at 02:00, still the month before.
    @Test
    fun beforeTheHourADayStartsAtTheWeekAndTheMonthAreStillTheOnesBefore() {
        val monday = starts("2026-11-30T01:02", dayStartHour = 4)
        assertEquals(LocalDateTime.parse("2026-11-29T04:00"), monday.getValue("Today"))
        assertEquals(LocalDateTime.parse("2026-11-23T04:00"), monday.getValue("This week"))
        assertEquals(LocalDateTime.parse("2026-11-01T04:00"), starts("2026-12-01T02:00", dayStartHour = 4).getValue("This month"))
    }

    // The clocks went forward on Sunday 2026-03-29 in Paris, from 02:00 to 03:00: a day that starts at 2 h starts at 3 h that day.
    @Test
    fun anHourThatDoesNotExistIsTheFirstOneAfterIt() {
        assertEquals(LocalDateTime.parse("2026-03-29T03:00"), starts("2026-03-29T12:00", dayStartHour = 2).getValue("Today"))
    }
}
