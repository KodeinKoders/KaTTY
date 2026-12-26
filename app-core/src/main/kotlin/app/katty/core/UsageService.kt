package app.katty.core

import app.katty.core.sqlite.SqliteDatabase
import app.katty.terminal.withoutLauncherVariables
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private val logger = LoggerFactory.getLogger("app.katty.core.Usage")

// What a command reads: nothing. Windows calls it `NUL`.
private val NO_INPUT = File(if (isWindows) "NUL" else "/dev/null")

/** Where an agent's usage is read from: its own command, which does not cost a turn. */
public fun interface UsageSource {
    /**
     * The reading, or `null` when it cannot be had: the agent is not logged in, its command failed, or it printed something unknown.
     *
     * @param environment What the command is run with: an environment of KaTTY (see [Environments]), whose account is the one that is read. A source
     * that reads a database, the same for every environment, leaves it alone.
     */
    public suspend fun read(environment: EnvironmentChange): UsageReading?

    /**
     * The reading, with the periods that an agent that counts what it spent says it over as the user set them ([options]: when a day starts, and the
     * window of the last days; see [spendPeriods]). A source that does not override it reads as [read] does: one with allowances has no period.
     */
    public suspend fun read(environment: EnvironmentChange, options: SpendOptions): UsageReading? = read(environment)
}

/**
 * How the user wants the periods of the spend lines ([spendPeriods]).
 *
 * @param lastDays The days of the window of the last days ([Settings.effectiveSpendDays]), `null` for none.
 * @param dayStartHour The hour, from 0 to 23, at which a day starts ([Settings.effectiveDayStartHour]): before it, it is still the day before.
 */
public data class SpendOptions(val lastDays: Int? = null, val dayStartHour: Int = 0) {
    public companion object {
        /** Midnight, and no window. */
        public val NONE: SpendOptions = SpendOptions()
    }
}

/**
 * What a source throws to say why it could not read the usage (an agent too old for it, a database that has not the table): the settings show
 * it next to the agent. A source that returns `null` failed without saying why.
 */
public class UsageProblem(message: String) : Exception(message)

/** The result of a command that was run. */
public class CommandResult(public val exitCode: Int, public val output: String)

/** Runs a program, with what it needs to be told apart in a test. */
public fun interface CommandRunner {
    /** `null` when it could not be started, or did not end in [timeoutMs]. */
    public fun run(command: List<String>, directory: Path, timeoutMs: Long): CommandResult?

    /**
     * Runs [command] with what [environment] changes in the environment of the application: an environment of KaTTY (see [Environments]). It goes
     * to the process, never into the command line, which others can read. A runner that does not override it runs [command] without it.
     */
    public fun run(command: List<String>, directory: Path, timeoutMs: Long, environment: EnvironmentChange): CommandResult? = run(command, directory, timeoutMs)
}

/**
 * Runs the real programs: with nothing on their input, in [directory], and killed when they take longer than they are allowed, with what they
 * started (an MCP server, a helper), which would otherwise go on with nobody to end it.
 */
public object ProcessCommandRunner : CommandRunner {
    override fun run(command: List<String>, directory: Path, timeoutMs: Long): CommandResult? = run(command, directory, timeoutMs, EnvironmentChange.NONE)

    override fun run(command: List<String>, directory: Path, timeoutMs: Long, environment: EnvironmentChange): CommandResult? =
        try {
            Files.createDirectories(directory)
            val process = ProcessBuilder(command).directory(directory.toFile())
                .also { withoutLauncherVariables(it.environment()); environment.applyTo(it.environment()) }
                .redirectInput(ProcessBuilder.Redirect.from(NO_INPUT))
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            // Read on another thread, or a program that prints a lot would block before the wait. What is read is kept as it comes: a program
            // that it started may keep the output open after it ended, and what it printed is the reading.
            val output = java.io.ByteArrayOutputStream()
            val collect = Thread {
                val chunk = ByteArray(8192)
                process.inputStream.use { input ->
                    while (true) {
                        val read = input.read(chunk)
                        if (read < 0) break
                        synchronized(output) { output.write(chunk, 0, read) }
                    }
                }
            }.also { it.isDaemon = true; it.start() }
            if (process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                collect.join(OUTPUT_GRACE_MS)
                if (collect.isAlive) logger.debug("A program that {} started keeps its output open: taking what it printed", command.first())
                CommandResult(process.exitValue(), synchronized(output) { output.toString(Charsets.UTF_8) })
            } else {
                // Taken while it runs: once it is gone, what it started belongs to the system and cannot be found from it.
                val started = process.descendants().toList()
                process.destroyForcibly()
                started.forEach { it.destroyForcibly() }
                null
            }
        } catch (e: Exception) {
            logger.debug("Could not run {}", command, e)
            null
        }

