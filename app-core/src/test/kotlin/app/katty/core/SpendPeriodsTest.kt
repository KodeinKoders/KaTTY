package app.katty.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

class SpendPeriodsTest {
    private val paris = ZoneId.of("Europe/Paris")

    // When each period starts, as a local time in Paris.
    private fun starts(now: String): Map<String, LocalDateTime> =
        spendPeriods(LocalDateTime.parse(now).atZone(paris).toInstant(), paris).associate { (label, since) ->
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
}
