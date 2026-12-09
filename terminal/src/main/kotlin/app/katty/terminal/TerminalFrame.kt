package app.katty.terminal

import java.time.Instant

/**
 * An RGB color.
 */
@JvmInline
public value class TerminalColor(
    /** `0xRRGGBB`. */
    public val rgb: Int,
) {
    public val r: Int get() = rgb shr 16 and 0xFF
    public val g: Int get() = rgb shr 8 and 0xFF
    public val b: Int get() = rgb and 0xFF

    override fun toString(): String = "#%06x".format(rgb)
}

public enum class TerminalUnderline {
    NONE,
    SINGLE,
    DOUBLE,
    CURLY,
    DOTTED,
    DASHED,
}

public data class TerminalStyle(
    public val bold: Boolean = false,
    public val italic: Boolean = false,
    public val faint: Boolean = false,
    public val blink: Boolean = false,
    public val inverse: Boolean = false,
    public val invisible: Boolean = false,
    public val strikethrough: Boolean = false,
    public val overline: Boolean = false,
    public val underline: TerminalUnderline = TerminalUnderline.NONE,
    /** The color of the underline (SGR 58), `null` to draw it in the color of the text. */
    public val underlineColor: TerminalColor? = null,
) {
    public companion object {
        /** No attribute at all, which is most cells. */
        public val NONE: TerminalStyle = TerminalStyle()
    }
}

public enum class TerminalCellWidth {
    NARROW,

    /** The left half of a wide character: the next cell is its [SPACER_TAIL]. */
    WIDE,

    /** The right half of a wide character, which draws nothing. */
    SPACER_TAIL,

    /** The end of a line that a wide character did not fit in, which draws nothing. */
    SPACER_HEAD,
}

public data class TerminalCell(
    /** The grapheme cluster, or an empty string for a cell without text. */
    public val text: String,
    /** `null` for the default foreground. Bold is not applied to it. */
    public val foreground: TerminalColor?,
    /** `null` for the default background. */
    public val background: TerminalColor?,
    public val style: TerminalStyle,
    public val width: TerminalCellWidth,
    /** Whether the cell is part of a hyperlink that a program marked (OSC 8): [TerminalSession.linkAt] has its address. */
    public val hyperlink: Boolean = false,
    /**
     * What the cell says of a part of an image, if it is a unicode placeholder of the Kitty graphics protocol. Its [text] is then empty:
     * the image is [TerminalFrame.images], drawn under the text, and the character is not for anyone to see.
     */
    public val placeholder: TerminalPlaceholder? = null,
)

/**
 * A unicode placeholder of the Kitty graphics protocol, as the cell has it: the ids that its colors give and the row and column that its marks
 * give, `null` where it does not say (it continues the cell before it).
 */
public data class TerminalPlaceholder(
    public val imageIdLow: Int,
    public val placementId: Int,
    public val row: Int?,
    public val col: Int?,
    public val high: Int?,
)

/**
 * The identity of a row, which follows it when it moves, for instance when scrolling. An id is never
 * reused.
 */
public data class TerminalRowId(
    public val bits0: Long,
    public val bits1: Long,
)

/**
 * A row of the screen.
 *
 * A row that did not change from one frame to the next is **the same object** in both, so a renderer can
 * keep what it prepared for a row (its text layout, for instance) in a cache keyed by the row itself,
 * or by its [id]. Equality is by identity, on purpose: comparing the cells of a whole screen would defeat
 * the point.
 *
 * A [TerminalSession] creates them. They can be created to draw a frame that does not come from a session,
 * in a preview or a test.
 */
public class TerminalRow(
    public val id: TerminalRowId,
    public val cells: List<TerminalCell>,
    /** Whether the line that is in this row goes on in the next one, which it was too long for. */
    public val wrapped: Boolean = false,
    /** Whether any cell of it is a placeholder of the Kitty graphics protocol. */
    public val hasPlaceholder: Boolean = false,
) {
    override fun toString(): String = "TerminalRow($id, ${cells.joinToString("") { it.text.ifEmpty { " " } }.trimEnd()})"
}

public enum class TerminalCursorShape {
    BAR,
    BLOCK,
    UNDERLINE,
    BLOCK_HOLLOW,
}