    // How long the output is waited for once the program ended: what it printed is there by then, unless something it started holds it.
    private const val OUTPUT_GRACE_MS = 500L
}

/**
 * `claude -p /usage`: Claude Code prints its usage without a turn, as text, and keeps the same answer as data in its `.claude.json`
 * ([UsageParsers.claudeCache]), which the command brings up to date. The text says which limits there are, and the file makes each exact
 * ([UsageParsers.claudeWithKept]) when it is this reading's (fetched at most a minute before the command started: within a minute Claude Code
 * answers from it without asking again) and for the account that is logged in.
 *
 * The account is the one that the environment it is run with chooses ([read]), whose `CLAUDE_CONFIG_DIR` also says where the file is.
 *
 * @param configFile Where Claude Code keeps its `.claude.json` for that environment.
 */
public class ClaudeUsageSource(
    private val executable: Path,
    private val directory: Path,
    private val runner: CommandRunner = ProcessCommandRunner,
    private val configFile: (EnvironmentChange) -> Path = { claudeConfigFile(it) },
    private val clock: () -> Long = System::currentTimeMillis,
) : UsageSource {
    override suspend fun read(environment: EnvironmentChange): UsageReading? = withContext(Dispatchers.IO) {
        val change = environment
        val started = clock()
        val result = runner.run(listOf(executable.toString(), "-p", "/usage", "--output-format", "json"), directory, TIMEOUT_MS, change)
            ?.takeIf { it.exitCode == 0 } ?: return@withContext null
        // Claude Code writes the file whole while it may be read: a file that is cut is not JSON, and the text is read instead.
        val config = try {
            Files.readString(configFile(change))
        } catch (e: Exception) {
            null
        }
        val kept = config?.let { UsageParsers.claudeCache(it, notBefore = started - CACHE_REUSE_MS) }
        UsageParsers.claudeWithKept(UsageParsers.claude(result.output), kept)
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L

        // How long Claude Code answers `/usage` from what it kept, without asking the server or writing it again.
        const val CACHE_REUSE_MS = 60_000L
    }
}

/** The `CLAUDE_CONFIG_DIR` of what is started with [change]: what it sets, else the application's ([inherited]) unless it takes it out. */
public fun claudeConfigDirectory(change: EnvironmentChange, inherited: String? = System.getenv(CLAUDE_CONFIG_DIR)): String? =
    change.variables[CLAUDE_CONFIG_DIR] ?: inherited?.takeIf { CLAUDE_CONFIG_DIR !in change.unset && it.isNotEmpty() }

/** Claude Code's own `.claude.json` for [change]: in its `CLAUDE_CONFIG_DIR`, else in the home (not in `~/.claude`), as Claude Code looks for it. */
public fun claudeConfigFile(change: EnvironmentChange, home: String = System.getProperty("user.home"), inherited: String? = System.getenv(CLAUDE_CONFIG_DIR)): Path =
    Path.of(claudeConfigDirectory(change, inherited)?.trim()?.ifEmpty { null } ?: home, ".claude.json")

private const val CLAUDE_CONFIG_DIR = "CLAUDE_CONFIG_DIR"

/**
 * `agy -p /usage`: Antigravity prints its quota as JSON, and from version 1.1.11 without a turn: before that the command is a message to the
 * model, which costs, so older versions are not asked.
 */
