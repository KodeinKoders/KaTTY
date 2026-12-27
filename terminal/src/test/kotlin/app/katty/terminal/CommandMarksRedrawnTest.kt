package app.katty.terminal

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the marks become when what is on the screen is drawn again by something that marks nothing: a prompt that is made short when its line is
 * accepted (the "transient prompt" of the zsh themes), a screen that is erased between the end of a command and the prompt, and a console that
 * writes its whole screen again.
 *
 * None of these sends a mark for what it draws: `CommandMarks` goes by the row above the output, by the text of the row, and by where the screen starts
 * when it was erased.
 */
class CommandMarksRedrawnTest {
    private val sessions = mutableListOf<TerminalSession>()

    @AfterTest
    fun closeSessions() = sessions.forEach { it.close() }

    private fun TerminalFrame.text(): String = rows.joinToString("\n") { row -> row.cells.joinToString("") { it.text.ifEmpty { " " } }.trimEnd() }

    private fun TerminalFrame.marks(): List<String> = commandMarks.map { "${it.top}..${it.bottom}" }

    private fun TerminalSession.awaitFrame(condition: (TerminalFrame) -> Boolean): TerminalFrame = runBlocking {
        try {
            withTimeout(TIMEOUT_MS) { frames.first(condition) }
        } catch (e: TimeoutCancellationException) {
            throw AssertionError("No frame matched in ${TIMEOUT_MS}ms. The last one:\n${frames.value.text()}\n${frames.value.marks()}", e)
        }
    }

    private fun shell(output: String): TerminalSession = TerminalSession.start(40, 12, command = sh("printf '$output'; sleep 30")).also { sessions += it }

    private val a = """\033]133;A\007"""
    private val b = """\033]133;B\007"""
    private val c = """\033]133;C\007"""
    private val d = """\033]133;D;0\007"""
    private val clearOnMacOs = """\033[3J\033[H\033[2J"""

    // The prompt has two rows until its line is accepted, then it is erased and drawn again on one, with no mark of its end.
    private fun transient(typed: String, output: String) = """$a~/dir\r\n> $b$typed\r\033[1A\033[J> $typed\r\n$c$output$d"""

    private fun command(typed: String, output: String) = """$a$ $b$typed\r\n$c$output$d"""

    @Test
    fun aCommandThatPrintsNothingKeepsItsMarkUnderATransientPrompt() {
        val session = shell(transient("cd", "") + transient("ls", """one\r\n""") + transient("true", "") + """$a~/dir\r\n> ${b}ready""")

        assertEquals(listOf("0..0", "1..2", "3..3"), session.awaitFrame { "ready" in it.text() }.marks())
        // The host asks for it when a command ends, to say so when the user was looking elsewhere.
        assertEquals(0, session.lastCommand()?.exitCode)
    }

    @Test
    fun clearForgetsTheCommandsUnderATransientPrompt() {
        val session = shell(transient("ls", """one\r\n""") + transient("date", """monday\r\n""") + transient("clear", clearOnMacOs) + """$a~/dir\r\n> ${b}ready""")

        assertEquals(emptyList(), session.awaitFrame { "ready" in it.text() }.marks())
    }

    @Test
    fun zshKeepsAndForgetsTheCommandsUnderATransientPrompt() {
        val home = Files.createTempDirectory("katty-home").also { it.toFile().deleteOnExit() }
        // What the users of a transient prompt have in their .zshrc, in one form or another.
        Files.writeString(
            home.resolve(".zshrc"),
            """
            PROMPT=${'$'}'dir\n> '
            zle-line-init() {
                zle .recursive-edit
                local -i ret=${'$'}?
                local saved=${'$'}PROMPT
                PROMPT='> '
                zle .reset-prompt
                PROMPT=${'$'}saved
                if (( ret )); then zle .send-break; else zle .accept-line; fi
            }
            zle -N zle-line-init
            """.trimIndent(),
        )
        val session = TerminalSession.start(40, 12, command = listOf("/bin/zsh", "-l"), environment = mapOf("HOME" to home.toString()), directory = home.toString()).also { sessions += it }
        // The last rows that have something are the prompt's, whole: the shell is waiting.
        fun TerminalFrame.rowsAbovePrompt(): List<String>? = text().trimEnd().lines().takeIf { it.takeLast(2) == listOf("dir", ">") }?.dropLast(2)
        fun type(line: String, above: List<String>) = session.run {
            sendText("$line\r")
            awaitFrame { it.rowsAbovePrompt() == above }
        }
        session.awaitFrame { it.rowsAbovePrompt() == emptyList<String>() }

        assertEquals(listOf("0..0"), type("true", listOf("> true")).marks())
        assertEquals(listOf("0..0", "1..2"), type("echo one", listOf("> true", "> echo one", "one")).marks())
        assertEquals(emptyList(), type("clear", emptyList()).marks())
        assertEquals(listOf("0..1"), type("echo two", listOf("> echo two", "two")).marks())
    }

    @Test
    fun aScreenErasedAfterTheCommandEndedCutsTheCommandThatStartsInTheHistory() {
        // A hook of the prompt that clears the screen, or a console that sends what `cls` did after the mark of its end.
        val lines = (1..20).joinToString("") { """$it\r\n""" }
        val session = shell(command("seq", lines) + command("cls", "") + """\033[H\033[2J""" + command("id", """me\r\n""") + """$a$ ${b}ready""")

        assertEquals(listOf("0..1"), session.awaitFrame { "ready" in it.text() }.marks())
    }

    @Test
    fun aScreenWrittenAgainAsItWasWhileACommandRunsForgetsNoCommand() {
        val screen = """\033[H$ ls\033[K\r\none\033[K\r\n$ ping\033[K\r\nreply\033[K\r\n"""
        val session = shell(command("ls", """one\r\n""") + """$a$ ${b}ping\r\n${c}reply\r\n$screen$d$a$ ${b}ready""")

        assertEquals(listOf("0..1", "2..3"), session.awaitFrame { "ready" in it.text() }.marks())
    }

    @Test
    fun aScreenWrittenAgainWithSpacesForItsBlanksForgetsNoCommand() {
        // A console ends its rows with spaces, or with EL, as it likes.
        val screen = """\033[H""" + listOf("$ ls", "one", "$ ping", "reply").joinToString("") { it.padEnd(39) + """\r\n""" }
        val session = shell(command("ls", """one\r\n""") + """$a$ ${b}ping\r\n${c}reply\r\n$screen$d$a$ ${b}ready""")

        assertEquals(listOf("0..1", "2..3"), session.awaitFrame { "ready" in it.text() }.marks())
    }

    @Test
    fun clearForgetsTheCommandsOfAShellThatMarksNoPrompt() {
        // Only where the output starts and where it ends.
        fun unmarked(typed: String, output: String) = """$ $typed\r\n$c$output$d"""
        val session = shell(unmarked("ls", """one\r\n""") + unmarked("clear", clearOnMacOs) + "$ ready")

        assertEquals(emptyList(), session.awaitFrame { "ready" in it.text() }.marks())
    }

    @Test
    fun twoScriptsThatMarkTheSameCommandLoseNotItsLine() {
        val session = shell("""$a$a$ ${b}ls\r\n$c${c}one\r\n$d$d$a$a$ ${b}ready""")
        assertEquals(listOf("ls", null), session.awaitFrame { "ready" in it.text() }.commandMarks.map { it.command })
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
