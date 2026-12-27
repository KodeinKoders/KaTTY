package app.katty.terminal

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the marks of the commands become when what is on the screen is erased: a command whose start is erased is gone, and no other one is. */
class CommandMarksEraseTest {
    private val sessions = mutableListOf<TerminalSession>()

    @AfterTest
    fun closeSessions() = sessions.forEach { it.close() }

    private fun TerminalFrame.text(row: Int): String = rows[row].cells.joinToString("") { it.text.ifEmpty { " " } }.trimEnd()

    private fun TerminalFrame.text(): String = rows.indices.joinToString("\n") { text(it) }

    private fun TerminalSession.awaitFrame(condition: (TerminalFrame) -> Boolean): TerminalFrame = runBlocking {
        try {
            withTimeout(TIMEOUT_MS) { frames.first(condition) }
        } catch (e: TimeoutCancellationException) {
            throw AssertionError("No frame matched in ${TIMEOUT_MS}ms. The last one:\n${frames.value.text()}\n${frames.value.commandMarks}", e)
        }
    }

    // A program that writes what a shell with the integration does, each of [writes] a while after the one before it: a frame is made between two.
    private fun shell(vararg writes: String, rows: Int = 12): TerminalSession = start(writes.joinToString("; sleep 0.3; ") { "printf '$it'" }, rows)

    private fun start(script: String, rows: Int = 12, scrollbackMaxBytes: Long = 10_000_000): TerminalSession =
        TerminalSession.start(40, rows, command = sh("$script; sleep 30"), scrollbackMaxBytes = scrollbackMaxBytes).also { sessions += it }

    private val a = """\033]133;A\007"""
    private val b = """\033]133;B\007"""
    private val c = """\033]133;C\007"""
    private fun d(code: Int) = """\033]133;D;$code\007"""

    // A command that runs: the prompt, what was typed, and what the program writes.
    private fun running(typed: String, output: String = "", prompt: String = "$ ") = "$a$prompt$b$typed\\r\\n$c$output"

    private fun command(typed: String, output: String, prompt: String = "$ ") = running(typed, output, prompt) + d(0)

    // The prompt that the shell waits at. What is typed there is what a test waits for, to have a frame of everything before it.
    private val ready = "$a$ ${b}ready"

    // On the rows 0 to 2 and 3 to 4.
    private val twoCommands = command("ls", "one\\r\\ntwo\\r\\n") + command("date", "monday\\r\\n")

    // What `clear` writes on macOS, and with the ncurses of Linux.
    private val clearOnMacOs = """\033[3J\033[H\033[2J"""
    private val clearOnLinux = """\033[H\033[2J\033[3J"""

    private fun TerminalFrame.marks(): List<String> = commandMarks.map { "${it.command} ${it.top}..${it.bottom}" }

    private fun TerminalSession.ready(): TerminalFrame = awaitFrame { "ready" in it.text() }

    @Test
    fun theCommandsAreMarkedUntilSomethingIsErased() {
        assertEquals(listOf("ls 0..2", "date 3..4"), shell(twoCommands + ready).ready().marks())
    }

    @Test
    fun clearOnMacOsForgetsTheCommandsThatWereOnTheScreen() {
        val session = shell(twoCommands + command("clear", clearOnMacOs) + ready)

        assertEquals(emptyList(), session.ready().marks())
    }

    @Test
    fun clearOnLinuxForgetsTheCommandsThatWereOnTheScreen() {
        val session = shell(twoCommands + command("clear", clearOnLinux) + ready)

        assertEquals(emptyList(), session.ready().marks())
    }

    @Test
    fun aClearThatComesInAWriteOfItsOwnForgetsThemAtOnce() {
        val session = shell(twoCommands + running("clear"), clearOnMacOs, d(0) + ready)
        session.awaitFrame { it.marks() == listOf("ls 0..2", "date 3..4", "clear 5..5") }

        // Before the shell says that it ended.
        assertEquals(emptyList(), session.awaitFrame { it.text().isBlank() }.marks())
        assertEquals(emptyList(), session.ready().marks())
    }

    @Test
    fun theCommandsThatFollowAClearAreTheOnlyOnes() {
        val session = shell(twoCommands + command("clear", clearOnMacOs) + command("id", "me\\r\\n") + command("pwd", "here\\r\\nor there\\r\\n") + ready)

        val frame = session.ready()

        assertEquals(listOf("id 0..1", "pwd 2..4"), frame.marks())
        // What a click on each bar selects.
        assertEquals(
            listOf("me", "here\nor there"),
            frame.commandMarks.map { mark ->
                assertTrue(session.selectCommandOutput(mark.id))
                session.selectedText()
            },
        )
    }