public class AntigravityUsageSource(
    private val executable: Path,
    private val directory: Path,
    private val runner: CommandRunner = ProcessCommandRunner,
) : UsageSource {
    override suspend fun read(environment: EnvironmentChange): UsageReading? = withContext(Dispatchers.IO) {
        val version = runner.run(listOf(executable.toString(), "--version"), directory, 5_000)?.takeIf { it.exitCode == 0 }?.output ?: return@withContext null
        if (!isAtLeast(version, MINIMUM)) throw UsageProblem("Antigravity ${MINIMUM.joinToString(".")} or later is needed to read its usage")
        runner.run(listOf(executable.toString(), "-p", "/usage", "--output-format", "json", "--print-timeout", "20s"), directory, 30_000, environment)
            ?.takeIf { it.exitCode == 0 }?.let { UsageParsers.antigravity(it.output) }
    }

    internal companion object {
        val MINIMUM = listOf(1, 1, 11)

        /** Whether the first version in [text] (`1.3.5`, `agy 1.3.5`) is [minimum] or later. */
        fun isAtLeast(text: String, minimum: List<Int>): Boolean {
            val found = Regex("(\\d+)\\.(\\d+)\\.(\\d+)").find(text)?.destructured?.toList()?.map { it.toInt() } ?: return false
            for (i in minimum.indices) if (found[i] != minimum[i]) return found[i] > minimum[i]
            return true
        }
    }
}

/**
 * `codex app-server`: Codex answers a JSON-RPC request for its rate limits, one JSON object a line. It is started for the question and
 * ended after the answer.
 *
 * @param command What starts the server: the program, and its argument.
 */
public class CodexUsageSource(
    private val command: List<String>,
    private val directory: Path,
    private val timeoutMs: Long = 20_000,
) : UsageSource {
    override suspend fun read(environment: EnvironmentChange): UsageReading? = withContext(Dispatchers.IO) {
        try {
            Files.createDirectories(directory)
            val process = ProcessBuilder(command).directory(directory.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD)
                .also { withoutLauncherVariables(it.environment()); environment.applyTo(it.environment()) }.start()
            // Reading a line waits for as long as the server is silent: ending the process is what ends the wait.
            val watchdog = Thread {
                try {
                    Thread.sleep(timeoutMs)
                    process.destroyForcibly()
                } catch (e: InterruptedException) {
                    // The answer came in time.
                }
            }.also { it.isDaemon = true; it.start() }
            try {
                val deadline = System.nanoTime() + timeoutMs * 1_000_000
                val input = process.outputStream.bufferedWriter()
                val output = process.inputStream.bufferedReader()
                fun send(message: JsonObject) {
                    input.write(message.toString())
                    input.newLine()
                    input.flush()
                }
                send(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", 1)
                        put("method", "initialize")
                        put("params", buildJsonObject { put("clientInfo", buildJsonObject { put("name", "katty"); put("version", "1.0.0") }) })
                    },
                )
                var sent = false
                while (System.nanoTime() < deadline) {
                    val line = output.readLine() ?: return@withContext null
                    val message = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                    val id = (message["id"] as? JsonPrimitive)?.let { runCatching { it.int }.getOrNull() } ?: continue
                    if (id == 1 && !sent) {
                        send(buildJsonObject { put("jsonrpc", "2.0"); put("method", "initialized"); put("params", buildJsonObject {}) })
                        send(buildJsonObject { put("jsonrpc", "2.0"); put("id", 2); put("method", "account/rateLimits/read"); put("params", buildJsonObject {}) })
                        sent = true
                    } else if (id == 2) {
                        return@withContext message["result"]?.let(UsageParsers::codex)
                    }
                }
                null
            } finally {
                watchdog.interrupt()
                process.destroyForcibly()
            }
        } catch (e: Exception) {
            logger.debug("Could not read the usage of Codex", e)
            null
        }
    }
}

/**
 * The usage of the agents that are shown, read from their own commands and read again every [interval]: a reading that fails is no reading,
 * and an agent that has no source has no meter. Nothing is read for an agent that is not wanted.
 *
 * An agent is read for each of its accounts ([usageAccounts]): the environments in use that are asked for lead to one or more of them, each read once.
 *
 * @param resolve What an environment is, asked at each reading: its file may have been edited. Standard is `null`.
 * @param base The environment that KaTTY was started with.
 */
