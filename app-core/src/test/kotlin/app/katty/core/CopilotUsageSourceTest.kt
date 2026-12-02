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
