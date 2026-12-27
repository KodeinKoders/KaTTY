package app.katty.terminal

import app.katty.ghostty.GhosttyScreen
import app.katty.ghostty.GhosttyScreenPoint
import app.katty.ghostty.GhosttyTerminal
import app.katty.ghostty.GhosttyTrackedRef
import java.time.Instant

/**
 * What the shell said of the commands it ran (OSC 133): where each one starts and ends, when, and its exit code. libghostty keeps where the
 * prompts and the outputs are, but not the code nor the time, and has no list of them.
 *
 * Each command has tracked references, which follow their rows as the terminal scrolls, reflows and prunes:
 * - where it **starts**: the end of its prompt (mark B) and how many rows the prompt has above it. Not the start of the prompt (mark A): the
 *   shell sends A once for a prompt, and the prompt is drawn again, elsewhere, by what clears the screen (Ctrl-L, ⌘L), which sends B again
 *   (the scripts put it in `PS1`) and not A;
 * - where its **output** starts (mark C), which selects it;
 * - where it **ends** (mark D), the cursor then.
 *
 * A command is gone when its start is (pruned, or erased by clearing the screen), and there are at most [MAX_COMMANDS], the oldest going first:
 * a reference costs the terminal some work whenever it prunes or reflows. A reference has no value any more once its row has left the history,
 * but it keeps one when the row is erased where it is, or written over: only what is on the row tells ([forgetErased]).
 *
 * Everything is done under the session's lock, on the terminal that [terminal] is.
 */