public class UsageService(
    private val scope: CoroutineScope,
    private val sources: Map<Agent, UsageSource>,
    private val interval: Duration = 2.minutes,
    private val resolve: (String?) -> EnvironmentResolution = { if (it == null) EnvironmentResolution.Standard else EnvironmentResolution.Missing(it) },
    private val base: () -> Map<String, String> = { System.getenv() },
) {
    private val mutableReadings = MutableStateFlow<Map<Agent, AgentUsage>>(emptyMap())

    /**
     * What the agents say of their usage, for the ones that were read. An agent that none of its accounts could be read for is not there; one that
     * some could be read for has all of them, the others with no reading.
     */
    public val readings: StateFlow<Map<Agent, AgentUsage>> get() = mutableReadings

    private val mutableProblems = MutableStateFlow<Map<Agent, String>>(emptyMap())

    /**
     * Why the last reading of an agent failed, for the agents whose last reading failed: what its source said ([UsageProblem]), else that it failed.
     * A reading that works takes it away.
     */
    public val problems: StateFlow<Map<Agent, String>> get() = mutableProblems

    private val mutableRefreshing = MutableStateFlow(false)

    /** Whether the agents are being read: the host shows that the refresh is not available while it is. */
    public val refreshing: StateFlow<Boolean> get() = mutableRefreshing

    private var wanted: Set<Agent> = emptySet()
    private var environments: List<String?> = listOf(null)
    private var spendOptions: SpendOptions = SpendOptions.NONE
    private var loop: Job? = null
    private val reading = Mutex()

    /**
     * Reads [agents] now and from then on, for the accounts of [environments] (`null` is Standard; none, and nothing is read). Agents that are no
     * longer wanted lose their reading, and so do the accounts that no environment leads to any more.
     *
     * @param spend How the agents that count what they spent say it ([spendPeriods]): when a day starts, and the window of the last days. A change
     * reads them again, and takes the period that is no longer asked for off what was read.
     */
    @Synchronized
    public fun want(agents: Set<Agent>, environments: List<String?> = listOf(null), spend: SpendOptions = SpendOptions.NONE) {
        val relevant = if (environments.isEmpty()) emptySet() else agents.filter { it in sources }.toSet()
        if (relevant == wanted && environments == this.environments && spend == spendOptions && loop != null) return
        wanted = relevant
        this.environments = environments
        spendOptions = spend
        val periods = spendPeriodLabels(spend.lastDays)
        mutableReadings.value = mutableReadings.value.mapNotNull { (agent, usage) ->
            if (agent !in relevant) return@mapNotNull null
            // What stays is what was read for the accounts that are still asked for, with the names of the environments that lead to them now.
            val accounts = accountsOf(agent).map { account ->
                val reading = usage.accounts.firstOrNull { it.key == account.key }?.reading
                AccountUsage(account.key, account.environments, reading?.copy(spend = reading.spend.filter { it.label in periods }))
            }
            if (accounts.none { it.reading != null }) null else agent to AgentUsage(accounts)
        }.toMap()
        mutableProblems.value = mutableProblems.value.filterKeys { it in relevant }
        restart()
    }

    private fun accountsOf(agent: Agent): List<UsageAccount> = usageAccounts(agent, environments, resolve, base())

    /**
     * Reads the wanted agents now, which is the same as the loop doing it, and then every [interval] from this reading. Nothing happens while
     * they are being read: a second request would only queue the commands behind the first.
     */
    @Synchronized
    public fun refreshNow() {
        if (wanted.isEmpty() || mutableRefreshing.value) return
        restart()
    }

    // The loop is made again so that the next reading is an interval after this one, wherever the last one was.
    private fun restart() {
        loop?.cancel()
        loop = if (wanted.isEmpty()) null else scope.launch {
            while (true) {
                refresh()
                delay(interval)
            }
        }
    }

    /** Reads the wanted agents again, one after the other: they are slow, and each is a program that starts. */
    public suspend fun refresh() {
        reading.withLock {
            if (wanted.isEmpty()) return
            mutableRefreshing.value = true
            try {
                readWanted()
            } finally {
                mutableRefreshing.value = false
            }
        }
    }

    private suspend fun readWanted() {
        for (agent in wanted) {
            val source = sources[agent] ?: continue
            // The accounts are worked out at each reading: the environments' files may have been edited since the last one.
            val problems = mutableListOf<String>()
            val accounts = accountsOf(agent).map { account ->
                val reading = try {
                    source.read(account.change, spendOptions).also { if (it == null) problems += UNREADABLE }
                } catch (e: CancellationException) {
                    // The readings were started again (what is wanted changed): this one is not a failure, and what was read stays.
                    throw e
                } catch (e: UsageProblem) {
                    logger.debug("Could not read the usage of {} for {}: {}", agent, account.environments, e.message)
                    problems += e.message ?: UNREADABLE
                    null
                } catch (e: Exception) {
                    logger.debug("Could not read the usage of {} for {}", agent, account.environments, e)
                    problems += UNREADABLE
                    null
                }
                AccountUsage(account.key, account.environments, reading)
            }
            // A reading that did not suspend may end after the loop was cancelled: it is not written over what the new one does.
            currentCoroutineContext().ensureActive()
            val read = accounts.any { it.reading != null }
            mutableReadings.value = if (!read) mutableReadings.value - agent else mutableReadings.value + (agent to AgentUsage(accounts))
            // An agent fails when none of its accounts could be read: one that some were read for shows them.
            mutableProblems.value = if (read) mutableProblems.value - agent else mutableProblems.value + (agent to problems.distinct().joinToString("; "))
        }
    }

    /** Stops reading. */
    @Synchronized
    public fun stop() {
        loop?.cancel()
        loop = null
    }

    public companion object {
        /** Why a reading failed, when its source did not say. */
        public const val UNREADABLE: String = "the command failed, or printed what KaTTY cannot read"
    }
}

