package app.katty.terminal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShellIntegrationTest {
    private val sessions = mutableListOf<TerminalSession>()
    private val collectors = mutableListOf<Job>()

    @AfterTest
    fun close() {
        collectors.forEach { it.cancel() }
        sessions.forEach { it.close() }
    }

    // A home whose shells have a prompt that starts with an empty line, as some themes' do (the shells do not take PS1 from the environment).
    private fun homeWithAPromptThatStartsWithAnEmptyLine(): Path = Files.createTempDirectory("katty-home").also {
        Files.writeString(it.resolve(".zshrc"), "PROMPT=$'\\n$ '\n")
        Files.writeString(it.resolve(".bash_profile"), "PS1=$'\\n$ '\n")
        it.toFile().deleteOnExit()
    }

    // A home whose shells have a short prompt, whatever the machine: macOS's /etc/zshrc and /etc/bashrc put the user, the host and the
    // directory in it, which on a machine with a long name made the line that a test types wrap (the shells do not take PS1 from the
    // environment). Having a .zshrc also spares zsh its first-run questions; the user's own files are not read.
    private fun emptyHome(): Path = Files.createTempDirectory("katty-home").also {
        Files.writeString(it.resolve(".zshrc"), "PROMPT='%# '\n")
        Files.writeString(it.resolve(".bash_profile"), "PS1='$ '\n")
        it.toFile().deleteOnExit()
    }

    private fun start(shell: String, home: Path, directory: Path, shellIntegration: Boolean = true, scripts: Path? = null): TerminalSession =
        TerminalSession.start(
            80, 10,
            command = listOf(shell, "-l"),
            environment = mapOf("HOME" to home.toString(), "BASH_SILENCE_DEPRECATION_WARNING" to "1"),
            directory = directory.toString(),
            shellIntegration = shellIntegration,
            shellIntegrationDirectory = scripts,
        ).also { sessions += it }

    // A directory for the scripts with spaces in its path, as the application's own has (`Application Support`).
    private fun scriptsDirectory(): Path =
        Files.createTempDirectory("katty support").also { it.toFile().deleteOnExit() }.resolve("Application Support/KaTTY/shell-integration")

    private fun TerminalSession.screen(): String = frames.value.rows.joinToString("\n") { row -> row.cells.joinToString("") { it.text.ifEmpty { " " } } }

    private fun TerminalSession.collectEvents(): List<TerminalEvent> {
        val events = CopyOnWriteArrayList<TerminalEvent>()
        collectors += CoroutineScope(Dispatchers.Unconfined).launch { this@collectEvents.events.collect { events += it } }
        return events
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Still waiting for $what. The screens:\n${sessions.joinToString("\n----\n") { it.screen() }}" }
            Thread.sleep(10)
        }
    }

    // Types [text] once the line editor reads keys: the shell reports its directory and marks its prompt before its line editor turns the
    // line discipline off, and what is sent before is echoed by the pty. zsh then had the line twice on its screen, and the output of the
    // command was not selected (once on CI's macOS). PowerShellIntegrationTest waits for the same.
    private fun TerminalSession.typeAtThePrompt(text: String) {
        await("the line editor to read keys") { readingKeys() != false }
        sendText(text)
    }

    private fun reportsItsDirectoryAndItsCommands(shell: String, home: Path = emptyHome()) {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(shell, home, directory)

        // The first prompt reports where the shell started, as the system names it.
        await("the directory of the first prompt") { session.workingDirectory.value == directory.toRealPath().toString() }

        val events = session.collectEvents()
        session.typeAtThePrompt("cd /tmp\r")
        await("the directory to follow the shell") { session.workingDirectory.value == "/tmp" }

        session.typeAtThePrompt("false\r")
        await("the end of the command") { TerminalEvent.CommandFinished(1) in events }
        await("the next prompt") { events.lastOrNull() == TerminalEvent.PromptStarted }
        assertTrue(
            events.indexOf(TerminalEvent.CommandStarted(null)) < events.indexOf(TerminalEvent.CommandFinished(1)),
            "The command starts before it ends: $events",
        )
    }

    @Test
    fun theScriptsAreWrittenAgainWhenTheirDirectoryIsGone() {
        val scripts = scriptsDirectory()
        val home = emptyHome().also { Files.writeString(it.resolve(".zshrc"), "echo user-zshrc\n") }
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        repeat(2) { time ->
            // The second time, the system cleaned the directory: zsh pointed to a directory that is gone reads none of the user's files.
            if (time == 1) scripts.toFile().deleteRecursively()
            val session = start("/bin/zsh", home, directory, scripts = scripts)
            await("the user's .zshrc, start ${time + 1}") { "user-zshrc" in session.screen() }
            await("the directory of the first prompt, start ${time + 1}") { session.workingDirectory.value == directory.toRealPath().toString() }
        }
    }

    @Test
    fun bashWithADebugTrapOfItsOwnStillMarksItsCommands() {
        // atuin, starship and others set a DEBUG trap: it is the one place that bash says a command starts.
        val home = emptyHome().also { Files.writeString(it.resolve(".bash_profile"), "trap 'true' DEBUG\n") }

        reportsItsDirectoryAndItsCommands("/bin/bash", home)
    }

    @Test
    fun aBashLoginShellLogsOutAndReadsItsLogoutFile() {
        val home = emptyHome().also { Files.writeString(it.resolve(".bash_logout"), "echo bye > \"\$HOME/logged-out\"\n") }
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start("/bin/bash", home, directory)
        await("the first prompt") { session.workingDirectory.value == directory.toRealPath().toString() }

        // bash does not take itself for a login shell (KaTTY starts it with --rcfile): `logout` said "not login shell".
        session.typeAtThePrompt("logout\r")

        await("the shell to end") { session.exited.value != null }
        await("the logout file to be read") { Files.exists(home.resolve("logged-out")) }
    }

    @Test
    fun bashReportsFromADirectoryWithSpacesInItsPath() {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start("/bin/bash", emptyHome(), directory, scripts = scriptsDirectory())

        await("the directory of the first prompt") { session.workingDirectory.value == directory.toRealPath().toString() }
    }

    // What a host types for the user only goes on a command line: at the prompt, not while a program runs, nor without the shell's marks.
    private fun saysWhetherItIsAtItsPrompt(shell: String) {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(shell, emptyHome(), directory)
        await("the prompt") { session.atPrompt() }

        session.typeAtThePrompt("sleep 30\r")
        await("the command runs") { session.foregroundProcessName() == "sleep" }
        assertEquals(false, session.atPrompt(), "A program runs")

        val plain = start(shell, emptyHome(), directory, shellIntegration = false)
        await("the shell without its marks prints") { plain.screen().isNotBlank() }
        assertEquals(false, plain.atPrompt(), "Without the marks, nothing says it reads a command")
        session.close()
        plain.close()
    }

    @Test
    fun zshSaysWhetherItIsAtItsPrompt() = saysWhetherItIsAtItsPrompt("/bin/zsh")

    @Test
    fun bashSaysWhetherItIsAtItsPrompt() = saysWhetherItIsAtItsPrompt("/bin/bash")

    // A command that is not the last is read by the id of its mark: its line, its exit code, its output.
    private fun givesACommandAndItsOutputByItsMark(shell: String) {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(shell, emptyHome(), directory)
        await("the first prompt") { session.atPrompt() }
        val events = session.collectEvents()
        session.typeAtThePrompt("printf 'first\\n'; false\r")
        await("the end of the first command") { events.count { it is TerminalEvent.PromptStarted } >= 1 }
        session.typeAtThePrompt("echo second\r")
        await("the end of the second command") { events.count { it is TerminalEvent.PromptStarted } >= 2 }
        await("both marks") { session.frames.value.commandMarks.count { it.finishedAt != null } >= 2 }

        val first = session.frames.value.commandMarks.first()
        val command = session.command(first.id)
        assertEquals("printf 'first\\n'; false", command?.command)
        assertEquals(1, command?.exitCode)
        assertEquals("first", session.commandOutput(first.id))
        assertEquals(null, session.command(Long.MAX_VALUE), "No such mark")
    }

    @Test
    fun zshGivesACommandAndItsOutputByItsMark() = givesACommandAndItsOutputByItsMark("/bin/zsh")

    @Test
    fun bashGivesACommandAndItsOutputByItsMark() = givesACommandAndItsOutputByItsMark("/bin/bash")

    private fun givesTheOutputOfTheLastCommand(shell: String) {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(shell, emptyHome(), directory)
        await("the first prompt") { session.workingDirectory.value != null }
        val events = session.collectEvents()
        assertEquals(null, session.lastCommandOutput(), "No command yet")

        session.typeAtThePrompt("printf 'a\\nb\\n'\r")
        await("the end of the first command") { events.count { it is TerminalEvent.PromptStarted } >= 1 }
        assertEquals("a\nb", session.lastCommandOutput())

        session.typeAtThePrompt("echo second\r")
        await("the end of the second command") { events.count { it is TerminalEvent.PromptStarted } >= 2 }
        assertEquals("second", session.lastCommandOutput(), "The last one, not the first")
    }

    private fun selectsTheOutputOfTheLastCommand(shell: String) {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(shell, emptyHome(), directory)
        await("the first prompt") { session.workingDirectory.value != null }
        val events = session.collectEvents()
        assertEquals(false, session.selectLastCommandOutput(), "No command yet")
        assertEquals(null, session.selectedText())

        session.typeAtThePrompt("printf 'a\\nb\\n'\r")
        await("the end of the command") { events.count { it is TerminalEvent.PromptStarted } >= 1 }

        // The shell goes on drawing its prompt, which unselects what it writes over: the user selects when it is done, so it is tried until it holds.
        await("the output to be selected and shown") {
            session.selectLastCommandOutput() && session.selectedText() == "a\nb" && session.frames.value.selection.any { it != null }
        }
    }

    private fun movesTheCursorOfTheCommandLine(shell: String, typed: String = "echo hello") {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(shell, emptyHome(), directory)
        await("the first prompt") { session.workingDirectory.value != null }
        // The prompt is still being drawn at first, so the frame is where the cursor was: asked where it is, nothing is sent.
        await("the cursor to be where the frame has it") {
            val cursor = session.frames.value.cursor
            cursor.x != null && cursor.x > 0 && !session.moveCursorTo(cursor.x, cursor.y!!)
        }

        session.typeAtThePrompt(typed)
        await("what is typed to be on the screen") { session.frames.value.rows.any { row -> typed in row.cells.joinToString("") { it.text } } }
        // The line editor may draw the line again (it does after a wide character): the cursor is at the end of it, and stays there.
        fun atEnd(): Boolean {
            val shown = session.frames.value
            val cursorRow = shown.cursor.y ?: return false
            val text = shown.rows[cursorRow].cells.joinToString("") { it.text.ifEmpty { " " } }
            return text.indexOf("hello").let { it >= 0 && shown.cursor.x == it + "hello".length }
        }
        await("the cursor to be at the end of the line") { atEnd() }
        Thread.sleep(300)
        await("the cursor to stay there") { atEnd() }
        val frame = session.frames.value
        val row = frame.cursor.y!!
        val line = frame.rows[row].cells.joinToString("") { it.text.ifEmpty { " " } }
        val column = line.indexOf("hello")

        assertTrue(session.moveCursorTo(column, row), "The cursor goes to the h")
        session.typeAtThePrompt("X\r")
        await("what is typed after the click to be in the line") { session.frames.value.rows.any { r -> "Xhello" in r.cells.joinToString("") { it.text } } }
        assertEquals(false, session.moveCursorTo(0, row + 1), "Not on the row of the cursor")
    }

    @Test
    fun zshMovesTheCursorOfTheCommandLineToAClick() = movesTheCursorOfTheCommandLine("/bin/zsh")

    // A wide character is two cells and one press of an arrow. The line is short enough not to wrap after a prompt as long as the host's name.
    @Test
    fun zshMovesTheCursorOverWideCharacters() = movesTheCursorOfTheCommandLine("/bin/zsh", "echo 中 hello")

    @Test
    fun bashMovesTheCursorOfTheCommandLineToAClick() = movesTheCursorOfTheCommandLine("/bin/bash")

    private fun marksTheCommandsWithTheirExitCodes(shell: String) {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(shell, emptyHome(), directory)
        await("the first prompt") { session.workingDirectory.value != null }
        val events = session.collectEvents()

        session.typeAtThePrompt("true\r")
        await("the end of the first command") { events.count { it is TerminalEvent.PromptStarted } >= 1 }
        session.typeAtThePrompt("false\r")
        await("the end of the second command") { events.count { it is TerminalEvent.PromptStarted } >= 2 }

        await("the marks") { session.frames.value.commandMarks.map { it.exitCode } == listOf(0, 1) }
        val marks = session.frames.value.commandMarks
        assertEquals(listOf(TerminalCommandOutcome.SUCCEEDED, TerminalCommandOutcome.FAILED), marks.map { it.outcome })
        assertTrue(marks[0].bottom < marks[1].top, "Two bars, one under the other: ${marks.map { it.top to it.bottom }}")
    }

    private fun TerminalFrame.rowText(row: Int) = rows[row].cells.joinToString("") { it.text.ifEmpty { " " } }.trimEnd()

    // The prompt starts with an empty line, as some themes' do, and the command prints two lines.
    private fun aMarkCoversThePromptAndTheOutputOfTheCommand(shell: String, clear: ((TerminalSession) -> Unit)?) {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(shell, homeWithAPromptThatStartsWithAnEmptyLine(), directory)
        await("the first prompt") { session.workingDirectory.value != null }
        val events = session.collectEvents()
        var ended = 0

        if (clear != null) {
            // The screen is cleared at the first prompt, which the shell draws again at the top (it does not say that it starts: it only
            // says that what is typed starts): the command is run at that prompt.
            session.typeAtThePrompt("printf 'x\\n'\r")
            await("the end of a command") { events.count { it is TerminalEvent.PromptStarted } >= 1 }
            // The frame that shows its output: the one from before the command has a prompt at the top too, which the wait below would take.
            await("the output of the command") { session.frames.value.let { frame -> frame.rows.indices.any { frame.rowText(it) == "x" } } }
            ended = 1
            clear(session)
            try {
                await("the prompt to be drawn again at the top") {
                    session.frames.value.let { frame -> frame.rowText(0) == "" && frame.rowText(1) == "$" && frame.rows.indices.none { frame.rowText(it) == "x" } }
                }
            } catch (e: IllegalStateException) {
                throw IllegalStateException("${e.message}. The screen:\n${session.screen()}", e)
            }
        }
        session.typeAtThePrompt("printf 'a\\nb\\n'\r")
        await("the end of the command") { events.count { it is TerminalEvent.PromptStarted } >= ended + 1 }

        var frame = session.frames.value
        // A frame that has caught up with the end of the command (its output, and the prompt after it), whose mark has ended.
        await("the mark") {
            frame = session.frames.value
            val output = frame.rows.indices.firstOrNull { frame.rowText(it) == "b" }
            output != null && frame.rows.indices.any { it > output && frame.rowText(it) == "$" } && frame.commandMarks.lastOrNull()?.finishedAt != null
        }
        val mark = frame.commandMarks.last()
        val screen = frame.rows.indices.joinToString("\n") { frame.rowText(it) } + "\n" + frame.commandMarks
        val prompt = frame.rows.indices.firstOrNull { frame.rowText(it).contains("printf 'a") } ?: throw AssertionError("The command is not on the screen:\n$screen")
        assertEquals(prompt, mark.top, "On the prompt, not on the empty line before it, nor on the output:\n$screen")
        assertEquals(prompt + 2, mark.bottom, "To the last line of the output")
    }

    // What Ctrl-Z does to an editor: it is stopped, the shell takes the terminal back and says the exit code 128 and the signal (146 on macOS).
    private fun aStoppedCommandIsStoppedAndNotFailed(shell: String) {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(shell, emptyHome(), directory)
        await("the first prompt") { session.workingDirectory.value != null }
        val events = session.collectEvents()

        session.typeAtThePrompt("sh -c 'kill -TSTP \$\$'\r")
        await("the prompt back") { events.count { it is TerminalEvent.PromptStarted } >= 1 }

        await("the mark") { session.frames.value.commandMarks.lastOrNull()?.finishedAt != null }
        val mark = session.frames.value.commandMarks.last()
        assertEquals(suspendedExitCode, mark.exitCode)
        assertEquals(TerminalCommandOutcome.STOPPED, mark.outcome)
    }

    @Test
    fun zshMarksAStoppedCommandAsStopped() = aStoppedCommandIsStoppedAndNotFailed("/bin/zsh")

    @Test
    fun bashMarksAStoppedCommandAsStopped() = aStoppedCommandIsStoppedAndNotFailed("/bin/bash")

    @Test
    fun zshMarksTheCommandFromItsPromptToItsOutput() = aMarkCoversThePromptAndTheOutputOfTheCommand("/bin/zsh", null)

    @Test
    fun bashMarksTheCommandFromItsPromptToItsOutput() = aMarkCoversThePromptAndTheOutputOfTheCommand("/bin/bash", null)

    @Test
    fun zshMarksTheCommandOfAPromptDrawnAgainByCtrlL() =
        aMarkCoversThePromptAndTheOutputOfTheCommand("/bin/zsh") { it.typeAtThePrompt("\u000c") }

    @Test
    fun zshMarksTheCommandOfAPromptDrawnAgainByCommandL() =
        aMarkCoversThePromptAndTheOutputOfTheCommand("/bin/zsh") { it.clearScreen() }

    @Test
    fun bashMarksTheCommandOfAPromptDrawnAgainByCtrlL() =
        aMarkCoversThePromptAndTheOutputOfTheCommand("/bin/bash") { it.typeAtThePrompt("\u000c") }

    @Test
    fun bashMarksTheCommandOfAPromptDrawnAgainByCommandL() =
        aMarkCoversThePromptAndTheOutputOfTheCommand("/bin/bash") { it.clearScreen() }

    @Test
    fun zshMarksTheCommandsWithTheirExitCodes() = marksTheCommandsWithTheirExitCodes("/bin/zsh")

    @Test
    fun bashMarksTheCommandsWithTheirExitCodes() = marksTheCommandsWithTheirExitCodes("/bin/bash")

    // What the user types to have an empty screen: the commands that were on it have no bar any more, and the next one has its own.
    private fun clearForgetsTheCommands(shell: String) {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(shell, emptyHome(), directory)
        fun marks(): List<String> = session.frames.value.commandMarks.map { "${it.command} ${it.top}..${it.bottom}" }
        // The prompt alone, at the top: zsh's is "$" or "%", as the user is.
        fun awaitAnEmptyScreen(after: String) = await("an empty screen after $after") {
            session.atPrompt() && session.frames.value.let { frame -> frame.rowText(0) in listOf("$", "%", "#") && (1 until frame.rows.size).all { frame.rowText(it).isEmpty() } }
        }
        await("the first prompt") { session.atPrompt() }

        session.typeAtThePrompt("echo one; echo two\r")
        await("the mark of the first command") { session.atPrompt() && marks() == listOf("echo one; echo two 0..2") }
        session.typeAtThePrompt("clear\r")
        awaitAnEmptyScreen("clear")
        assertEquals(emptyList(), marks(), "After clear")
        assertEquals("clear" to 0, session.lastCommand()?.let { it.command to it.exitCode })

        session.typeAtThePrompt("echo three\r")
        await("the output of the command after clear") { session.atPrompt() && session.frames.value.rowText(1) == "three" && session.frames.value.rowText(2).isNotEmpty() }
        assertEquals(listOf("echo three 0..1"), marks(), "The only one")
        assertTrue(session.selectCommandOutput(session.frames.value.commandMarks.single().id))
        assertEquals("three", session.selectedText())

        session.typeAtThePrompt("\u000c")
        awaitAnEmptyScreen("Ctrl-L")
        assertEquals(emptyList(), marks(), "After Ctrl-L")

        session.typeAtThePrompt("echo four\r")
        await("the mark of the last command") { session.atPrompt() && marks() == listOf("echo four 0..1") }
        session.clearScreen()
        awaitAnEmptyScreen("⌘L")
        assertEquals(emptyList(), marks(), "After ⌘L")
    }

    @Test
    fun zshForgetsTheCommandsThatClearErased() = clearForgetsTheCommands("/bin/zsh")

    @Test
    fun bashForgetsTheCommandsThatClearErased() = clearForgetsTheCommands("/bin/bash")

    @Test
    fun zshSelectsTheOutputOfTheLastCommand() = selectsTheOutputOfTheLastCommand("/bin/zsh")

    @Test
    fun bashSelectsTheOutputOfTheLastCommand() = selectsTheOutputOfTheLastCommand("/bin/bash")

    @Test
    fun zshGivesTheOutputOfTheLastCommand() = givesTheOutputOfTheLastCommand("/bin/zsh")

    @Test
    fun bashGivesTheOutputOfTheLastCommand() = givesTheOutputOfTheLastCommand("/bin/bash")

    // The shell puts the user's cursor back at the next prompt: a program that ended badly left its own (a bar, or none).
    private fun theCursorIsBackAtThePromptAfterACommandThatChangedIt(shell: String) {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(shell, emptyHome(), directory)
        await("the first prompt") { session.workingDirectory.value != null }
        val events = session.collectEvents()

        session.typeAtThePrompt("printf '\\033[5 q\\033[?25l'\r")
        await("the end of the command") { events.count { it is TerminalEvent.PromptStarted } >= 1 }

        // The cursor of the prompt, which is the default one that the terminal has, a block.
        await("the cursor to be back") {
            val cursor = session.frames.value.cursor
            cursor.visible && cursor.shape == TerminalCursorShape.BLOCK
        }
    }

    @Test
    fun zshGivesTheCursorBackAtThePrompt() = theCursorIsBackAtThePromptAfterACommandThatChangedIt("/bin/zsh")

    @Test
    fun bashGivesTheCursorBackAtThePrompt() = theCursorIsBackAtThePromptAfterACommandThatChangedIt("/bin/bash")

    @Test
    fun zshReportsItsDirectoryAndItsCommands() = reportsItsDirectoryAndItsCommands("/bin/zsh")

    @Test
    fun bashReportsItsDirectoryAndItsCommands() = reportsItsDirectoryAndItsCommands("/bin/bash")

    @Test
    fun theUsersOwnStartupFilesAreStillRead() {
        val home = emptyHome()
        Files.writeString(home.resolve(".zshenv"), "export FROM_ZSHENV=env\n")
        Files.writeString(home.resolve(".zshrc"), "export FROM_ZSHRC=rc\nPS1='mine> '\n")
        Files.writeString(home.resolve(".bash_profile"), "export FROM_PROFILE=profile\nPS1='mine> '\n")
        for (shell in listOf("/bin/zsh", "/bin/bash")) {
            val session = start(shell, home, home)
            await("the prompt of $shell") { session.workingDirectory.value != null }

            session.typeAtThePrompt("echo \"[\$FROM_ZSHENV\$FROM_ZSHRC\$FROM_PROFILE]\"\r")

            val expected = if (shell.endsWith("zsh")) "[envrc]" else "[profile]"
            await("the user's files to be read by $shell") {
                val frame = session.frames.value
                frame.rows.indices.any { row -> frame.rows[row].cells.joinToString("") { it.text }.trim() == expected }
            }
        }
    }

    @Test
    fun nothingIsReportedWithoutTheIntegration() {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start("/bin/zsh", emptyHome(), directory, shellIntegration = false)
        val events = session.collectEvents()

        session.typeAtThePrompt("echo marker-\$((1+1))\r")

        await("the output of the command") {
            val frame = session.frames.value
            frame.rows.any { row -> row.cells.joinToString("") { it.text }.trim() == "marker-2" }
        }
        assertEquals(emptyList(), events.toList())
        assertEquals(null, session.workingDirectory.value)
    }

    @Test
    fun otherShellsAndCommandsAreLeftAsTheyAre() {
        val environment = mutableMapOf<String, String>()
        assertEquals(listOf("/bin/sh", "-l"), ShellIntegration.apply(listOf("/bin/sh", "-l"), environment).argv)
        assertEquals(listOf("/bin/zsh", "-c", "ls"), ShellIntegration.apply(listOf("/bin/zsh", "-c", "ls"), environment).argv)
        assertEquals(listOf("/bin/bash", "script.sh"), ShellIntegration.apply(listOf("/bin/bash", "script.sh"), environment).argv)
        assertEquals(emptyMap(), environment)
    }

    @Test
    fun fishIsStartedWithTheDirectoryOfTheIntegrationInFrontOfTheDataDirectories() {
        val environment = mutableMapOf("XDG_DATA_DIRS" to "/opt/share:/usr/share")

        val command = ShellIntegration.apply(listOf("/opt/homebrew/bin/fish", "-l"), environment).argv

        // The command is the same: fish reads the directory by itself.
        assertEquals(listOf("/opt/homebrew/bin/fish", "-l"), command)
        val root = environment.getValue("KATTY_SHELL_INTEGRATION_XDG_DIR")
        assertEquals("$root:/opt/share:/usr/share", environment["XDG_DATA_DIRS"])
        val script = Path.of(root, "fish", "vendor_conf.d", "katty-shell-integration.fish")
        assertTrue(Files.isRegularFile(script), "fish reads the files of vendor_conf.d of the directories in XDG_DATA_DIRS")
        val text = Files.readString(script)
        for (mark in listOf("133;A", "133;C", "133;D", "]7;file://")) assertTrue(mark in text, "The script says $mark")
    }

    @Test
    fun fishGetsTheDefaultDataDirectoriesBehindOursWhenThereAreNone() {
        val environment = mutableMapOf<String, String>()

        ShellIntegration.apply(listOf("fish", "-l"), environment)

        assertEquals("${environment.getValue("KATTY_SHELL_INTEGRATION_XDG_DIR")}:/usr/local/share:/usr/share", environment["XDG_DATA_DIRS"])
        // The script takes the variable away, rather than leave the defaults that were made up for it.
        assertEquals("1", environment["KATTY_SHELL_INTEGRATION_XDG_UNSET"])
    }

    @Test
    fun fishThatHadDataDirectoriesIsNotToldToEraseThem() {
        // Inherited from a KaTTY that was started in a KaTTY: it is not this shell's.
        val environment = mutableMapOf("XDG_DATA_DIRS" to "/opt/share", "KATTY_SHELL_INTEGRATION_XDG_UNSET" to "1")

        ShellIntegration.apply(listOf("fish", "-l"), environment)

        assertEquals(null, environment["KATTY_SHELL_INTEGRATION_XDG_UNSET"])
    }

    @Test
    fun fishThatHadNoDataDirectoriesHasNoneForItsPrograms() {
        val fish = fish()
        org.junit.Assume.assumeTrue("fish is not installed", fish != null)
        org.junit.Assume.assumeTrue("XDG_DATA_DIRS is set for the tests", System.getenv("XDG_DATA_DIRS").isNullOrEmpty())
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(fish!!, emptyHome(), directory)
        await("the first prompt") { session.workingDirectory.value != null }

        session.typeAtThePrompt("echo \"dirs=[\$XDG_DATA_DIRS]\"\r")

        // What a fish that KaTTY did not start has: none, unless the system's own files give it some (the snapd of Ubuntu does, in a
        // vendor_conf.d of its own).
        val plain = ProcessBuilder(fish, "-c", "echo \"dirs=[\$XDG_DATA_DIRS]\"").apply {
            environment().remove("XDG_DATA_DIRS")
        }.start().inputStream.bufferedReader().readText().trim()
        await("the output") { session.screen().lines().any { it.startsWith("dirs=[") } }
        assertEquals(plain, session.screen().lines().first { it.startsWith("dirs=[") }.trim(), session.screen())
    }

    @Test
    fun fishThatIsNotStartedToBeTypedInIsLeftAsItIs() {
        val environment = mutableMapOf<String, String>()

        assertEquals(listOf("fish", "-c", "echo"), ShellIntegration.apply(listOf("fish", "-c", "echo"), environment).argv)
        assertEquals(emptyMap(), environment)
    }

    // fish is not on every machine: the tests that run it are skipped where it is not.
    private fun fish(): String? = listOf("/opt/homebrew/bin/fish", "/usr/local/bin/fish", "/usr/bin/fish", "/bin/fish").firstOrNull { java.io.File(it).canExecute() }

    @Test
    fun fishReportsItsDirectoryAndItsCommands() {
        val fish = fish()
        org.junit.Assume.assumeTrue("fish is not installed", fish != null)
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(fish!!, emptyHome(), directory)

        await("the directory of the first prompt") { session.workingDirectory.value == directory.toRealPath().toString() }

        val events = session.collectEvents()
        session.typeAtThePrompt("cd /tmp\r")
        await("the directory to follow the shell") { session.workingDirectory.value == "/tmp" }

        session.typeAtThePrompt("false\r")
        await("the end of the command") { TerminalEvent.CommandFinished(1) in events }
        await("the next prompt") { events.lastOrNull() == TerminalEvent.PromptStarted }
        assertTrue(
            events.indexOf(TerminalEvent.CommandStarted(null)) < events.indexOf(TerminalEvent.CommandFinished(1)),
            "The command starts before it ends: $events",
        )
    }

    @Test
    fun fishDoesNotLeaveTheDirectoryOfTheIntegrationInWhatItsProgramsSee() {
        val fish = fish()
        org.junit.Assume.assumeTrue("fish is not installed", fish != null)
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start(fish!!, emptyHome(), directory)
        await("the first prompt") { session.workingDirectory.value != null }

        session.typeAtThePrompt("echo \"[\$KATTY_SHELL_INTEGRATION_XDG_DIR][\$XDG_DATA_DIRS]\"\r")

        await("the output") {
            session.frames.value.rows.any { row -> row.cells.joinToString("") { it.text }.trim().startsWith("[][") }
        }
        val line = session.frames.value.rows.map { r -> r.cells.joinToString("") { it.text }.trim() }.first { it.startsWith("[][") }
        assertTrue("katty-shell-integration" !in line && "katty" !in line.substringAfter("]["), line)
    }

    @Test
    fun clearingTheScreenAtThePromptDrawsThePromptAndWhatWasTypedAgainAtTheTop() {
        val directory = Files.createTempDirectory("katty-start").also { it.toFile().deleteOnExit() }
        val session = start("/bin/zsh", emptyHome(), directory)
        await("the first prompt") { session.workingDirectory.value != null }
        val events = session.collectEvents()
        session.typeAtThePrompt("printf 'one\\ntwo\\n'\r")
        await("the output and the next prompt") { events.count { it is TerminalEvent.PromptStarted } >= 1 && screen(session).any { it == "two" } }
        // Typed and not run: it is on the line when the screen is cleared, and stays there.
        session.typeAtThePrompt("echo partial")
        await("the text typed") { screen(session).any { it.endsWith("echo partial") } }

        session.clearScreen()

        await("the prompt at the top, with what was typed, and nothing else") {
            val rows = screen(session)
            rows[0].endsWith("echo partial") && rows.drop(1).all { it.isEmpty() }
        }
        assertEquals(null, session.frames.value.scrollbar, "The history is gone too")
    }

    private fun screen(session: TerminalSession): List<String> =
        session.frames.value.rows.map { row -> row.cells.joinToString("") { it.text.ifEmpty { " " } }.trimEnd() }

    private companion object {
        const val TIMEOUT_MS = 15_000L
    }
}