    @Test
    fun aCommandThatWasErasedIsNotTheOutputOfAnotherOne() {
        val session = shell(twoCommands + ready.replace("ready", "clear"), "\\r\\n$c$clearOnLinux" + d(0) + command("id", "me\\r\\n") + ready)
        val erased = session.awaitFrame { it.commandMarks.size == 2 && "clear" in it.text() }.commandMarks

        session.ready()

        for (mark in erased) {
            assertFalse(session.selectCommandOutput(mark.id), "${mark.command}")
            assertEquals(null, session.commandOutput(mark.id), "${mark.command}")
        }
    }

    @Test
    fun aCommandThatClearedTheScreenIsStillTheLastOne() {
        // `clear && make`: its line is erased, and it goes on. The host is told of its end, and asks what it was.
        val session = shell(twoCommands + ready.replace("ready", "clear && make"), "\\r\\n$c", clearOnMacOs, "error\\r\\n", d(2) + ready)

        // The screen that it erased is in the history, and what it writes next is on the row below.
        assertEquals(listOf("clear && make 0..0"), session.awaitFrame { "error" in it.text() }.marks())
        assertEquals("clear && make" to null, session.lastCommand()?.let { it.command to it.finishedAt })

        assertEquals(listOf("clear && make 0..0"), session.ready().marks())
        assertEquals("clear && make" to 2, session.lastCommand()?.let { it.command to it.exitCode })
    }

    @Test
    fun aCommandThatClearsTheScreenInTheWriteThatStartsItKeepsItsLine() {
        // Fast enough for the mark and what `clear` writes to be read at once: the line is gone when the write is over.
        for (clear in listOf(clearOnMacOs, clearOnLinux)) {
            val session = shell(twoCommands + running("clear && make", clear + "error\\r\\n"), d(2) + ready)
            session.awaitFrame { "error" in it.text() }
            assertEquals("clear && make" to null, session.lastCommand()?.let { it.command to it.finishedAt })

            session.ready()
            assertEquals("clear && make" to 2, session.lastCommand()?.let { it.command to it.exitCode })
        }
    }

    @Test
    fun theLineThatACommandErasedIsWhatItsFirstRowSaid() {
        // The rows have 40 columns, 38 of them after the prompt.
        val lines = mapOf(
            "clear && ./gradlew build" to "clear && ./gradlew build",
            "clear && ./gradlew build test check deploy" to "clear && ./gradlew build test check de",
            "clear              right" to "clear",
            "clear && echo 日本" to "clear && echo 日本",
            "clear && cat cafe\u0301.txt" to "clear && cat cafe\u0301.txt",
        )
        for ((typed, line) in lines) {
            val session = shell(running(typed, clearOnLinux), d(0) + ready)
            session.ready()
            assertEquals(line to 0, session.lastCommand()?.let { it.command to it.exitCode }, typed)
        }
    }

    @Test
    fun aCommandThatOpensTheAlternateScreenInTheWriteThatStartsItKeepsItsLine() {
        // The first row of the program is where the line is, on the other screen.
        val vim = """\033[?1049h\033[H\033[2J~ VIM - Vi IMproved"""
        // The second one takes two rows, and is read in full once the program is left.
        val long = "vim src/main/kotlin/app/katty/terminal/CommandMarks.kt"
        for ((typed, meanwhile) in listOf("vim notes.txt" to "vim notes.txt", long to long.take(38))) {
            val session = shell(running(typed, vim), """\033[?1049l""" + d(0) + ready)
            session.awaitFrame { "IMproved" in it.text() }
            assertEquals(meanwhile, session.lastCommand()?.command)

            session.ready()
            assertEquals(typed to 0, session.lastCommand()?.let { it.command to it.exitCode })
        }
    }

    @Test
    fun theEndOfACommandThatClearedTheScreenIsNotTheEndOfTheShellItRunsIn() {
        // A shell in a shell: its own line is erased too, and it still runs.
        val session = shell(running("bash", "$a# ${b}clear"), "\\r\\n$c", clearOnMacOs, d(3) + ready)

        session.ready()

        assertEquals("clear" to 3, session.lastCommand()?.let { it.command to it.exitCode })
    }