/**
 * The periods that an agent with no allowance says what it spent over, each with when it starts, in milliseconds since the epoch, and each up to
 * [now]: today, this week (from Monday, whatever the locale) and this month; then, when [SpendOptions.lastDays] is not `null` (the user's window,
 * [Settings.spendLastDays]), the last days, today included: the last 7 days start 6 days before today. It comes last, since the rail shows only the
 * first period.
 *
 * **A day starts at [SpendOptions.dayStartHour]** as it is in [zone] (midnight by default), and so do the week, the month and the window: with 4 h,
 * Tuesday at 1:02 is still Monday, and Monday at 1:02 still the week before. An hour that does not exist that day (the clocks go forward) is the
 * first one after it.
 *
 * The labels are what [UsageSpend] shows, and what the periods that the user hides are kept by ([usageKey]).
 */
internal fun spendPeriods(now: Instant, zone: ZoneId, options: SpendOptions = SpendOptions.NONE): List<Pair<String, Long>> {
    val local = now.atZone(zone)
    // The day that it is for the user: the one before while its start hour has not come.
    val day = local.toLocalDate().let { if (local.hour < options.dayStartHour) it.minusDays(1) else it }
    return listOfNotNull(
        "Today" to day,
        "This week" to day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)),
        "This month" to day.withDayOfMonth(1),
        options.lastDays?.let { lastDaysLabel(it) to day.minusDays(it - 1L) },
    ).map { (label, since) -> label to since.atTime(options.dayStartHour, 0).atZone(zone).toInstant().toEpochMilli() }
}

/** The labels of [spendPeriods], in their order. */
internal fun spendPeriodLabels(lastDays: Int?): List<String> = listOf("Today", "This week", "This month") + listOfNotNull(lastDays?.let(::lastDaysLabel))

/**
 * What the window of the last [days] days is called: `Last 7 days`. Not `7 days`, which was the name of the week before it started on
 * Monday, and which [Settings.migrated] renames in what the user hid.
 */
public fun lastDaysLabel(days: Int): String = "Last $days days"

/**
 * What OpenCode (or Kilo Code, whose CLI is OpenCode's) spent today, this week, this month (and over the last days, when the user asked: [spendPeriods]), from its own database
 * ([OpenCodeStore.spend]): what the assistant's answers cost, in all the sessions. A period that cannot be read is no reading for the agent.
 *
 * @param agent Whose database it is.
 * @param zone Where a day and a month start.
 */
public class OpenCodeUsageSource internal constructor(
    private val store: OpenCodeStore,
    private val clock: () -> Instant,
    private val zone: ZoneId,
    private val agent: Agent = Agent.OPENCODE,
) : UsageSource {
    public constructor() : this(OpenCodeStore(), Instant::now, ZoneId.systemDefault())

    override suspend fun read(environment: EnvironmentChange): UsageReading? = read(environment, SpendOptions.NONE)

    override suspend fun read(environment: EnvironmentChange, options: SpendOptions): UsageReading? = withContext(Dispatchers.IO) {
        val spend = spendPeriods(clock(), zone, options).map { (label, since) -> UsageSpend(label, store.spend(since) ?: return@withContext null) }
        UsageReading(agent, windows = emptyList(), spend = spend)
    }
}