internal class CommandMarks(
    private val terminal: GhosttyTerminal,
    private val clock: () -> Instant = Instant::now,
) {
    private class Command(
        val id: Long,
        val start: GhosttyTrackedRef,
        val startUp: Int,
        val output: GhosttyTrackedRef,
        val startedAt: Instant,
        // What is true of `start` until it is erased or written over, or `null` when nothing tells.
        val untouched: ((GhosttyTrackedRef) -> Boolean)?,
        // What was written from `start` on, which a program may write again: a console draws its whole screen when its size changes.
        val written: List<String?>,
        // Whether `start` is where what is typed starts (mark B), which is where the command line is read from, once, after the write.
        var lineToRead: Boolean,
        // Until then, what its first row says: the write may erase it.
        var line: String?,
        var end: GhosttyTrackedRef? = null,
        var exitCode: Int? = null,
        var finishedAt: Instant? = null,
        // Whether `start` was in the history, and as it was left, when it was last looked at: nothing erases it there.
        var inHistory: Boolean = false,
    ) {
        fun close() {
            start.close()
            output.close()
            end?.close()
        }
    }

    // The prompt that the shell is showing: where it starts (mark A), where the line that is typed starts (mark B, again at each time that the
    // prompt is drawn) and how many rows the prompt has above that, known at the first B.
    private var promptStart: GhosttyTrackedRef? = null
    private var inputStart: GhosttyTrackedRef? = null
    private var promptHeight: Int? = null

    private val commands = ArrayDeque<Command>()
    private var lastId = 0L

    // The last command that started. It is not in `commands` any more when its start went while it was running (`clear && make`): it has no mark
    // then, but it still runs, and what is known of it is still asked for when it ends.
    private var last: Command? = null

    /** The shell draws a (primary) prompt. A prompt that no command follows, such as an empty line, makes no mark. */
    fun promptStarted() {
        promptStart?.close()
        val here = terminal.trackCursor()
        promptStart = here
        forgetErased(promptRow = terminal.screenPoint(here)?.y)
        inputStart?.close()
        inputStart = null
        promptHeight = null
    }

    /** The prompt ends, and what is typed starts: also when the prompt is drawn again, which does not send the start of it. */
    fun inputStarted() {
        val here = terminal.trackCursor()
        val inputRow = terminal.screenPoint(here)?.y
        forgetErased(promptRow = inputRow)
        if (promptHeight == null) {
            val promptRow = promptStart?.let(terminal::screenPoint)?.y
            promptHeight = if (promptRow != null && inputRow != null) (inputRow - promptRow).toInt().coerceAtLeast(0) else 0
            promptStart?.close()
            promptStart = null
        }
        inputStart?.close()
        inputStart = here
    }

    /** The command that was typed at the prompt starts to run: the output starts at the cursor. */
    fun commandStarted() {
        val outputRow = terminal.totalRows - terminal.rows + terminal.cursorRow
        fun written(ref: GhosttyTrackedRef) = terminal.isPromptCell(ref) || (terminal.isPromptRow(ref) && (terminal.screenPoint(ref)?.y ?: outputRow) < outputRow)
        val redrawn = inputStart?.let { it.hasValue && !written(it) } == true && terminal.cursorRow > 0
        val input = inputStart?.takeIf { it.hasValue && !redrawn }
        val prompt = promptStart?.takeIf { it.hasValue }
        val (start, up) = when {
            input != null -> input to (promptHeight ?: 0)
            // A shell that has no mark B (fish): the start of the prompt.
            prompt != null -> prompt to 0
            // The prompt was drawn again with no mark after it was erased, or is never marked: the command line is the row above the output.
            terminal.cursorRow > 0 -> terminal.trackCell(0, terminal.cursorRow - 1) to 0
            else -> terminal.trackCursor() to 1
        }
        // What was handed over is the command's now, and the rest of the prompt's is of no use.
        if (start !== inputStart) inputStart?.close()
        if (start !== promptStart) promptStart?.close()
        inputStart = null
        promptStart = null
        promptHeight = null
        // Its cell is what the shell wrote: the first of what was typed, or of the prompt. Or its row is, when the cell is blank: a prompt that
        // starts with an empty line, in a shell that has no mark B.
        val untouched = listOf(terminal::isPromptCell, terminal::isPromptRow).firstOrNull { it(start) }
        val typed = start === input
        val written = if (typed) typedFrom(start) else terminal.cellsFrom(start, WRITTEN_CELLS)
        val command = Command(
            ++lastId, start, up, terminal.trackCursor(), clock(), untouched, written.take(WRITTEN_CELLS),
            lineToRead = typed, line = if (typed) lineOf(written) else null,
        )
        commands.addLast(command)
        last = command
        while (commands.size > MAX_COMMANDS) commands.removeFirst().close()
    }

    /**
     * Forgets the commands whose start was erased where it is, or written over. It has to be seen before a prompt is drawn there, which looks the
     * same: so it is looked for at the marks, and when the commands are asked for, not at each write. Only the rows of the screen can be erased
     * so: it goes back from the last command to the first one that it already found in the history, a few commands whatever the history has.
     *
     * @param promptRow The row where the shell is drawing a prompt: a command that starts on it is gone, whatever is there by now.
     */
    private fun forgetErased(promptRow: Long? = null) {
        // The commands are on the primary screen, which nothing erases while the alternate one is shown.
        if (terminal.activeScreen == GhosttyScreen.ALTERNATE) return
        val screenTop = terminal.totalRows - terminal.rows
        var cleared = false
        for (i in commands.indices.reversed()) {
            val command = commands[i]
            val row = terminal.screenPoint(command.start)?.y ?: continue
            if (row == promptRow || isErased(command)) {
                if (row != promptRow || command.finishedAt == null) cleared = true
                forget(command)
                continue
            }
            val inHistory = row < screenTop
            // The program that runs cleared the screen, and what this command had there with it.
            if (inHistory && cleared) endAbove(command, screenTop)
            if (inHistory && command.inHistory) break
            command.inHistory = inHistory
        }
    }

    // What is there now may be what was, written again, which has no mark: as far as the shorter of the two goes, since a narrower screen cuts the row.
    private fun isErased(command: Command): Boolean {
        if (command.untouched?.invoke(command.start) ?: command.written.all { it.isBlankCell() }) return false
        val now = terminal.cellsFrom(command.start, WRITTEN_CELLS)
        val same = now.zip(command.written)
        return same.all { (_, before) -> before.isBlankCell() } || same.any { (after, before) -> after != before && !(after.isBlankCell() && before.isBlankCell()) }
    }

    private fun String?.isBlankCell() = this == "" || this == " "

    // The command that starts in the history ends there, above the screen, when it ended on the screen.
    private fun endAbove(command: Command, screenTop: Long) {
        val end = command.end?.let(terminal::screenPoint) ?: return
        if (end.y <= screenTop) return
        command.end?.close()
        command.end = terminal.trackCell(0, 0)
    }

    // One that ended is not the last one any more either. One that runs is, until another starts.
    private fun forget(command: Command) {
        command.close()
        commands.remove(command)
        if (command === last && command.finishedAt != null) last = null
    }

    /**
     * Reads the line that each command that started was typed on: the text from where the prompt ended to the end of the row, and of the rows
     * it wraps onto, as far as the row above the one where the output started. Not in the callback of the mark, where libghostty has not finished
     * with the screen. A line that was erased by then is what its first row said at the mark, and so it is until the alternate screen is left: the
     * rows that can be read are the ones of the screen that is shown.
     */
    fun readCommandLines() {
        if (commands.none { it.lineToRead } || terminal.activeScreen == GhosttyScreen.ALTERNATE) return
        // The command may have cleared the screen in the same write, and written something else there.
        forgetErased()
        for (command in commands) {
            if (!command.lineToRead) continue
            command.lineToRead = false
            command.line = readLine(command) ?: command.line
        }
    }

    private fun readLine(command: Command): String? {
        val from = terminal.screenPoint(command.start) ?: return null
        val to = terminal.screenPoint(command.output) ?: return null
        val last = if (to.x == 0 && to.y > from.y) to.y - 1 else to.y
        if (last < from.y) return null
        val text = try {
            terminal.readRows(from.y, last, unwrap = true, firstColumn = from.x)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return lineOf(text)
    }

    // The cells of the row as far as a command goes in it. Most are short, and each cell takes a search in the history: not the whole row at once.
    private fun typedFrom(start: GhosttyTrackedRef): List<String?> {
        var count = WRITTEN_CELLS
        while (true) {
            val cells = terminal.cellsFrom(start, count)
            if (cells.size < count || count >= MAX_LINE_CHARS || cells.takeLast(RIGHT_PROMPT_BLANKS).all { it.isBlankCell() }) return cells
            count *= 2
        }
    }

    // The first line of it. A prompt on the right of the line (zsh's RPROMPT) is far from the command: after a run of blanks that no command has.
    private fun lineOf(text: String): String? =
        text.lineSequence().firstOrNull().orEmpty().split(RIGHT_PROMPT_GAP).first().trim().take(MAX_LINE_CHARS).ifEmpty { null }

    private fun lineOf(cells: List<String?>): String? = lineOf(cells.filterNotNull().joinToString("") { it.ifEmpty { " " } })

    /** The command that ran ends, with the exit code that the shell gave, or none. */
    fun commandFinished(exitCode: Int?) {
        forgetErased()
        val command = last?.takeIf { it.finishedAt == null } ?: commands.lastOrNull { it.finishedAt == null } ?: return
        // Its start went while it was running: it has no place to end at.
        if (!command.start.hasValue) forget(command) else command.end = terminal.trackCursor()
        command.exitCode = exitCode
        command.finishedAt = clock()
    }

    /** Where the commands are, in the rows of the whole screen. The commands that are gone are forgotten. */
    fun spans(): List<CommandSpan> {
        forgetErased()
        commands.filter { !it.start.hasValue }.forEach(::forget)
        return commands.mapNotNull { command ->
            val start = terminal.screenPoint(command.start) ?: return@mapNotNull null
            val end = command.end?.let(terminal::screenPoint)
            CommandSpan(command.id, (start.y - command.startUp).coerceAtLeast(0), end, command.exitCode, command.startedAt, command.finishedAt, command.line)
        }
    }

    /**
     * The last command that started, with what is known of it now: its line once it is read, its end once it ended. `null` when it is forgotten,
     * unless it was still running when its start went.
     */
    fun last(): TerminalCommand? = last?.let { TerminalCommand(it.line, it.exitCode, it.startedAt, it.finishedAt) }

    /** The command [id], as [last] gives one, or `null` when it is forgotten. */
    fun command(id: Long): TerminalCommand? = commands.firstOrNull { it.id == id }?.let { TerminalCommand(it.line, it.exitCode, it.startedAt, it.finishedAt) }

    /** Where the output of the command [id] starts, or `null` when it is forgotten. */
    fun outputStart(id: Long): GhosttyTrackedRef? = commands.firstOrNull { it.id == id }?.output

    fun close() {
        promptStart?.close()
        promptStart = null
        inputStart?.close()
        inputStart = null
        commands.forEach { it.close() }
        commands.clear()
        last = null
    }

    companion object {
        const val MAX_COMMANDS = 500
        const val MAX_LINE_CHARS = 256

        // Enough to tell a line from another one, and few enough to be read at each frame while a program runs.
        const val WRITTEN_CELLS = 16
        private const val RIGHT_PROMPT_BLANKS = 4
        private val RIGHT_PROMPT_GAP = Regex(" {$RIGHT_PROMPT_BLANKS,}")
    }
}

/**
 * Where a command is, in the rows of the whole screen (0 is the top of the history).
 *
 * @param startRow Its first row: the first of its prompt, which may be blank.
 * @param end Where the cursor was when it ended, or `null` while it runs.
 * @param command The line that it was typed on, `null` when it is not known (yet).
 */
internal class CommandSpan(
    val id: Long,
    val startRow: Long,
    val end: GhosttyScreenPoint?,
    val exitCode: Int?,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val command: String? = null,
)

/**
 * The marks of the commands in the viewport: the rows from the start of each command to its end, cut to the viewport.
 *
 * @param offset The row at the top of the viewport, in the rows of the whole screen.
 * @param rows The rows of the viewport.
 * @param cursor Where the cursor is in the viewport (column and row), `null` when it is not in it (then a command that runs goes on below).
 */
internal fun commandMarks(spans: List<CommandSpan>, offset: Long, rows: List<TerminalRow>, cursor: Pair<Int, Int>?): List<TerminalCommandMark> {
    val height = rows.size
    return spans.mapNotNull { span ->
        val first = span.startRow - offset
        // The last row: the one the cursor was on when it ended, or the one above it when the cursor was at the start of an empty row (the
        // output ended with a newline). A command that runs goes down to the cursor.
        val last = when {
            span.end != null -> lastRow(span.end.x, span.end.y - offset, first)
            span.finishedAt != null -> first
            cursor != null -> lastRow(cursor.first, cursor.second.toLong(), first)
            else -> Long.MAX_VALUE
        }
        if (last < 0 || first >= height) return@mapNotNull null
        val startsAbove = first < 0
        val endsBelow = last >= height
        var top = if (startsAbove) 0 else first.toInt()
        val bottom = if (endsBelow) height - 1 else last.toInt()
        // The prompt may start with an empty line (a theme's), which is not the command's.
        if (!startsAbove) while (top < bottom && rows[top].isBlank()) top++
        TerminalCommandMark(span.id, top, bottom, span.exitCode, span.startedAt, span.finishedAt, startsAbove, endsBelow, span.command, span.startRow)
    }
}

private fun lastRow(column: Int, row: Long, first: Long): Long = if (column == 0 && row > first) row - 1 else row

private fun TerminalRow.isBlank(): Boolean = cells.all { it.text.isBlank() }
