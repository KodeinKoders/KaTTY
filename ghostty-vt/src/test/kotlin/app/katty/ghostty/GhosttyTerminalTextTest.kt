package app.katty.ghostty

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GhosttyTerminalTextTest {
    private val terminal = GhosttyTerminal(cols = 20, rows = 5, scrollbackMaxBytes = 50_000_000)
    private val esc = "\u001b"
    private val bel = "\u0007"

    @AfterTest
    fun close() {
        terminal.close()
    }

    private fun lines(count: Int) = repeat(count) { terminal.vtWrite("line $it\r\n") }

    @Test
    fun readsTheRowsOfTheHistoryWithoutMovingTheViewport() {
        lines(30)
        // 30 lines, and the row of the cursor: 31 rows, of which 5 are the screen.
        assertEquals(31, terminal.totalRows)
        val offset = terminal.scrollbar.offset

        assertEquals("line 0\nline 1", terminal.readRows(0, 1))
        assertEquals("line 10", terminal.readRows(10, 10))
        assertEquals(offset, terminal.scrollbar.offset, "The viewport stayed where it was")
    }

    @Test
    fun readsAcrossTheEdgeBetweenTheHistoryAndTheScreen() {
        lines(30)

        assertEquals("line 24\nline 25\nline 26\nline 27", terminal.readRows(24, 27))
        assertEquals("line 29", terminal.readRows(29, 29))
    }

    @Test
    fun readsTheWholeHistoryAndTheScreen() {
        lines(30)

        assertEquals((0 until 30).joinToString("\n") { "line $it" }, terminal.readRows(0, 29))
        assertEquals((0 until 30).joinToString("\n") { "line $it" }, terminal.allText())
    }

    @Test
    fun anEmptyTerminalHasNoText() {
        assertEquals("", terminal.allText())
        assertEquals("", terminal.readRows(0, 0))
    }

    @Test
    fun aSoftWrappedLineIsJoinedOrNot() {
        // 30 characters in 20 columns: two rows, one line.
        terminal.vtWrite("abcdefghijklmnopqrstuvwxyz0123\r\nnext\r\n")

        assertEquals("abcdefghijklmnopqrstuvwxyz0123\nnext", terminal.readRows(0, 2, unwrap = true))
        assertEquals("abcdefghijklmnopqrst\nuvwxyz0123\nnext", terminal.readRows(0, 2, unwrap = false))
    }

    @Test
    fun theBlanksThatEndALineAreDropped() {
        terminal.vtWrite("ab   \r\n  cd  \r\n")

        assertEquals("ab\n  cd", terminal.readRows(0, 1))
    }

    @Test
    fun wideCharactersAndEmojiAreReadWhole() {
        terminal.vtWrite("日本語 x\r\n😀 ok\r\né f\r\n")

        assertEquals("日本語 x\n😀 ok\né f", terminal.readRows(0, 2))
    }

    @Test
    fun rowsThatAreNotThereAreRefused() {
        lines(3)
        val total = terminal.totalRows

        assertFailsWith<IllegalArgumentException> { terminal.readRows(0, total) }
        assertFailsWith<IllegalArgumentException> { terminal.readRows(-1, 1) }
        assertFailsWith<IllegalArgumentException> { terminal.readRows(2, 1) }
    }

    @Test
    fun theRowsOfTheScreenOfTheAlternateScreenAreReadToo() {
        lines(10)
        terminal.vtWrite("$esc[?1049h${esc}[Halt screen")

        // The alternate screen has no history: its rows are all there is.
        assertEquals(5, terminal.totalRows)
        assertEquals("alt screen", terminal.readRows(0, 0))
    }

    @Test
    fun aTrackedRefFollowsItsRowAsTheTerminalScrolls() {
        lines(3)
        terminal.trackCursor().use { ref ->
            assertTrue(ref.hasValue)

            lines(30)

            assertTrue(ref.hasValue, "Its row scrolled into the history, and is still there")
        }
    }

    @Test
    fun aTrackedRefIsGoneOnceItsRowIsPrunedFromTheHistory() {
        GhosttyTerminal(cols = 20, rows = 5, scrollbackMaxBytes = 1_000_000).use { small ->
            small.trackCursor().use { ref ->
                repeat(200_000) { small.vtWrite("line $it\r\n") }

                assertFalse(ref.hasValue)
            }
        }
    }

    @Test
    fun aTrackedRefSaysWhereItIsInTheRowsOfTheScreenAndFollowsScrolling() {
        // The terminal has 5 rows: the cursor is on the third.
        terminal.vtWrite("a\r\nb\r\nxy")
        terminal.trackCursor().use { ref ->
            assertEquals(GhosttyScreenPoint(2, 2), terminal.screenPoint(ref))

            terminal.vtWrite("\r\nd\r\ne\r\nf\r\n")
            // Two rows went into the history: the row is the same one of the text, and counts from the top of the history.
            val point = terminal.screenPoint(ref)!!
            assertEquals(2L, point.y)
            assertEquals(2L, terminal.scrollbar.offset, "The viewport follows the cursor")
            assertEquals(0L, point.y - terminal.scrollbar.offset, "It is on the first row of the viewport")

            lines(30)
            assertEquals(2L, terminal.screenPoint(ref)!!.y)
            assertTrue(terminal.screenPoint(ref)!!.y < terminal.scrollbar.offset, "It is above the viewport")
        }
    }

    @Test
    fun readsARowFromAColumn() {
        terminal.vtWrite("$ ls -la\r\nnext")

        assertEquals("ls -la", terminal.readRows(0, 0, firstColumn = 2))
        assertEquals("$ ls -la", terminal.readRows(0, 0))
        assertFailsWith<IllegalArgumentException> { terminal.readRows(0, 0, firstColumn = 20) }
    }

    @Test
    fun aTrackedRefHasNoScreenPointOncePruned() {
        GhosttyTerminal(cols = 20, rows = 5, scrollbackMaxBytes = 1_000_000).use { small ->
            small.trackCursor().use { ref ->
                repeat(200_000) { small.vtWrite("line $it\r\n") }

                assertNull(small.screenPoint(ref))
            }
        }
    }

    // A shell: the prompt, the command that was typed, the start of its output, the output, its end and the next prompt.
    private fun command(typed: String, output: String): GhosttyTrackedRef {
        terminal.vtWrite("$esc]133;A$bel$ $esc]133;B$bel$typed\r\n$esc]133;C$bel")
        val ref = terminal.trackCursor()
        terminal.vtWrite(output + "$esc]133;D;0$bel")
        return ref
    }

    @Test
    fun givesTheOutputOfACommandThatTheShellMarked() {
        command("first", "one\r\ntwo\r\n").use { first ->
            command("second", "three\r\n").use { second ->
                terminal.vtWrite("$esc]133;A$bel$ ")

                assertEquals("three", terminal.commandOutput(second))
                assertEquals("one\ntwo", terminal.commandOutput(first), "The one before is still there")
            }
        }
    }

    // Where a cell is a prompt's: at the start of the prompt, where what is typed starts, and at the start of the output.
    private fun promptCells(vararg refs: GhosttyTrackedRef) = refs.map(terminal::isPromptCell)

    @Test
    fun theCellsOfAPromptAreThePromptsUntilTheyAreErasedOrWrittenOver() {
        terminal.vtWrite("$esc]133;A$bel")
        val prompt = terminal.trackCursor()
        terminal.vtWrite("$ $esc]133;B$bel")
        val input = terminal.trackCursor()
        assertEquals(listOf(true, false), promptCells(prompt, input), "Nothing is typed yet")
        terminal.vtWrite("ls\r\n$esc]133;C$bel")
        val output = terminal.trackCursor()
        terminal.vtWrite("one\r\n")
        assertEquals(listOf(true, true, false), promptCells(prompt, input, output))

        terminal.vtWrite("$esc[1;1HX")
        assertEquals(listOf(false, true, false), promptCells(prompt, input, output), "A program wrote over the first cell")

        // While a command runs, it erases the rows where they are: the references still have a value.
        terminal.vtWrite("$esc[H$esc[2J")
        assertTrue(input.hasValue)
        assertEquals(listOf(false, false, false), promptCells(prompt, input, output))

        listOf(prompt, input, output).forEach { it.close() }
        assertFalse(terminal.isPromptCell(input), "It is gone")
    }

    @Test
    fun theEmptyRowOfAPromptIsThePromptsUntilTheScreenIsErased() {
        terminal.vtWrite("$esc]133;A$bel")
        terminal.trackCursor().use { ref ->
            terminal.vtWrite("\r\n$ ls\r\n$esc]133;C${bel}one\r\n")
            assertFalse(terminal.isPromptCell(ref), "It is blank")
            assertTrue(terminal.isPromptRow(ref))
            terminal.trackCursor().use { output -> assertFalse(terminal.isPromptRow(output)) }

            terminal.vtWrite("$esc[H$esc[2J")

            assertTrue(ref.hasValue)
            assertFalse(terminal.isPromptRow(ref))
        }
    }

    @Test
    fun theCharactersFromACellGoAsFarAsTheEndOfItsRow() {
        terminal.vtWrite("ab c\r\n日e\u0301")
        val refs = listOf(terminal.trackCell(1, 0), terminal.trackCell(0, 1), terminal.trackCell(terminal.cols - 2, 0))

        // A blank cell is empty, a space that was written is not, and the second cell of a wide character is null.
        assertEquals(listOf("b", " ", "c", ""), terminal.cellsFrom(refs[0], 4))
        assertEquals(listOf("日", null, "e\u0301"), terminal.cellsFrom(refs[1], 3))
        assertEquals(listOf<String?>("", ""), terminal.cellsFrom(refs[2], 16))

        refs.forEach { it.close() }
        assertEquals(emptyList(), terminal.cellsFrom(refs[0], 4), "It is gone")
    }

    @Test
    fun theOutputOfACommandSurvivesTheScrollingOfItsRows() {
        command("seq", "a\r\nb\r\nc\r\n").use { ref ->
            // Commands that follow, until the first scrolled into the history.
            repeat(30) { command("c$it", "o$it\r\n").close() }

            assertEquals("a\nb\nc", terminal.commandOutput(ref))
        }
    }

    @Test
    fun aPlaceThatIsNotInTheOutputOfACommandIsNotOutput() {
        terminal.vtWrite("no marks at all\r\n")
        terminal.trackCursor().use { ref ->
            assertNull(terminal.commandOutput(ref))
        }
    }

    @Test
    fun aCommandWithNoOutputGivesNoText() {
        command("true", "").use { ref ->
            terminal.vtWrite("$esc]133;A$bel$ ")

            val output = terminal.commandOutput(ref)
            assertTrue(output == null || output.isEmpty(), "Nothing, not the prompt: $output")
        }
    }

    @Test
    fun aRefThatIsGoneGivesNoOutput() {
        GhosttyTerminal(cols = 20, rows = 5, scrollbackMaxBytes = 1_000_000).use { small ->
            small.vtWrite("$esc]133;A$bel$ $esc]133;B${bel}x\r\n$esc]133;C$bel")
            small.trackCursor().use { ref ->
                repeat(200_000) { small.vtWrite("line $it\r\n") }

                assertNull(small.commandOutput(ref))
            }
        }
    }

    @Test
    fun theTextOfTheSelectionIsStillTheSelectionsOwn() {
        terminal.vtWrite("hello world\r\n")
        assertNull(terminal.selectedText(), "Nothing is selected")
        assertNotNull(terminal.readRows(0, 0))
    }
}