public data class TerminalCursor(
    /** `null` when the cursor is not on the screen, for instance when it is scrolled into the history. */
    public val x: Int?,
    public val y: Int?,
    public val visible: Boolean,
    public val blinking: Boolean,
    public val shape: TerminalCursorShape,
    /** Whether the program is reading a password: it turned the echo off, and what is typed should not be shown. */
    public val passwordInput: Boolean = false,
)

/**
 * What the screen looks like at some point: everything it takes to draw it.
 */
public data class TerminalFrame(
    public val cols: Int,
    public val rows: List<TerminalRow>,
    public val background: TerminalColor,
    public val foreground: TerminalColor,
    /** `null` when the program did not set a cursor color: use the foreground. */
    public val cursorColor: TerminalColor?,
    public val cursor: TerminalCursor,
    /** The color of the character under a block cursor, `null` for the [background]. */
    public val cursorTextColor: TerminalColor? = null,
    /** The color of bold text that has the default foreground, `null` for the [foreground]. */
    public val boldColor: TerminalColor? = null,
    /** Whether the program asked to be told about the mouse: whether to send it [MouseInput]s. */
    public val mouseTracking: Boolean = false,
    /** The shape of the pointer that the program asked for: the text cursor until it says otherwise. */
    public val pointerShape: TerminalPointerShape = TerminalPointerShape.TEXT,
    /**
     * The selected cells of each row, in columns and both ends included, `null` for a row with none. It is empty
     * when nothing is selected. It is not in the rows: selecting does not change them, so that what a renderer
     * kept for a row stays good.
     */
    public val selection: List<IntRange?> = emptyList(),
    /** The background of what is selected, `null` for the foreground. */
    public val selectionColor: TerminalColor? = null,
    /** The color of what is selected, `null` for the background when there is no [selectionColor], or else its own. */
    public val selectedTextColor: TerminalColor? = null,
    /** Where the viewport is in the history and the screen, or `null` when there is no history to scroll. */
    public val scrollbar: TerminalScrollbar? = null,
    /**
     * The images of the Kitty graphics protocol that are on the screen, in the order that they are drawn in: by layer, then
     * as the program placed them. Empty when there are none.
     */
    public val images: List<TerminalImagePlacement> = emptyList(),
    /** Whether the program is on the alternate screen, such as the one of vim or less, which has no history. */
    public val alternateScreen: Boolean = false,
    /**
     * The matches of the search ([TerminalSession.search]) that are in view, by row: empty when there is no search. It is not in the rows,
     * like the selection, so that searching does not change them.
     */
    public val searchMatches: List<TerminalSearchMatch> = emptyList(),
    /**
     * The commands that the shell ran whose prompt is in view, by row, when it marks them (OSC 133: see `shellIntegration` of
     * [TerminalSession.start]): empty without the marks and on the alternate screen. It is not in the rows, like the selection.
     */
    public val commandMarks: List<TerminalCommandMark> = emptyList(),
    /** The color of the mark of a command that succeeded: the scheme's green. */
    public val successColor: TerminalColor = DEFAULT_SUCCESS,
    /** The color of the mark of a command that failed: the scheme's red. */
    public val failureColor: TerminalColor = DEFAULT_FAILURE,
    /** The color of the mark of a command that was stopped (Ctrl-Z): the scheme's yellow. */
    public val stoppedColor: TerminalColor = DEFAULT_STOPPED,
) {
    internal companion object {
        // For a terminal that has no color scheme of its own.
        val DEFAULT_SUCCESS = TerminalColor(0x2EA043)
        val DEFAULT_FAILURE = TerminalColor(0xF85149)
        val DEFAULT_STOPPED = TerminalColor(0xD29922)
    }
}

/** How a command that the shell ran went. */
public enum class TerminalCommandOutcome {
    /** It has not ended. */
    RUNNING,

    /** It ended with the exit code 0. */
    SUCCEEDED,

    /** It ended with another exit code. */
    FAILED,

    /**
     * The shell took the terminal back because the command was stopped (Ctrl-Z), not because it ended: it waits in the background, and `fg` brings it
     * back. The shell reports it as an exit code, 128 and the number of the signal.
     */
    STOPPED,