/**
 * What omp spent today, this week, this month (and over the last days, when the user asked: [spendPeriods]), from its own statistics database (`~/.omp/stats.db`): what each of its requests cost.
 *
 * Its `omp stats -j` prints the last 24 hours and nothing else (it has no option for a range, and the series are by hour and by day in UTC), so the periods
 * are not read from what it prints. What the command does that matters is **to bring the database up to date**: omp does not keep it while it runs, it reads the
 * files of the sessions when `omp stats` runs, from where it left (a third of a second when there is nothing new). So the command is run, its output is left
 * alone, and the database is read, **read-only**, with the same periods as the other agents. A command that fails, or a database that cannot be read, is no
 * reading for the agent: a database that is not up to date would be a wrong number.
 *
 * @param zone Where a day and a month start.
 */
public class OmpUsageSource internal constructor(
    private val executable: Path,
    private val directory: Path,
    private val database: Path,
    private val runner: CommandRunner,
    private val clock: () -> Instant,
    private val zone: ZoneId,
) : UsageSource {
    public constructor(executable: Path, directory: Path) : this(
        executable, directory, Path.of(System.getProperty("user.home"), ".omp", "stats.db"), ProcessCommandRunner, Instant::now, ZoneId.systemDefault(),
    )

    override suspend fun read(environment: EnvironmentChange): UsageReading? = read(environment, SpendOptions.NONE)

    override suspend fun read(environment: EnvironmentChange, options: SpendOptions): UsageReading? = withContext(Dispatchers.IO) {
        val sync = runner.run(listOf(executable.toString(), "stats", "-j"), directory, TIMEOUT_MS, environment)
        if (sync?.exitCode != 0) return@withContext null
        val spend = SqliteDatabase.read(database) { db ->
            spendPeriods(clock(), zone, options).map { (label, since) ->
                UsageSpend(label, db.query("SELECT COALESCE(SUM(cost_total), 0) FROM messages WHERE timestamp >= ?", since) { it.double(0) ?: 0.0 }.first())
            }
        } ?: return@withContext null
        UsageReading(Agent.OMP, windows = emptyList(), spend = spend)
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
    }
}

/**
 * What Copilot CLI spent today, this week, this month (and over the last days, when the user asked: [spendPeriods]), from its own database (`session-store.db`, in its folder: [copilotHome]), read-only: the AI
 * credits of its requests (`assistant_usage_events.total_nano_aiu`, credits × 10⁹), at $0.01 a credit, the price GitHub gives them before what a plan
 * includes. The table is not documented by Copilot.
 *
 * `created_at` is written in two forms (`2026-12-02T14:41:17.333Z` by Copilot, `2026-12-02 14:41:17` by the column's default, both UTC): it is compared
 * with `julianday`, which reads both, and never as text. A database that is not there (Copilot never ran) is nothing spent; one without the table
 * (a Copilot that does not record it) or that cannot be read is a [UsageProblem].
 *
 * @param database Where the database is, for the environment of the account that is read (its `COPILOT_HOME`).
 * @param zone Where a day, a week and a month start.
 */
public class CopilotUsageSource internal constructor(
    private val database: (EnvironmentChange) -> Path,
    private val clock: () -> Instant,
    private val zone: ZoneId,
) : UsageSource {
    public constructor() : this({ change -> copilotHome(change).resolve("session-store.db") }, Instant::now, ZoneId.systemDefault())

    override suspend fun read(environment: EnvironmentChange): UsageReading? = read(environment, SpendOptions.NONE)

    override suspend fun read(environment: EnvironmentChange, options: SpendOptions): UsageReading? = withContext(Dispatchers.IO) {
        val path = database(environment)
        val periods = spendPeriods(clock(), zone, options)
        if (!Files.exists(path)) return@withContext UsageReading(Agent.COPILOT, windows = emptyList(), spend = periods.map { (label, _) -> UsageSpend(label, 0.0) })
        // The block of `read` cannot throw (what it throws is a failure to read): a database without the table answers no list.
        val spend = SqliteDatabase.read(path) block@{ db ->
            val recorded = db.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'assistant_usage_events'") { true }.isNotEmpty()
            if (!recorded) return@block emptyList()
            periods.map { (label, since) ->
                val nano = db.query(SPENT_SINCE, Instant.ofEpochMilli(since).toString()) { it.long(0) ?: 0L }.first()
                UsageSpend(label, nano * USD_PER_NANO_CREDIT)
            }
        } ?: throw UsageProblem("the database of Copilot CLI could not be read")
        if (spend.isEmpty()) throw UsageProblem("this version of Copilot CLI does not record its usage")
        UsageReading(Agent.COPILOT, windows = emptyList(), spend = spend)
    }

    private companion object {
        const val SPENT_SINCE = "SELECT COALESCE(SUM(total_nano_aiu), 0) FROM assistant_usage_events WHERE julianday(created_at) >= julianday(?)"

        // A credit is $0.01, and the column counts credits × 10⁹.
        const val USD_PER_NANO_CREDIT = 0.01 / 1e9
    }
}