    @Test
    fun theLineOfACommandThatWroteOverItInTheSameWriteIsNotWhatItWrote() {
        val session = shell(running("draw", """\033[H\033[2Jhello world\r\n""") + d(0) + ready)

        session.ready()

        assertTrue(session.lastCommand()?.command in listOf(null, "draw"), "${session.lastCommand()}")
    }

    @Test
    fun aProgramThatClearsTheScreenAgainAndAgainLeavesNoCommandUnderIt() {
        val tick = """\033[H\033[2JEvery 2s: """
        val session = shell(twoCommands + running("watch"), "${tick}first\\r\\na\\r\\nb\\r\\nc\\r\\nd\\r\\ne", "${tick}second", "\\r\\n" + d(0) + ready)

        // (A command that started above the viewport is another thing: its own bar, which goes on.)
        for (text in listOf("first", "second", "ready")) {
            val frame = session.awaitFrame { text in it.text() }
            assertEquals(emptyList(), frame.commandMarks.filter { !it.startsAbove }, text)
        }
    }

    @Test
    fun erasingBelowTheCursorForgetsTheCommandsBelowItOnly() {
        // From the row of "one", on.
        val session = shell(twoCommands + running("menu", """\033[2;1H\033[J""") + "x\\r\\n" + d(0) + ready)

        assertEquals(listOf("ls 0..2"), session.ready().marks())
    }

    @Test
    fun erasingAboveTheCursorForgetsTheCommandsAboveItOnly() {
        // As far as the row of "two", which is the last of `ls`.
        val session = shell(twoCommands + running("menu", """\033[3;10H\033[1J\033[7;1H""") + d(0) + ready)

        assertEquals(listOf("date 3..4", "menu 5..5"), session.ready().marks())
    }

    @Test
    fun aCommandWhoseOutputIsErasedAndNotItsLineIsStillThere() {
        val session = shell(twoCommands + running("menu", """\033[5;1H\033[J""") + d(0) + ready)

        assertEquals(listOf("ls 0..2", "date 3..4"), session.ready().marks())
    }

    @Test
    fun aCommandThatAProgramWroteOverIsGone() {
        // It does not erase first: it writes from the top.
        val session = shell(twoCommands + running("draw", """\033[Hhello world\r\n\033[7;1H""") + d(0) + ready)

        assertEquals(listOf("date 3..4", "draw 5..5"), session.ready().marks())
    }

    @Test
    fun aProgramOnTheAlternateScreenForgetsNoCommand() {
        val session = shell(twoCommands + running("vim"), """\033[?1049h\033[H\033[2Jin the editor""", """\033[2J\033[?1049l""" + d(0) + ready)
        assertEquals(emptyList(), session.awaitFrame { "in the editor" in it.text() }.marks())

        assertEquals(listOf("ls 0..2", "date 3..4", "vim 5..5"), session.ready().marks())
    }

    @Test
    fun aProgramThatScrollsAllButTheLastRowForgetsNoCommand() {
        // What `apt` does to keep its progress bar at the bottom.
        val session = shell(twoCommands + running("apt", """\033[1;11r\033[11;1Hx\r\nx\r\nx\r\n\033[r\033[12;1H""") + d(0) + ready)

        assertEquals(listOf("date 0..1", "apt 2..10"), session.ready().marks())
    }

    @Test
    fun ctrlLKeepsTheCommandsInTheHistory() {
        // The shell draws the prompt again, with the end of it (B) and not its start (A).
        val session = shell("$twoCommands$a$ $b", """\033[H\033[2J$ """ + b + "ready")
        assertEquals(emptyList(), session.ready().marks())

        session.scrollToTop()

        assertEquals(listOf("ls 0..2", "date 3..4"), session.awaitFrame { it.scrollbar?.offset == 0L }.marks())
    }

    @Test
    fun aPromptDrawnAgainWithoutItsStartForgetsWhatWasErasedUnderIt() {
        // `clear` of some terminals erases below the home, which pushes nothing into the history. The new prompt is longer than the old ones, so
        // it is where what was typed at them was.
        val session = shell("$twoCommands$a$ $b", """\033[H\033[J""" + "~/projects $ " + b + "ready")

        assertEquals(emptyList(), session.ready().marks())
    }