    /** It ended, and the shell did not say how. */
    ENDED,
}

/**
 * A command that the shell ran, as it is in the viewport: the rows from its prompt to the end of its output.
 *
 * @param id What [TerminalSession.selectCommandOutput] takes. It is the same for as long as the command is remembered.
 * @param top The first row of the viewport that it is on, 0 being the top one: the first row of its prompt that has text, or the top of the viewport
 * when it started above it.
 * @param bottom The last row of the viewport that it is on, both ends included.
 * @param exitCode The exit code that the shell gave when it ended, or `null` while it runs and when it did not say.
 * @param startedAt When it started to run: when its output started.
 * @param finishedAt When it ended, or `null` while it runs.
 * @param startsAbove Whether it started above the viewport: [top] is then the top row, and it is not where the command starts.
 * @param endsBelow Whether it goes on below the viewport: [bottom] is then the last row, and it is not where the command ends.
 * @param command The line that it was typed on (its first line, without the prompt), `null` when it is not known.
 * @param startRow The row where it starts, in the rows of the whole screen ([TerminalSession.scrollToRow] takes it), whether or not it is in the viewport.
 */
public data class TerminalCommandMark(
    public val id: Long,
    public val top: Int,
    public val bottom: Int,
    public val exitCode: Int?,
    public val startedAt: Instant,
    public val finishedAt: Instant?,
    public val startsAbove: Boolean = false,
    public val endsBelow: Boolean = false,
    public val command: String? = null,
    public val startRow: Long = 0,
) {
    public val outcome: TerminalCommandOutcome get() = commandOutcome(finishedAt, exitCode)
}

/**
 * A command that the shell ran, as [TerminalSession.lastCommand] gives it.
 *
 * @param command The line that it was typed on (its first line, without the prompt), `null` when it is not known.
 * @param exitCode The exit code that the shell gave when it ended, or `null` while it runs and when it did not say.
 * @param startedAt When it started to run: when its output started.
 * @param finishedAt When it ended, or `null` while it runs.
 */
public data class TerminalCommand(
    public val command: String?,
    public val exitCode: Int?,
    public val startedAt: Instant,
    public val finishedAt: Instant?,
) {
    public val outcome: TerminalCommandOutcome get() = commandOutcome(finishedAt, exitCode)
}

private fun commandOutcome(finishedAt: Instant?, exitCode: Int?): TerminalCommandOutcome = when {
    finishedAt == null -> TerminalCommandOutcome.RUNNING
    exitCode == null -> TerminalCommandOutcome.ENDED
    exitCode == 0 -> TerminalCommandOutcome.SUCCEEDED
    exitCode in STOPPED_EXIT_CODES -> TerminalCommandOutcome.STOPPED
    else -> TerminalCommandOutcome.FAILED
}

// What a shell says of a job that was stopped: 128 and the signal, SIGSTOP, SIGTSTP, SIGTTIN and SIGTTOU, whose numbers are the system's (17, 18,
// 21 and 22 on macOS, 19, 20, 21 and 22 on Linux). A program that exits with one of these codes itself is taken for one that was stopped. Windows
// stops no job: none is.
private val STOPPED_EXIT_CODES = when {
    isWindows -> emptySet()
    isLinux -> setOf(128 + 19, 128 + 20, 128 + 21, 128 + 22)
    else -> setOf(128 + 17, 128 + 18, 128 + 21, 128 + 22)
}

/**
 * Where the viewport is in what can be scrolled, in rows: what a scrollbar draws.
 *
 * @param total The rows of the history and of the screen.
 * @param offset The row at the top of the viewport, from 0 at the top of the history: [TerminalSession.scrollToRow]
 * takes it. It is `total - len` at the bottom, where the screen is.
 * @param len The rows of the viewport.
 */
public data class TerminalScrollbar(
    public val total: Long,
    public val offset: Long,
    public val len: Long,
) {
    /** Whether the viewport shows the screen, and not the history. */
    public val atBottom: Boolean get() = offset + len >= total
}

/** Which way a drag that selects asks to scroll, which is when the pointer is past the top or the bottom. */
public enum class TerminalAutoscroll {
    NONE,
    UP,
    DOWN,
}