/**
 * The folder of Copilot CLI: its `COPILOT_HOME` in [change] (an environment of KaTTY), else the application's own unless [change] takes it out,
 * else `~/.copilot`. An empty one is none.
 */
public fun copilotHome(change: EnvironmentChange, home: String = System.getProperty("user.home"), inherited: String? = System.getenv(COPILOT_HOME)): Path {
    val folder = change.variables[COPILOT_HOME] ?: inherited.takeIf { COPILOT_HOME !in change.unset }
    return folder?.takeIf { it.isNotEmpty() }?.let { Path.of(home).resolve(it) } ?: Path.of(home, ".copilot")
}

private const val COPILOT_HOME = "COPILOT_HOME"

/** The agents whose usage KaTTY can read, once they are installed: the ones that [usageSources] makes a source for. */
public val Agent.readsUsage: Boolean get() = this in AGENTS_WITH_USAGE

private val AGENTS_WITH_USAGE = setOf(Agent.CLAUDE, Agent.CODEX, Agent.ANTIGRAVITY, Agent.COPILOT, Agent.OPENCODE, Agent.KILO, Agent.OMP)

/** Where the reading of an agent's usage is, as the settings show it next to an installed agent. */
public sealed interface UsageStatus {
    /** It is read. */
    public data object On : UsageStatus

    /** It could be, and the user does not show it. */
    public data object Off : UsageStatus

    /** KaTTY cannot read it. */
    public data object Unsupported : UsageStatus

    /** It is read, and its last reading failed, for [reason]. */
    public data class Failed(val reason: String) : UsageStatus
}

/**
 * Where the reading of [agent]'s usage is: `null` when it is not [detected], then whether KaTTY can read it at all ([readsUsage]), whether the user
 * shows it ([shown], by the agents' ids, [Settings.usageShown]), and whether its last reading failed ([problems], [UsageService.problems]).
 */
public fun usageStatus(agent: Agent, detected: Boolean, shown: Set<String>, problems: Map<Agent, String>): UsageStatus? = when {
    !detected -> null
    !agent.readsUsage -> UsageStatus.Unsupported
    agent.id !in shown -> UsageStatus.Off
    else -> problems[agent]?.let { UsageStatus.Failed(it) } ?: UsageStatus.On
}

/**
 * The sources of the agents that are installed, which have a command that reports their usage. What a command is run with is asked at each reading
 * ([UsageSource.read]): an account for each environment in use ([usageAccounts]).
 */
public fun usageSources(detected: Map<Agent, Path>, directory: Path): Map<Agent, UsageSource> = buildMap {
    detected[Agent.CLAUDE]?.let { put(Agent.CLAUDE, ClaudeUsageSource(it, directory)) }
    detected[Agent.ANTIGRAVITY]?.let { put(Agent.ANTIGRAVITY, AntigravityUsageSource(it, directory)) }
    detected[Agent.CODEX]?.let { put(Agent.CODEX, CodexUsageSource(listOf(it.toString(), "app-server"), directory)) }
    // It has no allowance: what it spent is read from its database.
    detected[Agent.OPENCODE]?.let { put(Agent.OPENCODE, OpenCodeUsageSource()) }
    // It has no allowance either: what it spent is read from its statistics database, which its own command brings up to date.
    detected[Agent.OMP]?.let { put(Agent.OMP, OmpUsageSource(it, directory)) }
    detected[Agent.KILO]?.let { put(Agent.KILO, OpenCodeUsageSource(OpenCodeStore.kilo(), Instant::now, ZoneId.systemDefault(), Agent.KILO)) }
    // Its credits are in its own database, in the folder that the environment of each account gives it.
    if (Agent.COPILOT in detected) put(Agent.COPILOT, CopilotUsageSource())
}
