package app.katty.core

import app.katty.terminal.sh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class UsageServiceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val directory: Path = Files.createTempDirectory("katty-usage")

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        directory.toFile().deleteRecursively()
    }

    private fun reading(agent: Agent, percent: Int) = UsageReading(agent, listOf(UsageWindow("Session", percent, null)))

    private fun AgentUsage.percent() = readings.single().reading!!.primary!!.percentUsed

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(condition(), what)
    }

    @Test
    fun readsTheAgentsThatAreWantedAndOnlyThose() {
        val read = mutableListOf<Agent>()
        val service = UsageService(
            scope,
            mapOf(
                Agent.CLAUDE to UsageSource { synchronized(read) { read += Agent.CLAUDE }; reading(Agent.CLAUDE, 82) },
                Agent.CODEX to UsageSource { synchronized(read) { read += Agent.CODEX }; reading(Agent.CODEX, 41) },
            ),
            interval = 60_000.milliseconds,
        )

        service.want(setOf(Agent.CLAUDE))
        await("claude is read") { service.readings.value[Agent.CLAUDE] != null }

        assertEquals(82, service.readings.value.getValue(Agent.CLAUDE).percent())
        assertNull(service.readings.value[Agent.CODEX])
        assertEquals(listOf(Agent.CLAUDE), synchronized(read) { read.toList() })
        service.stop()
    }

    // What the user sets of the spend lines (the window of the last days, the hour a day starts at) reaches the source, each change reads again,
    // and turning the window off takes its line off what was read, at once.
    @Test
    fun theSpendOptionsAreGivenToTheSourcesAndChangingThemReadsAgain() {
        val asked = java.util.concurrent.CopyOnWriteArrayList<SpendOptions>()
        val source = object : UsageSource {
            override suspend fun read(environment: EnvironmentChange): UsageReading? = read(environment, SpendOptions.NONE)

            override suspend fun read(environment: EnvironmentChange, options: SpendOptions): UsageReading {
                asked += options
                // The fourth reading is slow: what was read stays meanwhile.
                if (asked.size > 3) kotlinx.coroutines.delay(60_000)
                return UsageReading(Agent.COPILOT, emptyList(), spendPeriodLabels(options.lastDays).map { UsageSpend(it, 1.0) })
            }
        }
        val service = UsageService(scope, mapOf(Agent.COPILOT to source), interval = 60_000.milliseconds)
        fun labels() = service.readings.value[Agent.COPILOT]?.readings?.single()?.reading?.spend?.map { it.label }

        service.want(setOf(Agent.COPILOT))
        await("read without the window") { labels() == listOf("Today", "This week", "This month") }
        service.want(setOf(Agent.COPILOT), spend = SpendOptions(lastDays = 7))
        await("read again with it") { labels() == listOf("Today", "This week", "This month", "Last 7 days") }
        service.want(setOf(Agent.COPILOT), spend = SpendOptions(lastDays = 7, dayStartHour = 4))
        await("read again from 4 h") { asked.size == 3 }
        assertEquals(listOf(SpendOptions.NONE, SpendOptions(7, 0), SpendOptions(7, 4)), asked.toList())

        service.want(setOf(Agent.COPILOT), spend = SpendOptions(dayStartHour = 4))
        assertEquals(listOf("Today", "This week", "This month"), labels(), "Its line goes before the next reading ends")
        await("read again") { asked.size == 4 }
        assertEquals(SpendOptions(dayStartHour = 4), asked.last())
        service.stop()
    }

    @Test
    fun anAgentWithoutASourceHasNoMeter() {
        val service = UsageService(scope, mapOf(Agent.CLAUDE to UsageSource { reading(Agent.CLAUDE, 1) }), interval = 60_000.milliseconds)

        service.want(setOf(Agent.COPILOT))
        Thread.sleep(100)

        assertEquals(emptyMap(), service.readings.value)
        service.stop()
    }

    @Test
    fun changingTheAgentsWhileOneIsReadKeepsTheReadingsOfTheOthers() {
        // After their first reading, the agents are slow: a reading is in progress when the agents that are wanted change.
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val calls = java.util.concurrent.ConcurrentHashMap<Agent, AtomicInteger>()
        fun source(agent: Agent, percent: Int) = UsageSource {
            if (calls.computeIfAbsent(agent) { AtomicInteger() }.incrementAndGet() > 1) gate.await()
            reading(agent, percent)
        }
        val service = UsageService(
            scope,
            mapOf(Agent.CLAUDE to source(Agent.CLAUDE, 10), Agent.CODEX to source(Agent.CODEX, 20), Agent.COPILOT to UsageSource { reading(Agent.COPILOT, 30) }),
            interval = 60_000.milliseconds,
        )
        service.want(setOf(Agent.CLAUDE, Agent.CODEX))
        await("both are read") { service.readings.value.keys == setOf(Agent.CLAUDE, Agent.CODEX) }
        service.want(setOf(Agent.CLAUDE, Agent.CODEX, Agent.COPILOT))
        await("a slow reading of claude") { calls.getValue(Agent.CLAUDE).get() == 2 }

        // The reading that is in progress is cancelled.
        service.want(setOf(Agent.CLAUDE, Agent.CODEX))
        Thread.sleep(300)

        assertEquals(setOf(Agent.CLAUDE, Agent.CODEX), service.readings.value.keys, "The readings of the agents that are still wanted stay")
        service.stop()
    }

    @Test
    fun readsAgainAfterTheInterval() {
        val count = AtomicInteger()
        val service = UsageService(scope, mapOf(Agent.CLAUDE to UsageSource { reading(Agent.CLAUDE, count.incrementAndGet()) }), interval = 50.milliseconds)

        service.want(setOf(Agent.CLAUDE))

        await("a later reading") { (service.readings.value[Agent.CLAUDE]?.percent() ?: 0) >= 3 }
        service.stop()
    }

    @Test
    fun refreshingNowReadsAgainAtOnceAndSaysSoWhileItReads() {
        val count = AtomicInteger()
        val gate = java.util.concurrent.Semaphore(1)
        val service = UsageService(
            scope,
            mapOf(Agent.CLAUDE to UsageSource { gate.acquire(); try { reading(Agent.CLAUDE, count.incrementAndGet()) } finally { gate.release() } }),
            interval = 60_000.milliseconds,
        )
        service.want(setOf(Agent.CLAUDE))
        await("the first reading") { service.readings.value[Agent.CLAUDE] != null && !service.refreshing.value }

        // Held in the middle of a reading: it is refreshing, and asking again changes nothing.
        gate.acquire()
        service.refreshNow()
        await("it is refreshing") { service.refreshing.value }
        service.refreshNow()
        gate.release()
        await("the second reading, and no more") { count.get() == 2 && !service.refreshing.value }

        Thread.sleep(100)
        assertEquals(2, count.get())
        service.stop()
    }

    @Test
    fun withNothingWantedThereIsNothingToRefresh() {
        val service = UsageService(scope, mapOf(Agent.CLAUDE to UsageSource { reading(Agent.CLAUDE, 1) }), interval = 60_000.milliseconds)

        service.refreshNow()
        Thread.sleep(100)

        assertEquals(false, service.refreshing.value)
        assertEquals(emptyMap(), service.readings.value)
    }

    @Test
    fun aSourceThatFailsLeavesNoReadingAndDoesNotStopTheOthers() {
        val service = UsageService(
            scope,
            mapOf(
                Agent.CLAUDE to UsageSource { throw IllegalStateException("broken") },
                Agent.CODEX to UsageSource { reading(Agent.CODEX, 10) },
                Agent.ANTIGRAVITY to UsageSource { null },
            ),
            interval = 60_000.milliseconds,
        )

        service.want(setOf(Agent.CLAUDE, Agent.CODEX, Agent.ANTIGRAVITY))
        await("codex is read") { service.readings.value[Agent.CODEX] != null }

        assertEquals(setOf(Agent.CODEX), service.readings.value.keys)
        service.stop()
    }

    @Test
    fun anAgentThatIsNoLongerWantedLosesItsReading() {
        val service = UsageService(
            scope,
            mapOf(Agent.CLAUDE to UsageSource { reading(Agent.CLAUDE, 1) }, Agent.CODEX to UsageSource { reading(Agent.CODEX, 2) }),
            interval = 60_000.milliseconds,
        )
        service.want(setOf(Agent.CLAUDE, Agent.CODEX))
        await("both") { service.readings.value.size == 2 }

        service.want(setOf(Agent.CODEX))

        assertEquals(setOf(Agent.CODEX), service.readings.value.keys)
        service.stop()
    }

    private fun account(directory: String) = EnvironmentResolution.Resolved("env", EnvironmentChange(mapOf("CLAUDE_CONFIG_DIR" to directory), emptySet()), emptyList(), emptyList())

    // Two environments with their own account, as they are chosen by Claude Code's folder of settings: Codex has the same one in all of them.
    private val resolveAccounts: (String?) -> EnvironmentResolution = { name ->
        when (name) {
            null -> EnvironmentResolution.Standard
            "ghost" -> EnvironmentResolution.Missing(name)
            else -> account("/$name")
        }
    }

    private fun serviceOfAccounts(interval: kotlin.time.Duration = 60_000.milliseconds, resolve: (String?) -> EnvironmentResolution = resolveAccounts) = UsageService(
        scope,
        mapOf(
            Agent.CLAUDE to UsageSource { environment -> reading(Agent.CLAUDE, environment.variables["CLAUDE_CONFIG_DIR"]?.length ?: 1) },
            Agent.CODEX to UsageSource { reading(Agent.CODEX, 7) },
        ),
        interval,
        resolve,
        base = { mapOf("HOME" to "/home") },
    )

    @Test
    fun anAgentIsReadOnceForEachAccountThatTheEnvironmentsInUseLeadTo() {
        val service = serviceOfAccounts()

        service.want(setOf(Agent.CLAUDE, Agent.CODEX), listOf("koin", null, "kodein", "ghost"))
        await("both agents are read") { service.readings.value.keys == setOf(Agent.CLAUDE, Agent.CODEX) }

        val claude = service.readings.value.getValue(Agent.CLAUDE)
        // Standard first, and an environment that has no file is Standard.
        assertEquals(listOf(listOf(null), listOf("kodein"), listOf("koin")), claude.accounts.map { it.environments })
        assertEquals(listOf(1, 7, 5), claude.accounts.map { it.reading!!.primary!!.percentUsed })
        assertTrue(claude.severalAccounts)
        // What Codex reads its account from is the same in all of them: it is read once, and the names are all there.
        val codex = service.readings.value.getValue(Agent.CODEX)
        assertEquals(1, codex.accounts.size)
        assertFalse(codex.severalAccounts)
        assertEquals(listOf(null, "kodein", "koin"), codex.accounts.single().environments)
        service.stop()
    }

    @Test
    fun anAccountThatCannotBeReadIsThereWithNoReadingSoThatTheOthersAreToldApart() {
        val service = UsageService(
            scope,
            mapOf(Agent.CLAUDE to UsageSource { environment -> if (environment.variables["CLAUDE_CONFIG_DIR"] == "/koin") null else reading(Agent.CLAUDE, 3) }),
            60_000.milliseconds,
            resolveAccounts,
            base = { emptyMap() },
        )

        service.want(setOf(Agent.CLAUDE), listOf("koin", "kodein"))
        await("claude is read") { service.readings.value[Agent.CLAUDE] != null }

        val claude = service.readings.value.getValue(Agent.CLAUDE)
        assertEquals(listOf(listOf("kodein"), listOf("koin")), claude.accounts.map { it.environments })
        assertEquals(listOf(listOf("kodein")), claude.readings.map { it.environments })
        assertTrue(claude.severalAccounts, "The one that was read is still told from the other by its name")
        service.stop()
    }

    // An agent fails when none of its accounts could be read, with the reasons that they gave; one that some were read for shows them.
    @Test
    fun anAgentFailsOnlyWhenNoneOfItsAccountsCouldBeRead() {
        var koinWorks = false
        val service = UsageService(
            scope,
            mapOf(
                Agent.CLAUDE to UsageSource { environment ->
                    when (environment.variables["CLAUDE_CONFIG_DIR"]) {
                        "/koin" -> if (koinWorks) reading(Agent.CLAUDE, 3) else throw UsageProblem("not logged in")
                        else -> null
                    }
                },
            ),
            60_000.milliseconds,
            resolveAccounts,
            base = { emptyMap() },
        )

        service.want(setOf(Agent.CLAUDE), listOf("koin", "kodein"))
        await("claude is read") { service.problems.value[Agent.CLAUDE] != null }
        // In the order of the accounts: kodein, then koin.
        assertEquals("${UsageService.UNREADABLE}; not logged in", service.problems.value[Agent.CLAUDE])

        koinWorks = true
        runBlocking { service.refresh() }
        assertEquals(emptyMap(), service.problems.value, "One account was read")
        assertEquals(listOf(listOf("koin")), service.readings.value.getValue(Agent.CLAUDE).readings.map { it.environments })
        service.stop()
    }

    @Test
    fun withNoEnvironmentNothingIsRead() {
        val read = AtomicInteger()
        val service = UsageService(scope, mapOf(Agent.CLAUDE to UsageSource { read.incrementAndGet(); reading(Agent.CLAUDE, 1) }), 60_000.milliseconds)

        service.want(setOf(Agent.CLAUDE), emptyList())
        service.refreshNow()
        Thread.sleep(150)

        assertEquals(0, read.get())
        assertEquals(emptyMap(), service.readings.value)
    }

    @Test
    fun anAccountThatNoEnvironmentLeadsToAnyMoreLosesItsReadingAndTheOthersKeepTheirs() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val service = UsageService(
            scope,
            mapOf(Agent.CLAUDE to UsageSource { environment -> if (calls.incrementAndGet() > 2) gate.await(); reading(Agent.CLAUDE, environment.variables["CLAUDE_CONFIG_DIR"]?.length ?: 1) }),
            60_000.milliseconds,
            resolveAccounts,
            base = { emptyMap() },
        )
        service.want(setOf(Agent.CLAUDE), listOf("kodein", "koin"))
        await("both accounts") { service.readings.value[Agent.CLAUDE]?.accounts?.size == 2 }

        // The filter hides one of the environments: it is read again, slowly, and what is shown meanwhile is what stays.
        service.want(setOf(Agent.CLAUDE), listOf("koin"))

        val claude = service.readings.value.getValue(Agent.CLAUDE)
        assertEquals(listOf(listOf("koin")), claude.accounts.map { it.environments })
        assertEquals(5, claude.accounts.single().reading!!.primary!!.percentUsed)
        service.stop()
    }

    @Test
    fun theAccountsAreWorkedOutAgainAtEachReadingBecauseTheFilesOfTheEnvironmentsMayHaveBeenEdited() {
        var directory = "/one"
        val service = UsageService(
            scope,
            mapOf(Agent.CLAUDE to UsageSource { environment -> reading(Agent.CLAUDE, environment.variables.getValue("CLAUDE_CONFIG_DIR").length) }),
            60_000.milliseconds,
            { name -> if (name == null) EnvironmentResolution.Standard else account(directory) },
            base = { emptyMap() },
        )
        service.want(setOf(Agent.CLAUDE), listOf("work"))
        await("the first reading") { service.readings.value[Agent.CLAUDE]?.accounts?.single()?.reading?.primary?.percentUsed == 4 }

        directory = "/another"
        service.refreshNow()

        await("the account of the edited file") { service.readings.value[Agent.CLAUDE]?.accounts?.single()?.reading?.primary?.percentUsed == 8 }
        service.stop()
    }

    @Test
    fun theProcessRunnerGivesWhatAProgramPrintedAndItsCode() {
        val result = ProcessCommandRunner.run(sh("printf hello; exit 2"), directory, 5_000)!!

        assertEquals("hello", result.output)
        assertEquals(2, result.exitCode)
    }

    @Test
    fun aProgramThatTakesTooLongIsEnded() {
        assertNull(ProcessCommandRunner.run(sh("sleep 30"), directory, 300))
    }

    @Test
    fun theProgramsThatAProgramThatTakesTooLongStartedAreEndedWithIt() {
        val pidFile = directory.resolve("child.pid")

        // Long enough for the program to have written the file: on Windows it is a JVM (TestProgram), which printed a line in 0.96 s on CI's
        // x64 machine, and failed to write the file in the 500 ms this test once gave it.
        assertNull(ProcessCommandRunner.run(sh("sleep 60 & echo \$! > '$pidFile'; sleep 60"), directory, 5_000))

        assertTrue(Files.exists(pidFile), "The program had not written the pid of the one it started")
        val child = ProcessHandle.of(Files.readString(pidFile).trim().toLong())
        val deadline = System.nanoTime() + 2_000_000_000
        while (child.map { it.isAlive }.orElse(false) && System.nanoTime() < deadline) Thread.sleep(20)
        assertFalse(child.map { it.isAlive }.orElse(false), "The program it started was left running")
    }

    @Test
    fun whatAProgramPrintedIsReadEvenWhenAProgramItStartedKeepsTheOutputOpen() {
        // An MCP server or a helper that goes on in the background, with the output of the command.
        val result = ProcessCommandRunner.run(sh("sleep 5 & echo hello"), directory, 3_000)

        assertEquals("hello", result?.output?.trim())
    }

    @Test
    fun aProgramThatIsNotThereGivesNothing() {
        assertNull(ProcessCommandRunner.run(listOf("/nonexistent/program"), directory, 1_000))
    }

    @Test
    fun theCommandsRunInTheDirectoryOfTheApplicationAndNotInAProject() {
        val result = ProcessCommandRunner.run(sh("pwd"), directory, 5_000)!!

        assertEquals(directory.toRealPath().toString(), result.output.trim())
    }

    @Test
    fun claudeIsReadFromItsOwnCommand() = runBlocking {
        val seen = mutableListOf<List<String>>()
        val source = ClaudeUsageSource(
            Path.of("/bin/claude"), directory,
            runner = { command, _, _ -> seen += command; CommandResult(0, """{"result":"Current session: 26% used · resets 5:49am (Europe/Paris)"}""") },
            // No file of Claude Code's: the text is read, and never the one of the machine the test runs on.
            configFile = { directory.resolve(".claude.json") },
        )

        val reading = source.read(EnvironmentChange.NONE)!!

        assertEquals(listOf(listOf(Path.of("/bin/claude").toString(), "-p", "/usage", "--output-format", "json")), seen)
        assertEquals(26, reading.primary!!.percentUsed)
    }

    @Test
    fun theProcessRunnerGivesTheProgramAnEnvironment() {
        val inherited = System.getenv().keys.sorted().first { it.matches(Regex("[A-Z][A-Z_]*")) && it !in setOf("PATH", "PWD", "OLDPWD", "SHLVL", "HOME", "LANG") }
        val environment = EnvironmentChange(mapOf("FOO" to "bar"), setOf(inherited))

        // With sh, and on Windows with PowerShell, whose script is encoded: Java does not escape the double quotes of an argument there.
        fun prints(vararg names: Pair<String, String>): List<String> = if (isWindows) {
            val values = names.joinToString(", ") { (name, missing) -> "\$(if (Test-Path env:$name) { \$env:$name } else { '$missing' })" }
            val script = "[Console]::Write((@($values) -join ' '))"
            listOf("powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-EncodedCommand", java.util.Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE)))
        } else {
            sh("printf '%s' \"" + names.joinToString(" ") { (name, missing) -> "\${$name-$missing}" } + "\"")
        }

        // Windows PowerShell can take seconds to start on a slow machine (CI's ARM64).
        val result = ProcessCommandRunner.run(prints("FOO" to "none", inherited to "gone"), directory, 30_000, environment)!!

        assertEquals("bar gone", result.output)
        assertTrue(ProcessCommandRunner.run(prints(inherited to "gone"), directory, 30_000)!!.output != "gone")
    }

    @Test
    fun claudeIsReadWithTheEnvironmentItIsGivenAtEachReading() = runBlocking {
        val seen = mutableListOf<EnvironmentChange>()
        val runner = object : CommandRunner {
            override fun run(command: List<String>, directory: Path, timeoutMs: Long): CommandResult? = error("Run with its environment")

            override fun run(command: List<String>, directory: Path, timeoutMs: Long, environment: EnvironmentChange): CommandResult? {
                seen += environment
                return CommandResult(1, "")
            }
        }
        val source = ClaudeUsageSource(Path.of("/bin/claude"), directory, runner)

        source.read(EnvironmentChange(mapOf("CLAUDE_CONFIG_DIR" to "kodein"), emptySet()))
        source.read(EnvironmentChange(mapOf("CLAUDE_CONFIG_DIR" to "perso"), emptySet()))

        assertEquals(listOf("kodein", "perso"), seen.map { it.variables.getValue("CLAUDE_CONFIG_DIR") })
    }

    // What `/usage` writes in `.claude.json` when it asks the server: the same limits as the text, as data.
    private fun claudeConfig(fetchedAtMs: Long, account: String = "acc-1", loggedIn: String = "acc-1", percent: Int = 41) = """
        {"numStartups": 3, "oauthAccount": {"accountUuid": "$loggedIn"},
         "cachedUsageUtilization": {"fetchedAtMs": $fetchedAtMs, "accountUuid": "$account", "utilization": {"limits": [
           {"kind": "session", "group": "session", "percent": $percent, "severity": "normal", "resets_at": "2026-12-02T18:50:00.947639+00:00", "scope": null}
         ]}}}
    """.trimIndent()

    // The command brings the file up to date, as Claude Code does: the reading is the file's when it is this reading's, else the text's.
    @Test
    fun claudeIsReadFromTheFileThatItsCommandBringsUpToDate() = runBlocking {
        val config = directory.resolve("claude-config/.claude.json")
        Files.createDirectories(config.parent)
        val now = 1_796_225_000_000L
        var written: String? = null
        val source = ClaudeUsageSource(
            Path.of("/bin/claude"), directory,
            runner = { _, _, _ -> written?.let { config.writeText(it) }; CommandResult(0, """{"result":"Current session: 26% used · resets 5:49am (Europe/Paris)"}""") },
            configFile = { config }, clock = { now },
        )

        written = claudeConfig(fetchedAtMs = now + 4_000)
        assertEquals(41, source.read(EnvironmentChange.NONE)!!.primary!!.percentUsed, "Written by the command")
        assertEquals(java.time.Instant.parse("2026-12-02T18:50:00.947639Z"), source.read(EnvironmentChange.NONE)!!.primary!!.resetsAt)

        written = claudeConfig(fetchedAtMs = now - 50_000)
        assertEquals(41, source.read(EnvironmentChange.NONE)!!.primary!!.percentUsed, "Within the minute in which Claude Code answers from it")

        written = claudeConfig(fetchedAtMs = now - 61_000)
        assertEquals(26, source.read(EnvironmentChange.NONE)!!.primary!!.percentUsed, "An earlier reading's: the text")

        written = claudeConfig(fetchedAtMs = now, account = "acc-2")
        assertEquals(26, source.read(EnvironmentChange.NONE)!!.primary!!.percentUsed, "Another account's: the text")

        written = claudeConfig(fetchedAtMs = now).take(40)
        assertEquals(26, source.read(EnvironmentChange.NONE)!!.primary!!.percentUsed, "A file that is being written: the text")
    }

    @Test
    fun theFileOfClaudeCodeIsInItsConfigDirectoryElseInTheHome() {
        assertEquals(Path.of("/Users/me/.claude.json"), claudeConfigFile(EnvironmentChange.NONE, "/Users/me", inherited = null))
        assertEquals(Path.of("/work/claude/.claude.json"), claudeConfigFile(EnvironmentChange(mapOf("CLAUDE_CONFIG_DIR" to "/work/claude"), emptySet()), "/Users/me", inherited = "/mine"))
        assertEquals(Path.of("/mine/.claude.json"), claudeConfigFile(EnvironmentChange.NONE, "/Users/me", inherited = "/mine"))
        assertEquals(Path.of("/Users/me/.claude.json"), claudeConfigFile(EnvironmentChange(emptyMap(), setOf("CLAUDE_CONFIG_DIR")), "/Users/me", inherited = "/mine"))
    }

    @Test
    fun claudeFailingIsNoReading() = runBlocking {
        assertNull(ClaudeUsageSource(Path.of("/bin/claude"), directory, runner = { _, _, _ -> CommandResult(1, "") }).read(EnvironmentChange.NONE))
        assertNull(ClaudeUsageSource(Path.of("/bin/claude"), directory, runner = { _, _, _ -> null }).read(EnvironmentChange.NONE))
    }

    @Test
    fun antigravityIsOnlyAskedWhenItsVersionCanAnswerForFree() = runBlocking {
        val seen = mutableListOf<List<String>>()
        fun source(version: String) = AntigravityUsageSource(
            Path.of("/bin/agy"), directory,
            runner = { command, _, _ ->
                seen += command
                if (command.contains("--version")) CommandResult(0, version) else CommandResult(0, """{"command":{"data":{"groups":[{"name":"G","buckets":[{"remaining_fraction":0.5,"reset_time":"2026-10-21T16:53:27Z"}]}]}}}""")
            },
        )

        // Too old to answer without a turn: not asked, and the settings say why.
        assertEquals("Antigravity 1.1.11 or later is needed to read its usage", assertFailsWith<UsageProblem> { source("1.1.10").read(EnvironmentChange.NONE) }.message)
        val agy = Path.of("/bin/agy").toString()
        assertEquals(listOf(listOf(agy, "--version")), seen)
        seen.clear()
        assertEquals(50, source("1.3.5").read(EnvironmentChange.NONE)!!.primary!!.percentUsed)
        assertEquals(listOf(agy, "-p", "/usage", "--output-format", "json", "--print-timeout", "20s"), seen.last())
    }

    @Test
    fun codexIsAskedOverJsonRpc() = runBlocking {
        // A program that answers as the Codex server does: to initialize, then to the request for the rate limits.
        val server = sh(
            "read init; printf '%s\\n' '{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}'; read initialized; read request; " +
                "printf '%s\\n' '{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"rateLimits\":{\"primary\":{\"usedPercent\":41,\"windowDurationMins\":300,\"resetsAt\":1792000000}}}}'; sleep 30",
        )

        val reading = CodexUsageSource(server, directory).read(EnvironmentChange.NONE)!!

        assertEquals(41, reading.primary!!.percentUsed)
        assertEquals("Session", reading.primary!!.label)
    }

    @Test
    fun codexThatDoesNotAnswerIsNoReading() = runBlocking {
        assertNull(CodexUsageSource(sh("sleep 30"), directory, timeoutMs = 500).read(EnvironmentChange.NONE))
    }

    @Test
    fun theSourcesAreOnlyForTheAgentsThatHaveACommandOrADatabase() {
        val detected = Agent.entries.associateWith { Path.of("/bin/${it.executable}") }

        assertEquals(setOf(Agent.CLAUDE, Agent.CODEX, Agent.ANTIGRAVITY, Agent.COPILOT, Agent.OPENCODE, Agent.KILO, Agent.OMP), usageSources(detected, directory).keys)
        assertEquals(emptySet(), usageSources(emptyMap(), directory).keys)
    }

    // What the settings say an agent's usage can be is what has a source: the two lists cannot drift apart.
    @Test
    fun theAgentsWhoseUsageIsReadAreTheOnesThatHaveASource() {
        val detected = Agent.entries.associateWith { Path.of("/bin/${it.executable}") }

        assertEquals(Agent.entries.filter { it.readsUsage }.toSet(), usageSources(detected, directory).keys)
    }

    @Test
    fun whyAReadingFailedIsKeptUntilOneWorks() {
        var works = false
        val service = UsageService(
            scope,
            mapOf(
                Agent.CLAUDE to UsageSource { if (works) reading(Agent.CLAUDE, 5) else throw UsageProblem("too old") },
                Agent.CODEX to UsageSource { null },
                Agent.ANTIGRAVITY to UsageSource { throw IllegalStateException("broken") },
            ),
            interval = 60_000.milliseconds,
        )

        service.want(setOf(Agent.CLAUDE, Agent.CODEX, Agent.ANTIGRAVITY))
        await("the three are read") { service.problems.value.size == 3 }
        assertEquals(
            mapOf(Agent.CLAUDE to "too old", Agent.CODEX to UsageService.UNREADABLE, Agent.ANTIGRAVITY to UsageService.UNREADABLE),
            service.problems.value,
        )

        works = true
        runBlocking { service.refresh() }
        assertEquals(setOf(Agent.CODEX, Agent.ANTIGRAVITY), service.problems.value.keys, "A reading that works takes the problem away")

        service.want(setOf(Agent.CLAUDE))
        assertEquals(emptyMap(), service.problems.value, "An agent that is no longer read has no problem")
        service.stop()
    }

    @Test
    fun theStatusOfAnAgentsUsage() {
        val shown = setOf("claude", "codex")
        val problems = mapOf(Agent.CODEX to "broken", Agent.OPENCODE to "broken")

        assertEquals(null, usageStatus(Agent.CLAUDE, detected = false, shown, problems), "An agent that is not installed has none")
        assertEquals(UsageStatus.Unsupported, usageStatus(Agent.JUNIE, detected = true, setOf("junie"), problems))
        assertEquals(UsageStatus.On, usageStatus(Agent.CLAUDE, detected = true, shown, problems))
        assertEquals(UsageStatus.Off, usageStatus(Agent.OPENCODE, detected = true, shown, problems), "Not shown, it is not read: an old problem does not count")
        assertEquals(UsageStatus.Failed("broken"), usageStatus(Agent.CODEX, detected = true, shown, problems))
    }
}
