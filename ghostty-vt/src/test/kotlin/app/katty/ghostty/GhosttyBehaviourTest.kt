package app.katty.ghostty

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What libghostty-vt decides and the user of a terminal sees, where a version of it may decide something else: an update that changes one of them
 * changes what is expected here, so that it is read before it is released.
 */
class GhosttyBehaviourTest {
    private val terminal = GhosttyTerminal(cols = 20, rows = 4)
    private val esc = "\u001b"
    private val prompt = "$esc]133;A\u0007$ $esc]133;B\u0007"
    private val output = "$esc]133;C\u0007"

    @AfterTest
    fun close() = terminal.close()

    private fun screen() = terminal.readRows(0, terminal.totalRows - 1, unwrap = false).trimEnd().lines()

    // Three clicks in the same cell, of 10 by 20 pixels.
    private fun tripleClick(column: Int, row: Int): String? = GhosttySelectionGesture(terminal).use { gesture ->
        repeat(3) { click ->
            gesture.press(
                column, row, column * 10 + 2.0, row * 20 + 8.0,
                timeNs = click * 100_000_000L, repeatDistancePx = 5.0, repeatIntervalNs = 500_000_000,
            )
            gesture.release(column, row)
        }
        terminal.selectedText()
    }

    @Test
    fun aTripleClickOnAnIndentedLine() {
        terminal.vtWrite("    let x = 1;")

        assertEquals("let x = 1;", tripleClick(6, 0))
    }

    @Test
    fun aTripleClickOnABlankLine() {
        terminal.vtWrite("one\r\n\r\ntwo")

        assertEquals(null, tripleClick(3, 1))
    }

    // What `clear` sends on macOS, while it runs: whether the screen that it erases goes to the history.
    @Test
    fun aCommandThatClearsTheScreen() {
        terminal.vtWrite("one\r\ntwo\r\n${prompt}clear\r\n$output$esc[3J$esc[H$esc[2J")

        assertEquals(7, terminal.totalRows)
    }

    // What Ctrl-L sends at a prompt.
    @Test
    fun aPromptThatClearsTheScreen() {
        terminal.vtWrite("one\r\ntwo\r\n$prompt$esc[H$esc[2J")

        assertEquals(7, terminal.totalRows)
    }

    @Test
    fun theLinksOfTheHtml() {
        fun link(address: String): String? {
            terminal.vtWrite("${esc}c$esc]8;;$address$esc\\link$esc]8;;$esc\\")
            return Regex("href=\"([^\"]*)\"").find(terminal.formatAll(GhosttyTextFormat.HTML))?.groupValues?.get(1)
        }

        assertEquals("https://example.com/a", link("https://example.com/a"))
        assertEquals("mailto:a@example.com", link("mailto:a@example.com"))
        assertEquals("ftp://example.com", link("ftp://example.com"))
        assertEquals("vscode://file/a", link("vscode://file/a"))
        assertEquals("https://example.com/&#195;&#169;", link("https://example.com/\u00e9"))
    }

    // The options are read from the terminal again before each event, as a session does.
    @Test
    fun aMotionInTheSameCell() = GhosttyMouseEncoder().use { encoder ->
        terminal.vtWrite("$esc[?1003h$esc[?1006h")
        encoder.setSize(cols = 20, rows = 4, cellWidthPx = 10, cellHeightPx = 20)
        fun move(x: Float): String {
            encoder.setOptionsFrom(terminal)
            return encoder.encode(GhosttyMouseEvent(GhosttyMouseAction.MOTION, null, GhosttyMods.NONE, x, 45f), false).toString(Charsets.ISO_8859_1)
        }

        assertEquals("$esc[<35;4;3M", move(32f))
        assertEquals("$esc[<35;4;3M", move(37f))
        assertEquals("$esc[<35;5;3M", move(45f))
    }

    // An output that ends at the edge of the screen, with no new line, and the prompt that follows it, once there is room for both on a row.
    @Test
    fun aPromptBelowAnOutputThatFillsItsRow() {
        terminal.vtWrite("${output}0123456789abcdefghijKLM\r$esc[K${prompt}ls")
        terminal.resize(40, 4, 10, 20)

        assertEquals(listOf("0123456789abcdefghij$ ls"), screen())
    }

    // A command that is wider than the screen, inside a region that scrolls, as vim and less scroll it.
    @Test
    fun aLongLineThatScrollsInARegion() {
        terminal.vtWrite("\r\n0123456789abcdefghijKLM$esc[2;4r$esc[2;1H$esc[1L$esc[r")
        terminal.resize(40, 4, 10, 20)

        assertEquals(listOf("", "", "0123456789abcdefghij", "KLM"), screen())
    }
}