    @Test
    fun aPromptDrawnAgainWhereItWasForgetsNothing() {
        val session = shell("$twoCommands$a$ $b", """\r\033[J$ """ + b + "ready")

        assertEquals(listOf("ls 0..2", "date 3..4"), session.ready().marks())
    }

    @Test
    fun aPromptAtTheTopOfAScreenThatWasNotErasedForgetsOnlyTheCommandItIsDrawnOver() {
        // The cursor went home (`tput home`), and nothing else: the other commands are still there to see.
        val session = shell(twoCommands + running("home", """\033[H""") + d(0) + ready)

        val frame = session.ready()

        assertEquals("$ date", frame.text(3))
        assertEquals(listOf("date", "home"), frame.commandMarks.map { it.command })
    }

    @Test
    fun clearingTheScreenWhileACommandRunsForgetsTheCommandsAboveIt() {
        val session = shell(twoCommands + running("cat", "typed"))
        session.awaitFrame { "typed" in it.text() }

        session.clearScreen()

        assertEquals(emptyList(), session.awaitFrame { "monday" !in it.text() }.marks())
    }

    @Test
    fun clearingTheScreenKeepsTheCommandsThatAreInTheHistory() {
        // ED 2 with no ED 3, as many programs do.
        val lines = (1..12).joinToString("") { "$it\\r\\n" }
        val session = shell(twoCommands + command("seq", lines) + command("cls", """\033[H\033[2J""") + ready)
        assertEquals(emptyList(), session.ready().marks())

        session.scrollToTop()

        assertEquals(listOf("ls 0..2", "date 3..4", "seq 5..11"), session.awaitFrame { it.scrollbar?.offset == 0L }.marks())
    }

    @Test
    fun aCommandErasedBeforeALongOutputIsNotInTheHistory() {
        // `clear && seq 1 30`, in one write: the rows that were erased are in the history when they are looked at.
        val lines = (1..30).joinToString("") { "$it\\r\\n" }
        val session = shell(twoCommands + running("clear && seq", clearOnLinux + lines) + d(0) + ready)
        session.ready()

        session.scrollToTop()

        assertEquals(emptyList(), session.awaitFrame { it.scrollbar?.offset == 0L }.marks())
    }

    @Test
    fun aCommandWhosePromptLeftTheHistoryWhileItRanIsStillTheLastOne() {
        // The history keeps the end of the output only.
        val session = start("printf '${running("seq")}'; seq 1 200000; printf '${d(4)}$ready'", scrollbackMaxBytes = 1_000_000)

        assertEquals(emptyList(), session.ready().marks())
        assertEquals("seq" to 4, session.lastCommand()?.let { it.command to it.exitCode })
    }

    @Test
    fun aShellWithoutTheEndOfThePromptForgetsWhatWasErased() {
        // fish has no mark B: its commands start where its prompt does, which is an empty line in some themes.
        for (prompt in listOf("> ", "\\r\\n> ")) {
            fun fish(typed: String, output: String) = "$a$prompt$typed\\r\\n$c$output" + d(0)
            val commands = fish("ls", "one\\r\\n") + fish("date", "monday\\r\\n")

            assertEquals(2, shell("$commands$a${prompt}ready").ready().commandMarks.size, prompt)
            assertEquals(0, shell(commands + fish("clear", clearOnMacOs) + "$a${prompt}ready").ready().commandMarks.size, prompt)
        }
    }

    @Test
    fun resizingForgetsNoCommand() {
        // A prompt as wide as the screen, a wide character, a line that starts with a blank, and one that wraps.
        val session = shell(
            command("ls", "one\\r\\n", prompt = "x".repeat(38) + "$ ") + command("日本", "two\\r\\n") + command(" pwd", "three\\r\\n") +
                command("echo " + "y".repeat(50), "four\\r\\n") + ready,
            rows = 40,
        )
        val before = session.ready()
        assertEquals(4, before.commandMarks.size)

        for (cols in listOf(39, 20, 7, 3, 2, 5, 41, 80, 40)) {
            session.resize(cols, 40, 8, 16)
            // The frame is what looks for the commands that are gone. (Some are in the history when the lines wrap.)
            session.awaitFrame { it.cols == cols }
            assertEquals(emptyList(), before.commandMarks.filter { session.command(it.id) == null }, "$cols columns")
        }
        assertEquals(before.marks(), session.awaitFrame { it.marks() == before.marks() }.marks())
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
