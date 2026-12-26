package app.katty.terminal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinkFinderTest {
    // A row of [cols] cells with [text] at its start; [marked] is the range of cells that a program marked as a link.
    private fun row(text: String, cols: Int = 10, wrapped: Boolean = false, marked: IntRange = IntRange.EMPTY) = TerminalRow(
        TerminalRowId(0, 0),
        List(cols) { c ->
            TerminalCell(text.getOrNull(c)?.toString().orEmpty(), null, null, TerminalStyle.NONE, TerminalCellWidth.NARROW, hyperlink = c in marked)
        },
        wrapped,
    )

    @Test
    fun aWrittenLinkThatWrapsIsFoundWholeFromEitherRow() {
        val rows = listOf(row("see http:/", wrapped = true), row("/a.b/c end"))
        val link = TerminalLink("http://a.b/c", listOf(TerminalLinkSegment(0, 4..9), TerminalLinkSegment(1, 0..5)))

        assertEquals(listOf(link), writtenLinks(rows, 5, 0))
        assertEquals(listOf(link), writtenLinks(rows, 2, 1))
        // The word after it is not part of it: it is a word of its own, which the session looks for on the disk.
        assertEquals(listOf(TerminalLink("end", 1, 7..9).copy(file = TerminalFilePosition("end"))), writtenLinks(rows, 8, 1))
    }

    @Test
    fun aPathThatWrapsIsFoundWholeWithItsLine() {
        val rows = listOf(row("at src/Foo", wrapped = true), row(".kt:12 x"))
        val link = TerminalLink("src/Foo.kt:12", listOf(TerminalLinkSegment(0, 3..9), TerminalLinkSegment(1, 0..5)), TerminalFilePosition("src/Foo.kt", 12))

        // The word before it, after one space, may be the start of a path that has one, which the disk decides.
        assertEquals(listOf("at src/Foo.kt:12", "src/Foo.kt:12"), writtenLinks(rows, 4, 0).map { it.url })
        assertEquals(link, writtenLinks(rows, 4, 0).last())
        assertEquals(link, writtenLinks(rows, 5, 1).last())
        assertEquals(listOf(TerminalFilePosition("x")), writtenLinks(rows, 7, 1).map { it.file }, "The word after it is a word of its own, since a line ends a path")
        assertEquals(emptyList(), writtenLinks(rows, 6, 1), "Nor is the space between them")
    }

    @Test
    fun aPathThatHasSpacesAndWrapsIsFoundWholeFromAnyOfItsWords() {
        val rows = listOf(row("e: My Proj", wrapped = true), row("ect/A.kt:3"))
        val whole = TerminalLink(
            "My Project/A.kt:3", listOf(TerminalLinkSegment(0, 3..9), TerminalLinkSegment(1, 0..9)), TerminalFilePosition("My Project/A.kt", 3),
        )

        assertEquals(listOf(whole, TerminalLink("My", 0, 3..4).copy(file = TerminalFilePosition("My"))), writtenLinks(rows, 3, 0))
        assertEquals(whole, writtenLinks(rows, 2, 1).first())
        assertEquals(listOf(whole), writtenLinks(rows, 5, 0), "The space is part of it")
    }

    @Test
    fun anAddressIsNotAPath() {
        assertEquals(listOf(null), writtenLinks(listOf(row("http://a.b")), 3, 0).map { it.file })
    }

    @Test
    fun aWrittenLinkDoesNotGoOnOntoARowThatIsNotItsLine() {
        val rows = listOf(row("http://a.b"), row("/c"))

        assertEquals(listOf(TerminalLink("http://a.b", 0, 0..9)), writtenLinks(rows, 0, 0))
    }

    @Test
    fun aMarkedLinkIsTheCellsOfTheSameAddressOnItsRowsWhateverTheTextSays() {
        val rows = listOf(row("abc  click", wrapped = true, marked = 5..9), row("here  more", marked = 0..3))
        val addresses = { c: Int, r: Int -> if ((r == 0 && c >= 5) || (r == 1 && c <= 3)) "https://example.com" else null }

        val link = TerminalLink("https://example.com", listOf(TerminalLinkSegment(0, 5..9), TerminalLinkSegment(1, 0..3)))
        assertEquals(link, markedLink(rows, 6, 0, addresses))
        assertEquals(link, markedLink(rows, 1, 1, addresses))
        assertNull(markedLink(rows, 0, 0, addresses), "A cell that is not marked")
    }

    @Test
    fun twoMarkedLinksThatTouchAreOneOnlyWhenTheirAddressIsTheSame() {
        val rows = listOf(row("aaaabbbb", cols = 8, marked = 0..7))
        val other = { c: Int, _: Int -> if (c < 4) "https://a" else "https://b" }
        val same = { _: Int, _: Int -> "https://a" }

        assertEquals(TerminalLink("https://a", 0, 0..3), markedLink(rows, 1, 0, other))
        assertEquals(TerminalLink("https://b", 0, 4..7), markedLink(rows, 5, 0, other))
        assertEquals(TerminalLink("https://a", 0, 0..7), markedLink(rows, 5, 0, same))
    }
}
