package app.katty.core

import app.katty.core.sqlite.SqliteDatabase
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CopilotUsageSourceTest {
    private val directory: Path = Files.createTempDirectory("katty-copilot-usage")
    private val database = directory.resolve("session-store.db")
    private val paris = ZoneId.of("Europe/Paris")

    // Wednesday 2026-12-02 at 16:00 in Paris (15:00 UTC): the week started on Monday 30 November, the month on 1 December.
    private val now = Instant.parse("2026-12-02T15:00:00Z")

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    private fun source(path: Path = database) = CopilotUsageSource({ path }, { now }, paris)

    // The table as Copilot CLI 1.0.119 makes it (`.schema assistant_usage_events` of a real one), with the columns that are read.
    private fun fill(vararg events: Pair<String, Long>) {
        SqliteDatabase.open(database, readOnly = false).use { db ->
            db.execute(
                """
                CREATE TABLE assistant_usage_events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, turn_index INTEGER, model TEXT NOT NULL,
                    total_nano_aiu INTEGER, created_at TEXT DEFAULT (datetime('now')), event_id TEXT
                )
                """.trimIndent(),
            )
            for ((time, nano) in events) db.execute("INSERT INTO assistant_usage_events (session_id, model, total_nano_aiu, created_at) VALUES ('s', 'm', ?, ?)", nano, time)
        }
    }

    private fun spend(reading: UsageReading?) = reading!!.spend.associate { it.label to it.usd }

    @Test
    fun whatWasSpentIsTheCreditsAtACentEachInLocalDaysWeeksAndMonths() {
        val credit = 1_000_000_000L
        fill(
            // Today in Paris: 00:30 there is 23:30 UTC the day before, in Copilot's form; and 11:00, in the form of the column's default.
            "2026-12-01T23:30:00.000Z" to 100 * credit,
            "2026-12-02 10:00:00" to 200 * credit,
            // Before midnight in Paris: Tuesday, this week and this month.
            "2026-12-01T22:30:00.000Z" to 10 * credit,
            // Monday 30 November: this week, last month.
            "2026-11-30T08:00:00.000Z" to 1_000 * credit,
            // Sunday 29 November, 23:30 in Paris: neither.
            "2026-11-29T22:30:00.000Z" to 10_000 * credit,
        )

        assertEquals(mapOf("Today" to 3.0, "This week" to 13.1, "This month" to 3.1), spend(runBlocking { source().read(EnvironmentChange.NONE) }).mapValues { Math.round(it.value * 100) / 100.0 })
    }

    // The window that the user turned on: the last 7 days, from Thursday 26 November at midnight in Paris (23:00 UTC the day before); the month
    // started in it.
    @Test
    fun theWindowOfTheLastDaysIsReadAfterTheOtherPeriods() {
        val credit = 1_000_000_000L
        fill(
            "2026-12-02 10:00:00" to 200 * credit,
            // 00:30 on Thursday in Paris.
            "2026-11-25T23:30:00.000Z" to 1_000 * credit,
            // 23:30 on Wednesday in Paris: before it.
            "2026-11-25T22:30:00.000Z" to 10_000 * credit,
        )

        val reading = runBlocking { source().read(EnvironmentChange.NONE, SpendOptions(lastDays = 7)) }!!

        assertEquals(listOf("Today", "This week", "This month", "Last 7 days"), reading.spend.map { it.label })
        assertEquals(12.0, spend(reading).getValue("Last 7 days"), 1e-9)
    }

    // With a day that starts at 4 h, Wednesday at 01:30 in Paris is still Tuesday, not today; and 1 December at 03:30 is still November, though
    // in the week that started on Monday at 4 h.
    @Test
    fun whatWasSpentBeforeTheHourADayStartsAtIsTheDayBefore() {
        val credit = 1_000_000_000L
        fill(
            // Wednesday at 01:30 in Paris.
            "2026-12-02T00:30:00.000Z" to 100 * credit,
            // Wednesday at 05:00.
            "2026-12-02T04:00:00.000Z" to 1 * credit,
            // Tuesday 1 December at 03:30.
            "2026-12-01T02:30:00.000Z" to 10 * credit,
        )

        val reading = runBlocking { source().read(EnvironmentChange.NONE, SpendOptions(dayStartHour = 4)) }

        assertEquals(mapOf("Today" to 0.01, "This week" to 1.11, "This month" to 1.01), spend(reading).mapValues { Math.round(it.value * 100) / 100.0 })
    }

    @Test
    fun copilotThatNeverRanSpentNothingInTheWindowEither() {
        assertEquals(mapOf("Today" to 0.0, "This week" to 0.0, "This month" to 0.0, "Last 30 days" to 0.0), spend(runBlocking { source().read(EnvironmentChange.NONE, SpendOptions(lastDays = 30)) }))
    }

    @Test
    fun copilotThatNeverRanSpentNothing() {
        assertEquals(mapOf("Today" to 0.0, "This week" to 0.0, "This month" to 0.0), spend(runBlocking { source().read(EnvironmentChange.NONE) }))
    }

    @Test
    fun aDatabaseWithoutTheTableIsAProblemAndNotNothingSpent() {
        SqliteDatabase.open(database, readOnly = false).use { it.execute("CREATE TABLE sessions (id TEXT PRIMARY KEY)") }

        val problem = assertFailsWith<UsageProblem> { runBlocking { source().read(EnvironmentChange.NONE) } }
        assertEquals("this version of Copilot CLI does not record its usage", problem.message)
    }

    @Test
    fun aFileThatIsNoDatabaseIsAProblem() {
        Files.writeString(database, "not a database")

        assertFailsWith<UsageProblem> { runBlocking { source().read(EnvironmentChange.NONE) } }
    }

    @Test
    fun theFolderOfCopilotIsTheOneTheEnvironmentGivesIt() {
        val home = "/Users/me"
        assertEquals(Path.of("/Users/me/.copilot"), copilotHome(EnvironmentChange.NONE, home, inherited = null))
        assertEquals(Path.of("/work/copilot"), copilotHome(EnvironmentChange(mapOf("COPILOT_HOME" to "/work/copilot"), emptySet()), home, inherited = "/mine"))
        assertEquals(Path.of("/mine"), copilotHome(EnvironmentChange.NONE, home, inherited = "/mine"))
        assertEquals(Path.of("/Users/me/.copilot"), copilotHome(EnvironmentChange(emptyMap(), setOf("COPILOT_HOME")), home, inherited = "/mine"))
        assertEquals(Path.of("/Users/me/.copilot"), copilotHome(EnvironmentChange.NONE, home, inherited = ""))
    }

    // Against the real database of this machine, copied so that it is never touched: skipped where Copilot CLI never ran.
    @Test
    fun readsTheRealDatabaseOfThisMachine() {
        val real = Path.of(System.getProperty("user.home"), ".copilot", "session-store.db")
        if (!Files.exists(real)) return
        for (suffix in listOf("", "-wal", "-shm")) {
            val file = Path.of("$real$suffix")
            if (Files.exists(file)) Files.copy(file, Path.of("$database$suffix"), StandardCopyOption.REPLACE_EXISTING)
        }
        val reading = runBlocking { CopilotUsageSource({ database }, Instant::now, ZoneId.systemDefault()).read(EnvironmentChange.NONE) }

        val month = spend(reading).getValue("This month")
        assertTrue(month >= 0.0, "Read: $month")
        println("Copilot CLI spent this month, on this machine: $month USD")
    }
}
