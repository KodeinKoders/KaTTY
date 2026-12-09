package app.katty.terminal.platform.linux

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

// What /proc says of a process, read from lines made by hand: on any system.
class ProcfsTest {
    @Test
    fun readsTheParentTheGroupAndTheSessionOfAStatLine() {
        val stat = parseProcStat("4242 (vim) S 4100 4242 4100 34816 4242 4194304 1 0 0 0")!!

        assertEquals("vim", stat.name)
        assertEquals(4100, stat.parent)
        assertEquals(4242, stat.group)
        assertEquals(4100, stat.session)
    }

    @Test
    fun aNameWithSpacesAndParenthesesEndsAtTheLastParenthesis() {
        // A program names itself as it likes: `comm` is not escaped.
        val stat = parseProcStat("77 (a (b) c) R 1 77 77 0 -1 0")!!

        assertEquals("a (b) c", stat.name)
        assertEquals(1, stat.parent)
        assertEquals(77, stat.group)
    }

    @Test
    fun aLineThatIsNotAStatLineIsNothing() {
        assertNull(parseProcStat(""))
        assertNull(parseProcStat("12 (cut) S 1"))
    }

    @Test
    fun theArgumentsOfACommandLineAreSeparatedByNulls() {
        assertEquals(listOf("vim", "my file.txt"), parseCommandLine("vim\u0000my file.txt\u0000"))
        // A program that rewrote its arguments may leave nulls after them.
        assertEquals(listOf("pi"), parseCommandLine("pi\u0000\u0000\u0000"))
        assertEquals(emptyList(), parseCommandLine(""))
    }
}
