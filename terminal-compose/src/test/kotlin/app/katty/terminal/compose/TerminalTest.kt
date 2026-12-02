@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package app.katty.terminal.compose

import androidx.compose.runtime.mutableStateOf
import app.katty.terminal.TerminalCommandOutcome
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.katty.terminal.TerminalFrame
import app.katty.terminal.TerminalSession
import app.katty.terminal.sh
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.awt.event.KeyEvent as AwtKeyEvent
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val WIDTH = 640
private const val HEIGHT = 300
private const val TIMEOUT_MS = 10_000L

class TerminalTest {
    private val sessions = mutableListOf<TerminalSession>()
    private val scenes = mutableListOf<ImageComposeScene>()

    @AfterTest
    fun close() {
        scenes.forEach { it.close() }
        sessions.forEach { it.close() }
    }

    // Small, so that the terminal visibly changes size to fit the scene.
    private fun session(script: String, cols: Int = 10, rows: Int = 3) =
        TerminalSession.start(cols, rows, command = sh(script)).also { sessions += it }

    private var typography: TerminalTypography? = null

    private fun show(session: TerminalSession): ImageComposeScene =
        ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            Terminal(session, Modifier.fillMaxSize())
        }.also { scenes += it }

    // The scene is a window that has the focus of the system, unless it is said that it does not.
    private fun show(session: TerminalSession, windowFocused: Boolean): ImageComposeScene =
        ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            CompositionLocalProvider(LocalWindowInfo provides object : WindowInfo { override val isWindowFocused = windowFocused }) {
                Terminal(session, Modifier.fillMaxSize())
            }
        }.also { scenes += it }

    private var clock = 0L

    @Test
    fun resizesTheSessionThatTakesThePlaceOfAnotherOfTheSameSize() {
        val first = session("sleep 30")
        val second = session("sleep 30")
        val shown = androidx.compose.runtime.mutableStateOf(first)
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            Terminal(shown.value, Modifier.fillMaxSize())
        }.also { scenes += it }
        scene.renderUntil("the first session to fit the scene") { first.frames.value.cols > 10 }
        val cols = first.frames.value.cols
        assertEquals(10, second.frames.value.cols, "The second one was never shown")

        // The same composable, the same grid: only the session changes.
        shown.value = second

        scene.renderUntil("the second session to fit the scene") { second.frames.value.cols == cols }
    }

    // Renders until the condition holds: what the composable does about its size and its focus is done by
    // effects, which run in the frames of the scene, and the session answers on its own threads.
    private fun ImageComposeScene.renderUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) {
                "Still waiting for $what. The screen:\n" + sessions.joinToString("\n") { s -> s.frames.value.let { f -> f.rows.indices.joinToString("|") { f.text(it) } } }
            }
            render(clock)
            clock += 16_000_000
            Thread.sleep(10)
        }
    }

    // Renders for as long as [milliseconds] of real time: what is done after a delay happens in it.
    private fun ImageComposeScene.renderFor(milliseconds: Long) {
        val end = System.nanoTime() + milliseconds * 1_000_000
        while (System.nanoTime() < end) {
            render(clock)
            clock += 16_000_000
            Thread.sleep(10)
        }
    }

    // A few frames more, for what is done in an effect and has no outcome to wait for: the terminal takes the focus.
    private fun ImageComposeScene.settle() {
        repeat(5) {
            render(clock)
            clock += 16_000_000
        }
    }

    private fun TerminalFrame.text(row: Int) = rows[row].cells.joinToString("") { it.text.ifEmpty { " " } }.trimEnd()

    // What the window gives the scene for an AWT key event: a typed character is of the type Unknown.
    private fun key(id: Int, keyCode: Int, char: Char = AwtKeyEvent.CHAR_UNDEFINED) = KeyEvent(
        key = Key(keyCode),
        type = when (id) {
            AwtKeyEvent.KEY_PRESSED -> KeyEventType.KeyDown
            AwtKeyEvent.KEY_RELEASED -> KeyEventType.KeyUp
            else -> KeyEventType.Unknown
        },
        codePoint = char.code,
    )

    private fun ImageComposeScene.type(char: Char) {
        val code = AwtKeyEvent.getExtendedKeyCodeForChar(char.code)
        sendKeyEvent(key(AwtKeyEvent.KEY_PRESSED, code, char))
        sendKeyEvent(key(AwtKeyEvent.KEY_TYPED, AwtKeyEvent.VK_UNDEFINED, char))
        sendKeyEvent(key(AwtKeyEvent.KEY_RELEASED, code, char))
    }

    @Test
    fun resizesTheTerminalToTheSpaceItHas() {
        val session = session("sleep 30")
        val scene = show(session)

        scene.renderUntil("the terminal to fit the scene") { typography != null && session.frames.value.cols != 10 }

        val typography = typography!!
        val frame = session.frames.value
        assertEquals((WIDTH / typography.cellWidth).toInt(), frame.cols)
        assertEquals((HEIGHT / typography.cellHeight).toInt(), frame.rows.size)
    }

    @Test
    fun theGridIsWhatIsLeftOfThePadding() {
        val session = session("sleep 30")
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            Terminal(session, Modifier.fillMaxSize(), padding = androidx.compose.foundation.layout.PaddingValues(20.dp, 10.dp))
        }.also { scenes += it }

        scene.renderUntil("the terminal to fit what is left") { typography != null && session.frames.value.cols != 10 }

        val typography = typography!!
        val frame = session.frames.value
        assertEquals(((WIDTH - 40) / typography.cellWidth).toInt(), frame.cols)
        assertEquals(((HEIGHT - 20) / typography.cellHeight).toInt(), frame.rows.size)
        // The padding has the background of the terminal.
        val corner = Bitmap.makeFromImage(scene.render(clock)).getColor(2, 2) and 0xFFFFFF
        assertEquals(frame.background.rgb, corner)
    }

    @Test
    fun aTranslucentBackgroundLetsWhatIsBehindShowThrough() {
        val session = session("sleep 30")
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            Terminal(session, Modifier.fillMaxSize(), backgroundOpacity = 0f, padding = androidx.compose.foundation.layout.PaddingValues(10.dp))
        }.also { scenes += it }
        scene.renderUntil("the terminal to fit the scene") { typography != null && session.frames.value.cols != 10 }

        val image = Bitmap.makeFromImage(scene.render(clock))

        // Neither the padding nor the grid are painted: the scene's own background is what is there.
        assertEquals(0, image.getColor(2, 2) ushr 24, "The padding is transparent")
        assertEquals(0, image.getColor(WIDTH - 30, HEIGHT - 30) ushr 24, "So is the grid")
    }

    // A scene that shows a program that rings the bell once after a second, and the window of it that the ring crosses when it has grown a little: to
    // the right of the cursor's cell, on the first two rows. The far corner is where nothing is drawn.
    private fun ringScene(script: String): RingScene {
        val session = session(script)
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            Terminal(session, Modifier.fillMaxSize(), bell = TerminalBell.VISUAL)
        }.also { scenes += it }
        scene.renderUntil("the terminal to fit the scene") { typography != null && session.frames.value.cols != 10 }
        return RingScene(scene, session.frames.value.background.rgb, typography!!)
    }

    private inner class RingScene(val scene: ImageComposeScene, val background: Int, val typography: TerminalTypography) {
        fun picture(): Bitmap = Bitmap.makeFromImage(scene.render(clock.also { clock += 16_000_000 }))

        fun corner(picture: Bitmap) = picture.getColor(WIDTH - 2, HEIGHT - 2) and 0xFFFFFF

        // How many pixels of the window differ from [before].
        fun changed(picture: Bitmap, before: Bitmap): Int {
            var count = 0
            for (x in (typography.cellWidth * 1.5f).toInt()..(typography.cellWidth + typography.cellHeight).toInt()) {
                for (y in 0..(typography.cellHeight * 2).toInt()) if (picture.getColor(x, y) != before.getColor(x, y)) count++
            }
            return count
        }
    }

    private fun RingScene.checkThatTheRingComesAndGoes() {
        val before = picture()
        assertEquals(background, corner(before))
        scene.renderUntil("the ring") {
            val now = picture()
            // The screen is not touched: that is the point of a ring and not a flash.
            assertEquals(background, corner(now), "The far corner stays as it is while the bell rings")
            changed(now, before) > 0
        }
        scene.renderUntil("the ring to be gone") { changed(picture(), before) == 0 }
    }

    @Test
    fun theBellPulsesARingAroundTheCursorAndItGoesBack() {
        ringScene("sleep 1; printf '\\a'; sleep 30").checkThatTheRingComesAndGoes()
    }

    @Test
    fun theBellPulsesAtTheCursorEvenWhenTheProgramHidesIt() {
        // Full-screen programs hide their cursor, and ring the bell all the same.
        ringScene("printf '\\033[?25l'; sleep 1; printf '\\a'; sleep 30").checkThatTheRingComesAndGoes()
    }

    @Test
    fun withoutABellTheBellDoesNothingToTheScreen() {
        val session = session("sleep 1; printf '\\a'; sleep 30")
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            Terminal(session, Modifier.fillMaxSize(), bell = TerminalBell.NONE)
        }.also { scenes += it }
        scene.renderUntil("the terminal to fit the scene") { typography != null && session.frames.value.cols != 10 }
        val background = session.frames.value.background.rgb

        // Longer than the program waits to ring, and then some.
        val end = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < end) {
            val corner = Bitmap.makeFromImage(scene.render(clock)).getColor(WIDTH - 2, HEIGHT - 2) and 0xFFFFFF
            clock += 16_000_000
            assertEquals(background, corner)
            Thread.sleep(10)
        }
    }

    /** The color of the pixel at the top left of the screen, where the cursor of a program that wrote nothing is. */
    private fun ImageComposeScene.cursorCell(x: Int, y: Int): Int {
        val image = render(clock)
        clock += 16_000_000
        return Bitmap.makeFromImage(image).getColor(x, y) and 0xFFFFFF
    }

    @Test
    fun clickingTheTerminalGivesItTheFocus() {
        // A steady cursor: it is a filled block when the keys go to the terminal, and an outline when not.
        val session = session("printf '\\033[2 q'; sleep 30", cols = 80, rows = 24)
        var focusManager: FocusManager? = null
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            focusManager = LocalFocusManager.current
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            CompositionLocalProvider(LocalWindowInfo provides object : WindowInfo { override val isWindowFocused = true }) {
                Terminal(session, Modifier.fillMaxSize())
            }
        }.also { scenes += it }
        scene.renderUntil("the terminal to fit the scene") { session.frames.value.cols != 80 }
        scene.settle()
        val cursor = session.frames.value.foreground.rgb
        val background = session.frames.value.background.rgb
        val middle = (typography!!.cellWidth / 2).toInt() to (typography!!.cellHeight / 2).toInt()
        scene.renderUntil("the cursor to be a filled block") { scene.cursorCell(middle.first, middle.second) == cursor }

        focusManager!!.clearFocus()
        scene.renderUntil("the cursor to be an outline") { scene.cursorCell(middle.first, middle.second) == background }

        scene.sendPointerEvent(PointerEventType.Press, Offset(100f, 100f))
        scene.sendPointerEvent(PointerEventType.Release, Offset(100f, 100f))
        scene.renderUntil("the cursor to be a filled block again") { scene.cursorCell(middle.first, middle.second) == cursor }
    }

    @Test
    fun theCursorIsABlockThatBlinksWhileTheWindowHasTheFocus() {
        val session = session("sleep 30", cols = 80, rows = 24)
        val scene = show(session, windowFocused = true)
        scene.renderUntil("the terminal to fit the scene") { session.frames.value.cols != 80 }
        scene.settle()
        val cursor = session.frames.value.foreground.rgb
        val background = session.frames.value.background.rgb
        val middle = (typography!!.cellWidth / 2).toInt() to (typography!!.cellHeight / 2).toInt()

        scene.renderUntil("the cursor to be shown, filled") { scene.cursorCell(middle.first, middle.second) == cursor }
        scene.renderUntil("the cursor to be hidden") { scene.cursorCell(middle.first, middle.second) == background }
        scene.renderUntil("the cursor to be shown again") { scene.cursorCell(middle.first, middle.second) == cursor }
    }

    @Test
    fun theCursorIsAnOutlineThatDoesNotBlinkWhenTheWindowHasLostTheFocus() {
        val session = session("sleep 30", cols = 80, rows = 24)
        val scene = show(session, windowFocused = false)
        scene.renderUntil("the terminal to fit the scene") { session.frames.value.cols != 80 }
        scene.settle()
        val cursor = session.frames.value.foreground.rgb
        val background = session.frames.value.background.rgb
        val middle = (typography!!.cellWidth / 2).toInt() to (typography!!.cellHeight / 2).toInt()
        val edge = 0 to (typography!!.cellHeight / 2).toInt()

        // Longer than two periods of a blinking cursor, which is timed in real time: it is the same at every moment. And a dozen looks at least,
        // however long they take: a machine that draws slowly (a CI's, with no GPU) took fewer than that in the time.
        val deadline = System.nanoTime() + 1_300_000_000L
        var samples = 0
        while (System.nanoTime() < deadline || samples < 12) {
            assertEquals(background, scene.cursorCell(middle.first, middle.second), "The cursor is not filled")
            assertEquals(cursor, scene.cursorCell(edge.first, edge.second), "Its outline is always drawn")
            samples++
            Thread.sleep(40)
        }
    }

    @Test
    fun sendsWhatIsTypedToTheProgram() {
        // cat leaves the terminal in its usual mode, where what is typed is echoed.
        val session = session("cat")
        val scene = show(session)
        scene.renderUntil("the terminal to fit the scene") { session.frames.value.cols != 10 }
        scene.settle()

        "hi there".forEach { scene.type(it) }

        scene.renderUntil("what was typed to be echoed") { session.frames.value.text(0) == "hi there" }
    }

    @Test
    fun sendsKeysThatHaveNoTextAsKeys() {
        // In raw mode, the program gets exactly the bytes that are sent: ESC [ A is the up arrow.
        val session = session("stty raw -echo; echo ready; head -c3 | od -An -tx1")
        val scene = show(session)
        scene.renderUntil("the terminal to fit the scene") { session.frames.value.cols != 10 }
        scene.renderUntil("the program to be ready") { session.frames.value.rows.indices.any { session.frames.value.text(it) == "ready" } }
        scene.settle()

        scene.sendKeyEvent(key(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_UP))

        scene.renderUntil("the bytes of the arrow") {
            val frame = session.frames.value
            frame.rows.indices.any { frame.text(it).replace(Regex("\\s+"), " ").trim() == "1b 5b 41" }
        }
    }

    // A terminal that fills the scene, with what the program printed on it, and a clipboard that is not the system's. The links that are
    // clicked are in [opened].
    private val opened = java.util.concurrent.CopyOnWriteArrayList<String>()

    // The files that are opened, when the scene is given an editor.
    private val openedFiles = java.util.concurrent.CopyOnWriteArrayList<app.katty.terminal.TerminalFilePosition>()

    private fun terminalScene(script: String, editor: Boolean = false, ready: (TerminalFrame) -> Boolean): Pair<ImageComposeScene, TerminalSession> {
        val session = session(script, cols = 80, rows = 24)
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            CompositionLocalProvider(
                LocalWindowInfo provides object : WindowInfo { override val isWindowFocused = true },
                androidx.compose.ui.platform.LocalClipboard provides clipboard,
            ) {
                Terminal(session, Modifier.fillMaxSize(), onOpenLink = { opened += it }, onOpenFile = if (editor) ({ openedFiles += it }) else null)
            }
        }.also { scenes += it }
        scene.renderUntil("the terminal to fit the scene and show the text") { session.frames.value.cols != 80 && ready(session.frames.value) }
        scene.settle()
        return scene to session
    }

    // The modifier that opens links on this system.
    private fun linkModifiers() =
        androidx.compose.ui.input.pointer.PointerKeyboardModifiers(isMetaPressed = isMac, isCtrlPressed = !isMac)

    private fun ImageComposeScene.linkClick(position: Offset, modifiers: androidx.compose.ui.input.pointer.PointerKeyboardModifiers = linkModifiers()) {
        val down = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = true)
        sendPointerEvent(PointerEventType.Move, position, keyboardModifiers = modifiers)
        sendPointerEvent(PointerEventType.Press, position, keyboardModifiers = modifiers, button = primary, buttons = down)
        sendPointerEvent(PointerEventType.Release, position, keyboardModifiers = modifiers, button = primary, buttons = androidx.compose.ui.input.pointer.PointerButtons())
    }

    @Test
    fun opensTheLinksThatAreClickedWithTheModifierAndTellsTheProgramNothing() {
        // The program asked for the mouse, and reads three bytes: a report of the click would be among them.
        val (scene, session) = terminalScene(
            """printf '\033[?1000h\033[?1006h'; stty raw -echo; printf '\033]8;;https://example.com/a\033\\link\033]8;;\033\\ and https://kodein.net/x\r\n'; head -c3 | od -An -c""",
        ) { it.text(0).startsWith("link and") }

        scene.linkClick(at(1.5f, 0.5f))
        scene.linkClick(at(12.5f, 0.5f))
        scene.renderUntil("the two links to be opened") { opened.size == 2 }
        assertEquals(listOf("https://example.com/a", "https://kodein.net/x"), opened.toList())

        "xyz".forEach { scene.type(it) }
        scene.renderUntil("what the program read") { session.frames.value.rows.indices.any { session.frames.value.text(it).replace(Regex("\\s+"), " ").trim() == "x y z" } }
    }

    @Test
    fun aClickOnThePathOfAFileOpensItAtItsLineInTheEditor() {
        val file = kotlin.io.path.createTempFile("katty-link", ".kt").toRealPath()
        try {
            val (scene, _) = terminalScene("printf 'e: %s:12:5 Unresolved\r\n' '$file'; sleep 30", editor = true) { it.text(0).startsWith("e: ") }

            scene.linkClick(at(4.5f, 0.5f))
            scene.renderUntil("the file to be opened") { openedFiles.isNotEmpty() }

            assertEquals(listOf(app.katty.terminal.TerminalFilePosition(file.toString(), 12, 5)), openedFiles.toList())
            assertEquals(emptyList(), opened.toList(), "Not as an address")
        } finally {
            java.nio.file.Files.deleteIfExists(file)
        }
    }

    @Test
    fun aClickOnTheNameOfAWebPageOpensItInTheBrowserAndNotInTheEditor() {
        val file = kotlin.io.path.createTempFile("katty-link", ".html").toRealPath()
        try {
            val (scene, _) = terminalScene("printf 'see %s:3 now\r\n' '$file'; sleep 30", editor = true) { f ->
                // A path of Windows is long enough to go on onto the next row, where the link is still found whole: the rows are
                // joined untrimmed, since the row may end with the space.
                f.text(0).startsWith("see ") && f.rows.joinToString("") { row -> row.cells.joinToString("") { it.text.ifEmpty { " " } } }.contains(":3 now")
            }

            scene.linkClick(at(5.5f, 0.5f))
            scene.renderUntil("the page to be opened") { opened.isNotEmpty() }

            assertEquals(listOf(file.toUri().toString()), opened.toList(), "As its address, without the line")
            assertEquals(emptyList(), openedFiles.toList(), "Not in the editor")
        } finally {
            java.nio.file.Files.deleteIfExists(file)
        }
    }

    @Test
    fun withoutAnEditorThePathOfAFileIsOpenedAsItsAddress() {
        val file = kotlin.io.path.createTempFile("katty-link", ".kt").toRealPath()
        try {
            val (scene, _) = terminalScene("printf 'e: %s:12:5 Unresolved\r\n' '$file'; sleep 30") { it.text(0).startsWith("e: ") }

            scene.linkClick(at(4.5f, 0.5f))
            scene.renderUntil("the file to be opened") { opened.isNotEmpty() }

            assertEquals(listOf(file.toUri().toString()), opened.toList(), "Which the default shows in the Finder")
        } finally {
            java.nio.file.Files.deleteIfExists(file)
        }
    }

    @Test
    fun aClickWithoutTheModifierOpensNothing() {
        val (scene, _) = terminalScene(
            """printf '\033]8;;https://example.com/a\033\\link\033]8;;\033\\ text\r\n'; sleep 30""",
        ) { it.text(0).startsWith("link text") }
        opened.clear()

        scene.linkClick(at(1.5f, 0.5f), androidx.compose.ui.input.pointer.PointerKeyboardModifiers())
        scene.settle()

        assertEquals(emptyList(), opened.toList())
    }

    @Test
    fun putsWhatTheProgramWritesWithOsc52InTheClipboard() {
        // The program waits for a key: the terminal is listening for the events by then, since they are not kept.
        val (scene, _) = terminalScene(
            """printf 'hello world'; stty raw -echo; head -c1 >/dev/null; printf '\033]52;c;aGVsbG8=\007'; sleep 30""",
        ) { it.text(0).startsWith("hello world") }

        scene.type('x')

        scene.renderUntil("hello to be in the clipboard") { "hello" in clipboard.copied }
    }

    @Test
    fun aClipboardWriteRightAfterTheBellSettingChangesIsNotLost() {
        // The events are not kept for a collector that comes late: one that is started again when the setting changes loses what comes meanwhile.
        val session = session("printf 'hello world'; sleep 30", cols = 80, rows = 24)
        val bell = androidx.compose.runtime.mutableStateOf(TerminalBell.VISUAL)
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            CompositionLocalProvider(
                LocalWindowInfo provides object : WindowInfo { override val isWindowFocused = true },
                androidx.compose.ui.platform.LocalClipboard provides clipboard,
            ) {
                Terminal(session, Modifier.fillMaxSize(), bell = bell.value)
            }
        }.also { scenes += it }
        scene.renderUntil("the terminal to show the text") { session.frames.value.text(0).startsWith("hello world") }
        scene.settle()

        bell.value = TerminalBell.NONE
        scene.render()
        // Written by the terminal itself, at once: the event is emitted on this thread, right after the drawing that saw the change.
        session.writeToScreen("\u001b]52;c;aGVsbG8=\u0007")

        scene.renderUntil("hello to be in the clipboard") { "hello" in clipboard.copied }
    }

    @Test
    fun jumpsToThePreviousPromptWithTheKeys() {
        val (scene, session) = terminalScene(
            """printf '\033]133;A\007prompt %s\r\n' ${(0..99).joinToString(" ")}; sleep 30""",
        ) { frame -> frame.rows.indices.any { frame.text(it) == "prompt 99" } && frame.scrollbar?.atBottom == true }
        val bottom = session.frames.value.scrollbar!!.offset

        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_UP), type = KeyEventType.KeyDown, isMetaPressed = isMac, isCtrlPressed = !isMac, isShiftPressed = !isMac))
        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_UP), type = KeyEventType.KeyUp, isMetaPressed = isMac, isCtrlPressed = !isMac, isShiftPressed = !isMac))

        scene.renderUntil("the viewport to go up") { session.frames.value.scrollbar!!.offset < bottom }
    }

    // A terminal in a window whose focus the test moves.
    private fun focusScene(session: TerminalSession, windowFocus: androidx.compose.runtime.MutableState<Boolean>): ImageComposeScene =
        ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            CompositionLocalProvider(LocalWindowInfo provides object : WindowInfo { override val isWindowFocused get() = windowFocus.value }) {
                Terminal(session, Modifier.fillMaxSize())
            }
        }.also { scenes += it }

    @Test
    fun tellsAProgramWhenTheWindowLosesAndRegainsTheFocus() {
        // The program turns the mode on after the terminal had the focus: it is told of the changes only.
        val session = session(
            """stty raw -echo; echo ready; head -c1 >/dev/null; printf '\033[?1004h'; echo enabled; head -c6 | tr -d '\033' | od -An -c""",
        )
        val windowFocus = androidx.compose.runtime.mutableStateOf(true)
        val scene = focusScene(session, windowFocus)
        scene.renderUntil("the terminal to fit the scene and be ready") { session.frames.value.cols != 10 && session.frames.value.rows.indices.any { session.frames.value.text(it) == "ready" } }
        // The terminal has the focus, and has told the program, which does not want to know yet.
        scene.renderFor(200)
        scene.type('x')
        scene.renderUntil("the mode to be on") { session.frames.value.rows.indices.any { "enabled" in session.frames.value.text(it) } }

        windowFocus.value = false
        scene.renderFor(300)
        windowFocus.value = true

        scene.renderUntil("what the program read") {
            session.frames.value.rows.indices.any { session.frames.value.text(it).replace(Regex("\\s+"), "") == "[O[I" }
        }
    }

    @Test
    fun tellsAProgramThatItsTerminalLeftThePaneAndCameBack() {
        val first = session(
            """stty raw -echo; echo ready; head -c1 >/dev/null; printf '\033[?1004h'; echo enabled; head -c6 | tr -d '\033' | od -An -c""",
        )
        val second = session("sleep 30")
        val shown = androidx.compose.runtime.mutableStateOf(first)
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            CompositionLocalProvider(LocalWindowInfo provides object : WindowInfo { override val isWindowFocused = true }) {
                Terminal(shown.value, Modifier.fillMaxSize())
            }
        }.also { scenes += it }
        scene.renderUntil("the terminal to fit the scene and be ready") { first.frames.value.cols != 10 && first.frames.value.rows.indices.any { first.frames.value.text(it) == "ready" } }
        scene.renderFor(200)
        scene.type('x')
        scene.renderUntil("the mode to be on") { first.frames.value.rows.indices.any { "enabled" in first.frames.value.text(it) } }

        // The pane shows another terminal (another workspace), then this one again: the keys left it, and came back.
        shown.value = second
        scene.renderFor(300)
        shown.value = first

        scene.renderUntil("what the program read") {
            first.frames.value.rows.indices.any { first.frames.value.text(it).replace(Regex("\\s+"), "") == "[O[I" }
        }
    }

    @Test
    fun aKeyThatIsDownWhenTheTerminalLeavesThePaneIsReleasedForItsProgram() {
        // A program that asked for every key and its release (the Kitty keyboard protocol, flags 1, 2 and 8).
        val first = session("""printf '\033[>11u'; stty raw -echo; echo ready; cat -v""", cols = 40, rows = 4)
        val second = session("sleep 30")
        val shown = androidx.compose.runtime.mutableStateOf(first)
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            CompositionLocalProvider(LocalWindowInfo provides object : WindowInfo { override val isWindowFocused = true }) {
                Terminal(shown.value, Modifier.fillMaxSize())
            }
        }.also { scenes += it }
        fun screen() = first.frames.value.rows.indices.joinToString("") { first.frames.value.text(it) }
        scene.renderUntil("the program to be ready") { "ready" in screen() }
        scene.renderFor(200)

        // Shift goes down in this terminal (⌘ does, for the shortcut that switches workspace) and up once another has the pane.
        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_SHIFT), type = KeyEventType.KeyDown, isShiftPressed = true))
        scene.renderUntil("the press of Shift") { "57441" in screen() }
        shown.value = second
        scene.renderFor(200)
        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_SHIFT), type = KeyEventType.KeyUp))
        scene.renderFor(200)
        shown.value = first

        scene.renderUntil("the release of Shift") { ":3u" in screen() }
    }

    @Test
    fun commandAndAKeyWithoutTextIsNotTheProgramsKey() {
        val session = session("""stty raw -echo; echo ready; head -c1 | od -An -c""", cols = 40)
        val scene = show(session)
        scene.renderUntil("the program to be ready") { session.frames.value.rows.indices.any { session.frames.value.text(it) == "ready" } }
        scene.settle()

        // ⌘ Return: a shortcut of the host's, which the program never gets (it would read a Super Return, `CSI 13;9 u` or the like).
        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_ENTER), type = KeyEventType.KeyDown, isMetaPressed = true))
        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_ENTER), type = KeyEventType.KeyUp, isMetaPressed = true))
        scene.type('x')

        scene.renderUntil("the first byte the program read") { session.frames.value.rows.indices.any { session.frames.value.text(it).trim() == "x" } }
    }

    @Test
    fun doesNotTellAProgramOfAFocusThatMovedForAMoment() {
        val session = session(
            """stty raw -echo; echo ready; head -c1 >/dev/null; printf '\033[?1004h'; echo enabled; head -c1 | od -An -c""",
        )
        val windowFocus = androidx.compose.runtime.mutableStateOf(true)
        val scene = focusScene(session, windowFocus)
        scene.renderUntil("the terminal to fit the scene and be ready") { session.frames.value.cols != 10 && session.frames.value.rows.indices.any { session.frames.value.text(it) == "ready" } }
        scene.renderFor(200)
        scene.type('x')
        scene.renderUntil("the mode to be on") { session.frames.value.rows.indices.any { "enabled" in session.frames.value.text(it) } }

        // Away and back before anything is reported.
        windowFocus.value = false
        scene.render(clock)
        windowFocus.value = true
        scene.render(clock)
        scene.renderFor(300)
        scene.type('y')

        // The first byte that the program read is the key, not a report.
        scene.renderUntil("what the program read") {
            session.frames.value.rows.indices.any { session.frames.value.text(it).replace(Regex("\\s+"), "") == "y" }
        }
    }

    @Test
    fun resizesTheSessionWhenTheFontChanges() {
        val other = TerminalFont.system("Menlo") ?: return
        val session = session("sleep 30", cols = 10, rows = 3)
        val font = androidx.compose.runtime.mutableStateOf(TerminalFont.bundled())
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp), font.value)
            Terminal(session, Modifier.fillMaxSize(), fontSize = androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp), font = font.value)
        }.also { scenes += it }
        scene.renderUntil("the terminal to fit the scene") { session.frames.value.cols != 10 }
        val before = typography!!
        assertEquals((HEIGHT / before.cellHeight).toInt(), session.frames.value.rows.size)

        font.value = other

        scene.renderUntil("the terminal to fit the new cells") { typography!!.cellHeight != before.cellHeight && session.frames.value.rows.size == (HEIGHT / typography!!.cellHeight).toInt() }
    }

    @Test
    fun showsWhatARestoredSessionHadAndWhatItsNewProgramWrites() {
        val old = session("printf 'old text here'; sleep 30", cols = 40, rows = 5)
        old.awaitSnapshotText("old text here")
        val snapshot = old.snapshot()

        val restored = TerminalSession.start(
            40, 5, command = sh("echo new text; sleep 30"), snapshot = snapshot, shellIntegration = false,
        ).also { sessions += it }
        val scene = show(restored)

        scene.renderUntil("the terminal to fit the scene and show both") {
            val frame = restored.frames.value
            frame.cols != 40 && frame.rows.indices.any { frame.text(it) == "old text here" } && frame.rows.indices.any { frame.text(it) == "new text" }
        }
        scene.settle()
        val image = scene.render(clock)
        File("build/renders").apply { mkdirs() }.resolve("restored.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
    }

    private fun TerminalSession.awaitSnapshotText(text: String) {
        val deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000
        while (text !in readText()) {
            check(System.nanoTime() < deadline) { "Still waiting for $text" }
            Thread.sleep(10)
        }
    }

    @Test
    fun drawsAKittyImageOnTheCellsThatItTakes() {
        // 16 by 12 pixels of green, at the top left: two cells wide and one high.
        val pixels = java.util.Base64.getEncoder().encodeToString(ByteArray(16 * 12 * 4) { if (it % 4 == 1 || it % 4 == 3) 0xFF.toByte() else 0 })
        val session = session("""printf '\033_Ga=T,c=2,r=1,f=32,s=16,v=12,q=2;$pixels\033\\'; printf 'X'; sleep 30""", cols = 40, rows = 5)
        val scene = show(session)
        scene.renderUntil("the terminal to fit the scene and show the image") { session.frames.value.cols != 40 && session.frames.value.images.isNotEmpty() }
        scene.settle()

        val image = scene.render(clock)
        File("build/renders").apply { mkdirs() }.resolve("kitty.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        val bitmap = Bitmap.makeFromImage(image)
        val typography = typography!!
        val inside = bitmap.getColor((typography.cellWidth * 0.5f).toInt(), (typography.cellHeight * 0.5f).toInt())
        val outside = bitmap.getColor((typography.cellWidth * 6f).toInt(), (typography.cellHeight * 0.5f).toInt())

        assertTrue((inside shr 8 and 0xFF) > 200 && (inside shr 16 and 0xFF) < 60, "Green where the image is: ${inside.toString(16)}")
        assertTrue((outside shr 8 and 0xFF) < 200 || (outside shr 16 and 0xFF) > 60, "And not past it: ${outside.toString(16)}")
    }

    @Test
    fun drawsTheImageOfAUnicodePlaceholderOnItsCells() {
        // 16 by 16 pixels of green, a virtual placement of 2 by 1 cells, and two placeholders (row 0, columns 0 and 1) of it in color 3.
        val pixels = ByteArray(16 * 16 * 4) { if (it % 4 == 1 || it % 4 == 3) 0xFF.toByte() else 0 }
        val base64 = java.util.Base64.getEncoder().encodeToString(pixels)
        val placeholder = """\364\216\273\256\314\205\314\205"""
        val next = """\364\216\273\256"""
        val session = session(
            """printf '\033_Ga=T,U=1,i=3,c=2,r=1,f=32,s=16,v=16,q=2;$base64\033\\'; printf '\033[38;5;3m$placeholder$next\033[0mX'; sleep 30""",
            cols = 40,
            rows = 5,
        )
        val scene = show(session)
        scene.renderUntil("the terminal to fit the scene and show the image") { session.frames.value.cols != 40 && session.frames.value.images.isNotEmpty() }
        scene.settle()

        val image = scene.render(clock)
        File("build/renders").apply { mkdirs() }.resolve("placeholder.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        val bitmap = Bitmap.makeFromImage(image)
        val typography = typography!!
        // Where a missing glyph would be, if the cell were not blank: the middle of the second cell.
        val inside = bitmap.getColor((typography.cellWidth * 1.5f).toInt(), (typography.cellHeight * 0.5f).toInt())
        val outside = bitmap.getColor((typography.cellWidth * 6f).toInt(), (typography.cellHeight * 0.5f).toInt())

        assertTrue((inside shr 8 and 0xFF) > 200 && (inside shr 16 and 0xFF) < 60, "Green where the cells are: ${inside.toString(16)}")
        assertTrue((outside shr 8 and 0xFF) < 200 || (outside shr 16 and 0xFF) > 60, "And not past them: ${outside.toString(16)}")
    }

    @Test
    fun sendsTheKeysThatEditTheLineAsWhatTheLineEditorBinds() {
        org.junit.Assume.assumeTrue("The line editing keys are the ones of macOS", isMac)
        // In raw mode, the program gets exactly the bytes that are sent.
        val session = session("stty raw -echo; echo ready; head -c4 | od -An -tx1")
        val scene = show(session)
        scene.renderUntil("the terminal to fit the scene") { session.frames.value.cols != 10 }
        scene.renderUntil("the program to be ready") { session.frames.value.rows.indices.any { session.frames.value.text(it) == "ready" } }
        scene.settle()

        // Option and Left, then Command and Right, each pressed and released.
        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_LEFT), type = KeyEventType.KeyDown, isAltPressed = true))
        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_LEFT), type = KeyEventType.KeyUp, isAltPressed = true))
        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_RIGHT), type = KeyEventType.KeyDown, isMetaPressed = true))
        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_RIGHT), type = KeyEventType.KeyUp, isMetaPressed = true))
        // The program was not told of the releases: what follows is the fourth byte.
        scene.type('x')

        // ESC b, ^E, x.
        scene.renderUntil("the bytes of the keys") {
            val frame = session.frames.value
            frame.rows.indices.any { frame.text(it).replace(Regex("\\s+"), " ").trim() == "1b 62 05 78" }
        }
    }

    @Test
    fun drawsWhatTheProgramWrites() {
        val session = session("printf 'hello \\033[1;32mgreen\\033[0m \\033[44mon blue\\033[0m\\r\\n\\033[4munderlined\\033[0m\\r\\n> '; sleep 30", cols = 80, rows = 24)
        val scene = show(session)
        scene.renderUntil("the output to be drawn") { session.frames.value.text(1) == "underlined" && session.frames.value.text(2) == ">" }
        scene.settle()

        val image = scene.render(clock)
        File("build/renders").apply { mkdirs() }.resolve("session.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)

        val typography = typography!!
        val bitmap = Bitmap.makeFromImage(image)
        // The cell of "on blue", in the color of the terminal's blue: blue is what dominates it.
        val blue = bitmap.getColor((15.5f * typography.cellWidth).toInt(), 2) and 0xFFFFFF
        assertTrue((blue and 0xFF) > (blue shr 16 and 0xFF) + 60, "The background of 'on blue' is blue, it is ${"%06x".format(blue)}")
    }

    // A program in raw mode that asks for the mouse, then prints what it reads without the escapes, so that what is
    // left is text, in a terminal that fills the scene.
    private fun mouseScene(modes: String, bytes: Int): Pair<ImageComposeScene, TerminalSession> {
        val session = session("""printf '$modes'; stty raw -echo; echo ready; head -c$bytes | tr -d '\033' | od -An -c""", cols = 80, rows = 24)
        val scene = show(session, windowFocused = true)
        scene.renderUntil("the terminal to fit the scene") { session.frames.value.cols != 80 && "ready" in session.frames.value.text(0) }
        scene.renderUntil("the mouse to be asked for") { session.frames.value.mouseTracking }
        scene.settle()
        return scene to session
    }

    private val primary get() = androidx.compose.ui.input.pointer.PointerButton.Primary

    private fun ImageComposeScene.click(position: Offset, shift: Boolean = false) {
        val modifiers = androidx.compose.ui.input.pointer.PointerKeyboardModifiers(isShiftPressed = shift)
        sendPointerEvent(
            PointerEventType.Press, position, keyboardModifiers = modifiers, button = primary,
            buttons = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = true),
        )
        sendPointerEvent(
            PointerEventType.Release, position, keyboardModifiers = modifiers, button = primary,
            buttons = androidx.compose.ui.input.pointer.PointerButtons(),
        )
    }

    private fun TerminalSession.awaitReports(scene: ImageComposeScene, expected: String) {
        scene.renderUntil("the program to have read $expected") { expected in frames.value.rows.indices.joinToString("") { frames.value.text(it) }.replace(Regex("\\s+"), "") }
    }

    // The position, in pixels, of the middle of a cell.
    private fun cellCenter(col: Int, row: Int) = Offset((col + 0.5f) * typography!!.cellWidth, (row + 0.5f) * typography!!.cellHeight)

    @Test
    fun reportsAClickAtTheCellUnderThePointerEvenAtTheLastColumn() {
        // The reports are ESC [ < 0 ; col ; row M, then m: 9 bytes with one digit for the column and 10 with two.
        val (scene, session) = mouseScene("\\033[?1000h\\033[?1006h", bytes = 2 * 10)
        val cols = session.frames.value.cols

        // The last column, where the size of a cell that is rounded would be a few cells off.
        scene.click(cellCenter(cols - 1, 1))

        session.awaitReports(scene, "[<0;$cols;2M[<0;$cols;2m")
    }

    @Test
    fun aClickInTheLastColumnIsTheProgramsWhenThereIsHistory() {
        // With history the scrollbar has its strip along the right edge, faded out: a program that asked for the mouse still gets the clicks there.
        val session = session("""seq 1 200; printf '\033[?1000h\033[?1006h'; stty raw -echo; echo ready; head -c20 | tr -d '\033' | od -An -c""", cols = 80, rows = 24)
        val scene = show(session, windowFocused = true)
        scene.renderUntil("the program to be ready, with history") {
            val frame = session.frames.value
            frame.cols != 80 && frame.mouseTracking && frame.scrollbar != null && frame.rows.indices.any { "ready" in frame.text(it) }
        }
        scene.settle()
        val cols = session.frames.value.cols

        scene.click(cellCenter(cols - 1, 1))

        session.awaitReports(scene, "[<0;$cols;2M[<0;$cols;2m")
    }

    @Test
    fun shiftSwallowsAClickWithItsRelease() {
        val (scene, session) = mouseScene("\\033[?1000h\\033[?1006h", bytes = 2 * 9)

        scene.click(cellCenter(4, 2), shift = true)
        scene.click(cellCenter(0, 0))

        // Only the click without Shift is read: it is the first thing that the program got.
        session.awaitReports(scene, "[<0;1;1M[<0;1;1m")
        assertTrue(";5;3" !in session.frames.value.rows.indices.joinToString("") { session.frames.value.text(it) }.replace(Regex("\\s+"), ""))
    }

    @Test
    fun reportsTheWheelAtTheCellUnderThePointer() {
        val (scene, session) = mouseScene("\\033[?1000h\\033[?1006h", bytes = 2 * 10)

        scene.sendPointerEvent(PointerEventType.Scroll, cellCenter(2, 1), scrollDelta = Offset(0f, 1f))
        scene.sendPointerEvent(PointerEventType.Scroll, cellCenter(2, 1), scrollDelta = Offset(0f, -1f))

        session.awaitReports(scene, "[<65;3;2M[<64;3;2M")
    }

    @Test
    fun reportsHoveringOnlyToAProgramThatAskedForAllMotion() {
        val (scene, session) = mouseScene("\\033[?1003h\\033[?1006h", bytes = 20)

        // The first event of a pointer that comes in is its entering, which is not told: the ones after it are.
        scene.sendPointerEvent(PointerEventType.Move, cellCenter(5, 3))
        scene.sendPointerEvent(PointerEventType.Move, cellCenter(6, 3))
        scene.sendPointerEvent(PointerEventType.Move, cellCenter(7, 3))

        session.awaitReports(scene, "[<35;7;4M[<35;8;4M")
    }

    @Test
    fun doesNotReportHoveringToAProgramThatDidNotAskForIt() {
        val (scene, session) = mouseScene("\\033[?1000h\\033[?1006h", bytes = 9)

        scene.sendPointerEvent(PointerEventType.Move, cellCenter(5, 3))
        scene.sendPointerEvent(PointerEventType.Move, cellCenter(6, 3))
        scene.click(cellCenter(0, 0))

        // The click is the first thing that was read.
        session.awaitReports(scene, "[<0;1;1M")
    }

    @Test
    fun sendsNothingToAProgramThatDidNotAskForTheMouse() {
        val session = session("stty raw -echo; echo ready; head -c1 | od -An -c", cols = 80, rows = 24)
        val scene = show(session, windowFocused = true)
        scene.renderUntil("the terminal to fit the scene") { session.frames.value.cols != 80 && "ready" in session.frames.value.text(0) }
        scene.settle()

        scene.click(cellCenter(3, 2))
        scene.sendPointerEvent(PointerEventType.Scroll, cellCenter(2, 1), scrollDelta = Offset(0f, 1f))
        session.sendKey(app.katty.terminal.KeyInput(app.katty.terminal.TerminalKey.ENTER))

        // The first byte that the program read is the Enter.
        scene.renderUntil("the Enter to be read") { "\\r" in session.frames.value.rows.indices.joinToString("") { session.frames.value.text(it) } }
    }

    private class FakeClipboard : androidx.compose.ui.platform.Clipboard {
        val copied = java.util.concurrent.CopyOnWriteArrayList<String>()

        // The HTML that came with the text, when the copy offered it.
        val copiedHtml = java.util.concurrent.CopyOnWriteArrayList<String>()

        // What the user copied somewhere else, which a paste reads.
        var content: String? = null

        override suspend fun getClipEntry(): androidx.compose.ui.platform.ClipEntry? =
            content?.let { androidx.compose.ui.platform.ClipEntry(java.awt.datatransfer.StringSelection(it)) }

        override suspend fun setClipEntry(clipEntry: androidx.compose.ui.platform.ClipEntry?) {
            val transferable = clipEntry?.nativeClipEntry as java.awt.datatransfer.Transferable
            if (transferable.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.allHtmlFlavor)) {
                copiedHtml += transferable.getTransferData(java.awt.datatransfer.DataFlavor.allHtmlFlavor) as String
            }
            copied += transferable.getTransferData(java.awt.datatransfer.DataFlavor.stringFlavor) as String
        }
    }

    private val clipboard = FakeClipboard()

    // A terminal that fills the scene, with what the program printed on it, and a clipboard that is not the system's.
    private fun selectionScene(
        script: String,
        primarySelection: TerminalPrimarySelection? = null,
        copyOnSelect: Boolean = false,
        copyRichText: Boolean = false,
        confirmPaste: (suspend (String) -> Boolean)? = null,
    ): Pair<ImageComposeScene, TerminalSession> {
        val session = session(script, cols = 80, rows = 24)
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            CompositionLocalProvider(
                LocalWindowInfo provides object : WindowInfo { override val isWindowFocused = true },
                androidx.compose.ui.platform.LocalClipboard provides clipboard,
            ) {
                if (primarySelection == null) {
                    Terminal(session, Modifier.fillMaxSize(), copyOnSelect = copyOnSelect, copyRichText = copyRichText, confirmPaste = confirmPaste)
                } else {
                    Terminal(
                        session, Modifier.fillMaxSize(), primarySelection = primarySelection, copyOnSelect = copyOnSelect, copyRichText = copyRichText,
                        confirmPaste = confirmPaste,
                    )
                }
            }
        }.also { scenes += it }
        scene.renderUntil("the terminal to fit the scene and show the text") { session.frames.value.cols != 80 && session.frames.value.text(0).startsWith("hello world") }
        scene.settle()
        return scene to session
    }

    // A position in cells, in pixels.
    private fun at(column: Float, row: Float) = Offset(column * typography!!.cellWidth, row * typography!!.cellHeight)

    private fun ImageComposeScene.drag(
        from: Offset, to: Offset,
        shift: Boolean = false, alt: Boolean = false, meta: Boolean = false,
    ) {
        val modifiers = androidx.compose.ui.input.pointer.PointerKeyboardModifiers(isShiftPressed = shift, isAltPressed = alt, isMetaPressed = meta)
        val down = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = true)
        sendPointerEvent(PointerEventType.Move, from, keyboardModifiers = modifiers)
        sendPointerEvent(PointerEventType.Press, from, keyboardModifiers = modifiers, button = primary, buttons = down)
        sendPointerEvent(PointerEventType.Move, to, keyboardModifiers = modifiers, buttons = down)
        sendPointerEvent(PointerEventType.Release, to, keyboardModifiers = modifiers, button = primary, buttons = androidx.compose.ui.input.pointer.PointerButtons())
    }

    // The keys that copy and that paste on this system: Command, or Control and Shift.
    private fun ImageComposeScene.shortcut(code: Int) {
        val mac = isMac
        sendKeyEvent(KeyEvent(key = Key(code), type = KeyEventType.KeyDown, isMetaPressed = mac, isCtrlPressed = !mac, isShiftPressed = !mac))
        sendKeyEvent(KeyEvent(key = Key(code), type = KeyEventType.KeyUp, isMetaPressed = mac, isCtrlPressed = !mac, isShiftPressed = !mac))
    }

    private fun ImageComposeScene.copyShortcut() = shortcut(AwtKeyEvent.VK_C)

    private fun ImageComposeScene.pasteShortcut() = shortcut(AwtKeyEvent.VK_V)

    // Copies what is selected, and waits for it to be on the clipboard.
    private fun ImageComposeScene.awaitCopied(expected: String) {
        copyShortcut()
        renderUntil("$expected to be copied") { expected in clipboard.copied }
    }

    private fun ImageComposeScene.middlePress(position: Offset, shift: Boolean = false) {
        val modifiers = androidx.compose.ui.input.pointer.PointerKeyboardModifiers(isShiftPressed = shift)
        sendPointerEvent(
            PointerEventType.Press, position, keyboardModifiers = modifiers, button = androidx.compose.ui.input.pointer.PointerButton.Tertiary,
            buttons = androidx.compose.ui.input.pointer.PointerButtons(isTertiaryPressed = true),
        )
        sendPointerEvent(
            PointerEventType.Release, position, keyboardModifiers = modifiers, button = androidx.compose.ui.input.pointer.PointerButton.Tertiary,
            buttons = androidx.compose.ui.input.pointer.PointerButtons(),
        )
    }

    private fun TerminalSession.selected() = frames.value.selection

    @Test
    fun selectsWhatIsDraggedOverAndCopiesItWithTheShortcut() {
        val (scene, session) = selectionScene("printf 'hello world'; sleep 30")

        scene.drag(at(0.2f, 0.5f), at(4.7f, 0.5f))

        scene.awaitCopied("hello")
        scene.renderUntil("the selection to be shown") { session.selected().isNotEmpty() }
        assertEquals(0..4, session.selected()[0])
    }

    @Test
    fun copiesWhatIsSelectedAsSoonAsItIsWhenAskedTo() {
        val (scene, session) = selectionScene("printf 'hello world'; sleep 30", copyOnSelect = true)

        scene.drag(at(0.2f, 0.5f), at(4.7f, 0.5f))

        scene.renderUntil("hello to be copied without the shortcut") { "hello" in clipboard.copied }
        assertEquals(0..4, session.selected().let { scene.renderUntil("the selection to be shown") { session.selected().isNotEmpty() }; session.selected()[0] })
    }

    @Test
    fun aCopyOffersTheStylesAsHtmlWhenAskedToAndTheTextAlways() {
        val (scene, _) = selectionScene("printf 'hello \\033[31mworld'; sleep 30", copyRichText = true)

        scene.drag(at(0.2f, 0.5f), at(10.7f, 0.5f))
        scene.awaitCopied("hello world")

        scene.renderUntil("the HTML to be copied") { clipboard.copiedHtml.isNotEmpty() }
        val html = clipboard.copiedHtml.last()
        assertTrue("world" in html && "<" in html, "It is HTML: $html")
        assertTrue("hello world" !in html || "<" in html)
    }

    @Test
    fun theHtmlOfACopyHasTheMarkupThatTheProgramWroteAsText() {
        // After the text that the scene waits for: the tags are columns 12 to 19.
        val (scene, _) = selectionScene("printf 'hello world <i>x</i>'; sleep 30", copyRichText = true)

        scene.drag(at(12.2f, 0.5f), at(19.7f, 0.5f))
        scene.awaitCopied("<i>x</i>")

        scene.renderUntil("the HTML to be copied") { clipboard.copiedHtml.isNotEmpty() }
        val html = clipboard.copiedHtml.last()
        assertTrue("&lt;i&gt;x&lt;/i&gt;" in html, "The program's tags are text: $html")
        assertTrue("<i>" !in html, "The program's tags are not markup: $html")
    }

    @Test
    fun aCopyIsOnlyTextWhenHtmlIsNotAskedFor() {
        val (scene, _) = selectionScene("printf 'hello world'; sleep 30")

        scene.drag(at(0.2f, 0.5f), at(4.7f, 0.5f))
        scene.awaitCopied("hello")

        assertEquals(emptyList(), clipboard.copiedHtml.toList())
    }

    @Test
    fun shiftAndAnArrowExtendTheSelectionAndAreNotTheProgramsWhileThereIsOne() {
        val (scene, session) = selectionScene("printf 'hello world'; sleep 30")
        scene.drag(at(0.2f, 0.5f), at(4.7f, 0.5f))
        scene.renderUntil("the selection to be shown") { session.selected().isNotEmpty() }
        assertEquals(0..4, session.selected()[0])
        // The composable has the frame that has it.
        scene.settle()

        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_RIGHT), type = KeyEventType.KeyDown, isShiftPressed = true))
        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_RIGHT), type = KeyEventType.KeyUp, isShiftPressed = true))

        scene.renderUntil("the selection to grow") { session.selected().getOrNull(0)?.let { it.last > 4 } == true }
        assertEquals(0, session.selected()[0]!!.first)
        assertTrue(session.selectedText()!!.startsWith("hello"))
    }

    @Test
    fun shiftAndAnArrowAreTheProgramsWhenNothingIsSelected() {
        val session = session("stty raw -echo; echo ready; head -c6 | od -An -c", cols = 80, rows = 5)
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            CompositionLocalProvider(LocalWindowInfo provides object : WindowInfo { override val isWindowFocused = true }) {
                Terminal(session, Modifier.fillMaxSize())
            }
        }.also { scenes += it }
        scene.renderUntil("the program to be ready") { session.frames.value.text(0).startsWith("ready") }
        scene.settle()

        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_RIGHT), type = KeyEventType.KeyDown, isShiftPressed = true))
        scene.sendKeyEvent(KeyEvent(key = Key(AwtKeyEvent.VK_RIGHT), type = KeyEventType.KeyUp, isShiftPressed = true))

        // CSI 1 ; 2 C: Shift is the modifier 2. Six bytes with the end of line the program waits for to end its read.
        scene.renderUntil("the key to reach the program") { session.frames.value.rows.indices.any { session.frames.value.text(it).contains("[   1   ;   2   C") || session.frames.value.text(it).replace(" ", "").contains("[1;2C") } }
    }

    @Test
    fun selectingDoesNotCopy() {
        val (scene, session) = selectionScene("printf 'hello world'; sleep 30")

        scene.drag(at(0.2f, 0.5f), at(4.7f, 0.5f))
        scene.renderUntil("the selection to be shown") { session.selected().isNotEmpty() }
        scene.settle()

        assertEquals(emptyList(), clipboard.copied.toList(), "The clipboard is the user's: selecting does not touch it")
    }

    @Test
    fun theCopyShortcutWithNothingSelectedCopiesNothing() {
        val (scene, session) = selectionScene("printf 'hello world'; sleep 30")

        scene.copyShortcut()
        scene.settle()

        assertEquals(emptyList(), clipboard.copied.toList())
    }

    @Test
    fun selectsAWordWithADoubleClick() {
        val (scene, session) = selectionScene("printf 'hello world'; sleep 30")
        val down = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = true)

        repeat(2) {
            scene.sendPointerEvent(PointerEventType.Press, at(7.5f, 0.5f), button = primary, buttons = down)
            scene.sendPointerEvent(PointerEventType.Release, at(7.5f, 0.5f), button = primary, buttons = androidx.compose.ui.input.pointer.PointerButtons())
        }

        scene.awaitCopied("world")
        assertEquals(6..10, session.selected().let { scene.renderUntil("the selection to be shown") { session.selected().isNotEmpty() }; session.selected()[0] })
    }

    @Test
    fun aClickUnselectsAndCopiesNothing() {
        val (scene, session) = selectionScene("printf 'hello world'; sleep 30")
        scene.drag(at(0.2f, 0.5f), at(4.7f, 0.5f))
        scene.awaitCopied("hello")
        val copies = clipboard.copied.size

        scene.click(at(2.5f, 2.5f))

        scene.renderUntil("the selection to go") { session.selected().isEmpty() }
        scene.copyShortcut()
        scene.settle()
        assertEquals(copies, clipboard.copied.size, "Nothing is selected: nothing is copied")
    }

    @Test
    fun optionAndCommandSelectABlock() {
        val (scene, session) = selectionScene("printf 'hello world\\r\\nsecond line'; sleep 30")

        scene.drag(at(2.2f, 0.5f), at(4.7f, 1.5f), alt = true, meta = true)

        scene.awaitCopied("llo\ncon")
    }

    @Test
    fun aProgramThatHasTheMouseKeepsItsClicksAndShiftSelects() {
        val (scene, session) = selectionScene(
            """printf '\033[?1000h\033[?1006h'; printf 'hello world'; stty raw -echo; head -c10 | tr -d '\033' | od -An -c""",
        )
        scene.renderUntil("the mouse to be asked for") { session.frames.value.mouseTracking }

        // Without Shift the program gets the drag, and nothing is selected.
        scene.drag(at(0.2f, 5.5f), at(4.7f, 5.5f))
        session.awaitReports(scene, "[<0;1;6M")
        assertEquals(emptyList(), session.selected())
        assertEquals(emptyList(), clipboard.copied.toList())

        // With Shift the terminal selects, and the shortcut copies.
        scene.drag(at(0.2f, 0.5f), at(4.7f, 0.5f), shift = true)
        scene.awaitCopied("hello")
        assertEquals(0..4, session.selected().let { scene.renderUntil("the selection to be shown") { session.selected().isNotEmpty() }; session.selected()[0] })
    }

    @Test
    fun theProgramIsToldNothingOfWhatIsSelectedWithShift() {
        val (scene, session) = selectionScene(
            """printf '\033[?1000h\033[?1006h'; printf 'hello world'; stty raw -echo; head -c1 | od -An -c""",
        )
        scene.renderUntil("the mouse to be asked for") { session.frames.value.mouseTracking }

        scene.drag(at(0.2f, 0.5f), at(4.7f, 0.5f), shift = true)
        scene.awaitCopied("hello")
        session.sendKey(app.katty.terminal.KeyInput(app.katty.terminal.TerminalKey.ENTER))

        // The first byte that the program read is the Enter: it was not told about the selection.
        scene.renderUntil("the Enter to be read") { "\\r" in session.frames.value.rows.indices.joinToString("") { session.frames.value.text(it) } }
    }

    // 200 lines in a terminal that fills the scene: most of them are history.
    private fun historyScene(prefix: String = "", suffix: String = "sleep 30"): Pair<ImageComposeScene, TerminalSession> {
        val session = session("${prefix}seq 1 200; $suffix", cols = 80, rows = 24)
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            CompositionLocalProvider(
                LocalWindowInfo provides object : WindowInfo { override val isWindowFocused = true },
                androidx.compose.ui.platform.LocalClipboard provides clipboard,
            ) {
                Terminal(session, Modifier.fillMaxSize())
            }
        }.also { scenes += it }
        scene.renderUntil("the terminal to fit the scene and show the end of the history") {
            val frame = session.frames.value
            frame.cols != 80 && frame.scrollbar != null && frame.rows.indices.any { frame.text(it) == "200" }
        }
        scene.settle()
        return scene to session
    }

    private fun TerminalFrame.firstNumber() = text(0).toInt()

    private fun ImageComposeScene.wheel(notches: Float, at: Offset = Offset(100f, 100f)) =
        sendPointerEvent(PointerEventType.Scroll, at, scrollDelta = Offset(0f, notches))

    @Test
    fun theWheelScrollsTheHistory() {
        val (scene, session) = historyScene()
        val bottom = session.frames.value

        scene.wheel(-1f)

        scene.renderUntil("the history to scroll three rows") { session.frames.value.let { it.scrollbar!!.offset == bottom.scrollbar!!.offset - 3 } }
        assertEquals(bottom.firstNumber() - 3, session.frames.value.firstNumber())
    }

    // A click of a mouse wheel as macOS gives it when it is slow: 0.1 of a notch, with a rotation of 1.
    private fun ImageComposeScene.slowWheelClick(timeMs: Long) {
        val awt = java.awt.event.MouseWheelEvent(javax.swing.JPanel(), java.awt.event.MouseEvent.MOUSE_WHEEL, timeMs, 0, 100, 100, 100, 100, 0, false, java.awt.event.MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, -1, -0.1)
        sendPointerEvent(PointerEventType.Scroll, Offset(100f, 100f), scrollDelta = Offset(0f, -0.1f), timeMillis = timeMs, nativeEvent = awt)
    }

    @Test
    fun eachSlowClickOfAMouseWheelScrollsANotch() {
        val (scene, session) = historyScene()
        val bottom = session.frames.value

        // Three clicks, a third of a second apart.
        scene.slowWheelClick(0)
        scene.slowWheelClick(300)
        scene.slowWheelClick(600)

        scene.renderUntil("three notches of three rows") { session.frames.value.scrollbar!!.offset == bottom.scrollbar!!.offset - 9 }
    }

    @Test
    fun fractionsOfANotchThatAreNotClicksAreAddedUpAsBefore() {
        val (scene, session) = historyScene()
        val bottom = session.frames.value

        // A trackpad: no rotation. Three of 0.1 are 0.9 of a row.
        repeat(3) { scene.sendPointerEvent(PointerEventType.Scroll, Offset(100f, 100f), scrollDelta = Offset(0f, -0.1f), timeMillis = it * 300L) }
        scene.settle()
        assertEquals(bottom.scrollbar!!.offset, session.frames.value.scrollbar!!.offset)

        // And the fourth makes a row.
        scene.sendPointerEvent(PointerEventType.Scroll, Offset(100f, 100f), scrollDelta = Offset(0f, -0.1f), timeMillis = 900)
        scene.renderUntil("a row") { session.frames.value.scrollbar!!.offset == bottom.scrollbar!!.offset - 1 }
    }

    @Test
    fun theWheelIsTheProgramsWhenItAskedForTheMouse() {
        val (scene, session) = historyScene(
            prefix = """printf '\033[?1000h\033[?1006h'; """,
            suffix = """stty raw -echo; echo ready; head -c10 | tr -d '\033' | od -An -c""",
        )
        // The mouse is asked for before the history is printed, so it is asked for before the program makes the terminal raw: a report sent
        // in between is read by the line discipline (on Windows, by the console's line input). The wheel waits for the program to say it is
        // raw, as the other tests of the mouse do. It failed once on CI's x64 without it; that this was the cause was not seen.
        scene.renderUntil("the mouse to be asked for, and the program to be ready") {
            val frame = session.frames.value
            frame.mouseTracking && frame.rows.indices.any { "ready" in frame.text(it) }
        }

        scene.wheel(-1f, at(2.5f, 1.5f))

        session.awaitReports(scene, "[<64;3;2M")
        // The history did not scroll: the screen is still at the bottom, where what the program printed is.
        assertTrue(session.frames.value.scrollbar!!.atBottom)
    }

    private fun ImageComposeScene.shiftKey(code: Int) {
        sendKeyEvent(KeyEvent(key = Key(code), type = KeyEventType.KeyDown, isShiftPressed = true))
        sendKeyEvent(KeyEvent(key = Key(code), type = KeyEventType.KeyUp, isShiftPressed = true))
    }

    @Test
    fun shiftAndPageUpScrollsAPageAndTheProgramIsToldNothing() {
        val (scene, session) = historyScene(suffix = "stty raw -echo; head -c1 | od -An -c")
        val bottom = session.frames.value

        scene.shiftKey(AwtKeyEvent.VK_PAGE_UP)

        val rows = bottom.rows.size
        scene.renderUntil("a page up") { session.frames.value.scrollbar!!.offset == bottom.scrollbar!!.offset - (rows - 1) }
        // The first byte that the program reads is the Enter: it was not told about the page up.
        session.sendKey(app.katty.terminal.KeyInput(app.katty.terminal.TerminalKey.ENTER))
        scene.renderUntil("the Enter to be read") { "\\r" in session.frames.value.rows.indices.joinToString("") { session.frames.value.text(it) } }
    }

    @Test
    fun shiftAndHomeAndEndGoToTheTopAndTheBottom() {
        val (scene, session) = historyScene()

        scene.shiftKey(AwtKeyEvent.VK_HOME)
        scene.renderUntil("the top") { session.frames.value.scrollbar!!.offset == 0L }
        assertEquals(1, session.frames.value.firstNumber())

        scene.shiftKey(AwtKeyEvent.VK_END)
        scene.renderUntil("the bottom") { session.frames.value.scrollbar!!.atBottom }
    }

    private val strip get() = Offset(WIDTH - 5f, 0f).x

    private fun geometry(frame: TerminalFrame) = ScrollbarGeometry(HEIGHT.toFloat(), frame.scrollbar!!, SCROLLBAR_MIN_THUMB_HEIGHT.value)

    private fun ImageComposeScene.press(position: Offset) = sendPointerEvent(
        PointerEventType.Press, position, button = primary,
        buttons = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = true),
    )

    private fun ImageComposeScene.move(position: Offset, held: Boolean) = sendPointerEvent(
        PointerEventType.Move, position,
        buttons = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = held),
    )

    private fun ImageComposeScene.release(position: Offset) = sendPointerEvent(
        PointerEventType.Release, position, button = primary, buttons = androidx.compose.ui.input.pointer.PointerButtons(),
    )

    // Two commands that a shell with the integration would have run, and the prompt that waits for the next.
    private fun markedScene(
        commandMarks: Boolean = true,
        onMenu: ((TerminalCommandMarkMenu) -> Unit)? = null,
        tooltip: androidx.compose.runtime.State<Boolean> = mutableStateOf(true),
    ): Pair<ImageComposeScene, TerminalSession> {
        val session = session(
            """printf '\033]133;A\007$ ls\r\n\033]133;B\007\033]133;C\007one\r\n\033]133;D;0\007""" +
                """\033]133;A\007$ false\r\n\033]133;B\007\033]133;C\007two\r\n\033]133;D;1\007\033]133;A\007$ '; sleep 30""",
        )
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            Terminal(
                session, Modifier.fillMaxSize(), padding = androidx.compose.foundation.layout.PaddingValues(start = 12.dp, top = 6.dp),
                commandMarks = commandMarks, onCommandMarkMenu = onMenu, commandMarkTooltip = tooltip.value,
            )
        }.also { scenes += it }
        scene.renderUntil("the commands") { session.frames.value.cols != 10 && session.frames.value.commandMarks.count { it.finishedAt != null } == 2 }
        return scene to session
    }

    // The middle of the gutter (5 dp wide, at the left), on the row of the cell.
    private fun marginAt(row: Int) = Offset(3f, 6f + (row + 0.5f) * typography!!.cellHeight)

    @Test
    fun aClickAnywhereOnTheBarOfACommandSelectsItsOutput() {
        // Rows: "$ ls", "one", "$ false", "two", and the next prompt. The bars are rows 0 and 1, and 2 and 3.
        val (scene, session) = markedScene()

        // The first event is the one that enters the terminal.
        scene.move(marginAt(1) + Offset(0f, 1f), held = false)
        scene.move(marginAt(1), held = false)
        scene.renderFor(100)
        // On the row of the output, not on the prompt's.
        scene.click(marginAt(1))
        scene.renderUntil("the output of the first command to be selected") { session.selectedText() == "one" }

        scene.click(marginAt(2))
        scene.renderUntil("the output of the second command to be selected") { session.selectedText() == "two" }
    }

    // A command whose output is 60 rows long: its prompt is above the viewport when the end is shown, and again in view at the top of the history.
    private fun longCommandScene(): Pair<ImageComposeScene, TerminalSession> {
        val session = session(
            """printf '\033]133;A\007$ \033]133;B\007make test\r\n\033]133;C\007'; seq 1 60; printf '\033]133;D;0\007\033]133;A\007$ \033]133;B\007'; sleep 30""",
            cols = 80, rows = 24,
        )
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            CompositionLocalProvider(LocalWindowInfo provides object : WindowInfo { override val isWindowFocused = true }) {
                Terminal(session, Modifier.fillMaxSize(), commandMarks = true)
            }
        }.also { scenes += it }
        scene.renderUntil("the end of the output") {
            val frame = session.frames.value
            frame.cols != 80 && frame.scrollbar != null && frame.rows.indices.any { frame.text(it) == "60" }
        }
        scene.settle()
        return scene to session
    }

    @Test
    fun aClickOnTheLineOfTheCommandGoesBackToWhereItStarts() {
        val (scene, session) = longCommandScene()
        scene.wheel(-3f)
        scene.renderUntil("the history to be scrolled back") { session.frames.value.let { it.scrollbar?.atBottom == false && it.commandMarks.any { mark -> mark.startsAbove && mark.top == 0 } } }
        // The scene draws the frame that the session has made.
        scene.settle()
        val before = session.frames.value
        assertTrue("make test" !in before.text(0), "The prompt is above: ${before.text(0)}")
        val startRow = before.commandMarks.first { it.startsAbove }.startRow
        assertTrue(stickyCommand(before) != null, "The line is known: ${before.commandMarks}, ${before.scrollbar}")

        // The first row of the grid, which is after the gutter.
        scene.move(Offset(40f, 3f), held = false)
        scene.move(Offset(41f, 4f), held = false)
        scene.click(Offset(41f, 4f))

        scene.renderUntil("the history to be at the start of the command") { session.frames.value.scrollbar?.offset == startRow }
        assertTrue("make test" in session.frames.value.text(0), "The prompt is at the top: ${session.frames.value.text(0)}")
    }

    // A right press on a bar is the host's, for that command, and selects nothing until the host's menu asks; one on a row with no bar is nobody's.
    @Test
    fun aRightPressOnTheBarOfACommandGivesItToTheHost() {
        val menus = mutableListOf<TerminalCommandMarkMenu>()
        val (scene, session) = markedScene(onMenu = { menus += it })
        val right = androidx.compose.ui.input.pointer.PointerButton.Secondary
        fun rightClick(position: Offset) {
            scene.move(position + Offset(0f, 1f), held = false)
            scene.move(position, held = false)
            // The composition has the frame with both marks.
            scene.renderFor(100)
            scene.sendPointerEvent(PointerEventType.Press, position, button = right, buttons = androidx.compose.ui.input.pointer.PointerButtons(isSecondaryPressed = true))
            scene.sendPointerEvent(PointerEventType.Release, position, button = right, buttons = androidx.compose.ui.input.pointer.PointerButtons())
            scene.renderFor(100)
        }

        // The second command, which failed: its output row.
        rightClick(marginAt(3))
        assertEquals(1, menus.size)
        val menu = menus.single()
        val at = menu.position
        assertEquals(TerminalCommandOutcome.FAILED, menu.mark.outcome)
        assertEquals(2..3, menu.mark.top..menu.mark.bottom, "The bar of the second command")
        // In the grid's pixels, as the terminal's own menu: left of it, on the row.
        assertTrue(at.x < 0f && at.y > 3 * typography!!.cellHeight && at.y < 4 * typography!!.cellHeight, "$at")
        assertEquals(null, session.selectedText(), "A right press selects nothing")

        // The item of the menu that selects the output does what a click on the bar does.
        menu.selectOutput()
        scene.renderUntil("the output of the second command to be selected") { session.selectedText() == "two" }

        rightClick(marginAt(4))
        assertEquals(1, menus.size, "No bar on the row of the prompt that waits")
    }

    // The tooltip of a bar is drawn in the terminal's colors the other way round: a block of its foreground. The host hides it while the menu of a
    // bar is open, which it would cover.
    @Test
    fun theHostCanHideTheTooltipOfTheBars() {
        val tooltip = mutableStateOf(true)
        val (scene, session) = markedScene(tooltip = tooltip)
        val foreground = session.frames.value.foreground.rgb
        fun foregroundPixels(): Int {
            val image = Bitmap.makeFromImage(scene.render(clock.also { clock += 16_000_000 }))
            return (0 until WIDTH).sumOf { x -> (0 until HEIGHT).count { y -> image.getColor(x, y) and 0xFFFFFF == foreground } }
        }
        scene.renderFor(100)
        val without = foregroundPixels()

        scene.move(marginAt(3) + Offset(0f, 1f), held = false)
        scene.move(marginAt(3), held = false)
        scene.renderFor(100)
        val shown = foregroundPixels()
        assertTrue(shown > without + 1_000, "The tooltip is shown: $without pixels of the foreground without it, $shown with it")

        tooltip.value = false
        scene.renderFor(100)
        val hidden = foregroundPixels()
        assertTrue(hidden < without + 100, "The tooltip is hidden: $without pixels of the foreground without it, $hidden now")

        tooltip.value = true
        scene.renderFor(100)
        assertTrue(foregroundPixels() > without + 1_000, "And shown again when the host says so")
    }

    @Test
    fun aClickInTheGutterOnARowWithNoBarDoesNothing() {
        val (scene, session) = markedScene()

        // The row of the prompt that waits for a command.
        scene.move(marginAt(4) + Offset(0f, 1f), held = false)
        scene.click(marginAt(4))
        scene.renderFor(100)

        assertEquals(null, session.selectedText())
    }

    @Test
    fun aProgramOnTheAlternateScreenHasTheRoomThatItHadWithoutTheMarks() {
        val session = session("printf '\\033[?1049hvim'; sleep 30")
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            Terminal(session, Modifier.fillMaxSize(), padding = androidx.compose.foundation.layout.PaddingValues(start = 12.dp, top = 6.dp), commandMarks = true)
        }.also { scenes += it }
        scene.renderUntil("the alternate screen") { session.frames.value.alternateScreen && session.frames.value.cols != 10 }

        // The grid starts where the host's padding says, with no gutter: its columns are those of the width that is left of 12 dp.
        // The terminal may have been given the size with the gutter first, before the program took the alternate screen: the gutter
        // going is another resize, which a frame on the alternate screen can come before.
        val columns = ((WIDTH - 12) / typography!!.cellWidth).toInt()
        scene.renderUntil("$columns columns, with no gutter (${session.frames.value.cols} now)") { session.frames.value.cols == columns }
        scene.renderFor(200)
        assertEquals(columns, session.frames.value.cols, "And it stays so")
    }

    @Test
    fun theGutterOfTheMarksPushesTheGridRightByItsWidthAndNotTheOtherWay() {
        val (_, session) = markedScene()
        val (_, without) = markedScene(commandMarks = false)

        // 5 dp at 1 pixel to the dp: the grid has as many columns, or one less when the width takes a part of a column.
        assertTrue(session.frames.value.cols in (without.frames.value.cols - 1)..without.frames.value.cols)
    }

    @Test
    fun theMarksAreNotThereUnlessTheHostAsksForThem() {
        val (scene, session) = markedScene(commandMarks = false)

        scene.move(marginAt(0) + Offset(0f, 1f), held = false)
        scene.click(marginAt(0))
        scene.renderFor(100)

        assertEquals(null, session.selectedText())
    }

    @Test
    fun draggingTheThumbOfTheScrollbarScrollsTheHistory() {
        val (scene, session) = historyScene()
        val frame = session.frames.value
        val geometry = geometry(frame)
        val middle = geometry.thumbTop + geometry.thumbHeight / 2

        // The pointer comes over the strip (the first event is the one that enters the terminal), which shows the scrollbar.
        scene.move(Offset(strip, middle + 1), held = false)
        scene.move(Offset(strip, middle), held = false)
        scene.press(Offset(strip, middle))
        scene.move(Offset(strip, 100f), held = true)
        scene.release(Offset(strip, 100f))

        // The thumb was grabbed in its middle: its middle is where the pointer went.
        val expected = geometry.rowAt(100f - geometry.thumbHeight / 2)
        scene.renderUntil("the history to follow the thumb") { session.frames.value.scrollbar!!.offset == expected }
    }

    @Test
    fun aPressOnTheTrackOfTheScrollbarPutsTheThumbThere() {
        val (scene, session) = historyScene()
        val geometry = geometry(session.frames.value)

        // The pointer comes over the strip (the first event is the one that enters the terminal), which shows the scrollbar.
        scene.move(Offset(strip, 51f), held = false)
        scene.move(Offset(strip, 50f), held = false)
        scene.press(Offset(strip, 50f))
        scene.release(Offset(strip, 50f))

        val expected = geometry.rowAt(50f - geometry.thumbHeight / 2)
        scene.renderUntil("the history to jump") { session.frames.value.scrollbar!!.offset == expected }
    }

    @Test
    fun aSelectionDraggedPastTheBottomScrollsTheHistoryAndSelectsWhatComesIn() {
        val (scene, session) = historyScene()
        scene.wheel(-10f)
        scene.renderUntil("the history to scroll") { !session.frames.value.scrollbar!!.atBottom }
        val start = session.frames.value
        val primaryDown = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = true)

        scene.sendPointerEvent(PointerEventType.Move, at(0.2f, 1.5f))
        scene.press(at(0.2f, 1.5f))
        // Below the terminal, with the button held: the history scrolls on its own.
        scene.sendPointerEvent(PointerEventType.Move, Offset(30f, HEIGHT + 40f), buttons = primaryDown)
        scene.renderUntil("the history to autoscroll") { session.frames.value.scrollbar!!.offset >= start.scrollbar!!.offset + 3 }
        scene.release(Offset(30f, HEIGHT + 40f))

        // What came in is selected: more lines than the screen has.
        scene.copyShortcut()
        scene.renderUntil("the selection to be copied") { clipboard.copied.isNotEmpty() }
        val rows = start.rows.size
        assertTrue(clipboard.copied.last().lines().size > rows - 1, "The selection is ${clipboard.copied.last().lines().size} lines")
    }

    @Test
    fun aSelectionThatAutoscrollsStopsWhenItsTerminalLeavesThePane() {
        val first = session("seq 1 200; sleep 30", cols = 80, rows = 24)
        val second = session("sleep 30", cols = 80, rows = 24)
        val shown = androidx.compose.runtime.mutableStateOf(first)
        val scene = ImageComposeScene(width = WIDTH, height = HEIGHT, density = Density(1f)) {
            typography = rememberTerminalTypography(androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            CompositionLocalProvider(LocalWindowInfo provides object : WindowInfo { override val isWindowFocused = true }) {
                Terminal(shown.value, Modifier.fillMaxSize())
            }
        }.also { scenes += it }
        scene.renderUntil("the history to be there") { first.frames.value.cols != 80 && first.frames.value.scrollbar != null }
        val primaryDown = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = true)
        val start = first.frames.value.scrollbar!!.offset

        // A drag that selects, past the top, held there: the history scrolls up on its own.
        scene.sendPointerEvent(PointerEventType.Move, at(0.2f, 5.5f))
        scene.press(at(0.2f, 5.5f))
        scene.sendPointerEvent(PointerEventType.Move, Offset(30f, -40f), buttons = primaryDown)
        scene.renderUntil("the history to autoscroll") { first.frames.value.scrollbar!!.offset <= start - 3 }

        // The pane shows another terminal, the button still down.
        shown.value = second
        scene.renderFor(100)
        val left = first.frames.value.scrollbar!!.offset
        scene.renderFor(500)

        assertTrue(left - first.frames.value.scrollbar!!.offset <= 1, "The terminal that is not shown went on scrolling: ${left - first.frames.value.scrollbar!!.offset} rows")
    }

    @Test
    fun thePasteShortcutPastesTheClipboardToTheProgram() {
        val (scene, session) = selectionScene("""printf 'hello world'; stty raw -echo; head -c3 | od -An -c""")
        clipboard.content = "abc"

        scene.pasteShortcut()

        scene.renderUntil("the program to read the paste") { "abc" in session.frames.value.rows.indices.joinToString("") { session.frames.value.text(it) }.replace(Regex("\\s+"), "") }
    }

    @Test
    fun aPasteThatCouldRunCommandsIsNotPastedWhenTheHostSaysNo() {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val (scene, session) = selectionScene(
            """printf 'hello world'; stty raw -echo; head -c3 | od -An -c""",
            confirmPaste = { text -> asked += text; false },
        )
        clipboard.content = "a\rb"
        scene.pasteShortcut()
        scene.renderUntil("the host to be asked") { asked.isNotEmpty() }
        assertEquals(listOf("a\rb"), asked.toList())

        // What is safe is pasted without asking: the program reads it, and not the refused one before it.
        clipboard.content = "xyz"
        scene.pasteShortcut()
        scene.renderUntil("the program to read the second paste") { "xyz" in session.frames.value.rows.indices.joinToString("") { session.frames.value.text(it) }.replace(Regex("\\s+"), "") }
        assertEquals(1, asked.size)
    }

    @Test
    fun aPasteThatCouldRunCommandsIsPastedWhenTheHostSaysYes() {
        val (scene, session) = selectionScene(
            """printf 'hello world'; stty raw -echo; head -c3 | od -An -c""",
            confirmPaste = { true },
        )
        clipboard.content = "a\rb"

        scene.pasteShortcut()

        scene.renderUntil("the program to read the paste") { "a\\rb" in session.frames.value.rows.indices.joinToString("") { session.frames.value.text(it) }.replace(Regex("\\s+"), "") }
    }

    @Test
    fun aMiddleClickPastesTheLastSelectionWithoutTheClipboard() {
        val (scene, session) = selectionScene("""printf 'hello world'; stty raw -echo; head -c5 | od -An -c""")
        clipboard.content = "other"
        scene.drag(at(0.2f, 0.5f), at(4.7f, 0.5f))
        scene.renderUntil("the selection to be shown") { session.selected().isNotEmpty() }

        scene.middlePress(at(8.5f, 3.5f))

        scene.renderUntil("the program to read the selection") { "hello" in session.frames.value.rows.indices.joinToString("") { session.frames.value.text(it) }.replace(Regex("\\s+"), "") }
        assertEquals(emptyList(), clipboard.copied.toList(), "The clipboard was not written")
    }

    @Test
    fun aMiddleClickPastesWhatWasSelectedInAnotherTerminalWhenTheyShareTheSelection() {
        val shared = TerminalPrimarySelection()
        val (first, firstSession) = selectionScene("printf 'hello world'; sleep 30", shared)
        val (second, secondSession) = selectionScene("""printf 'hello world'; stty raw -echo; head -c5 | od -An -c""", shared)
        first.drag(at(0.2f, 0.5f), at(4.7f, 0.5f))
        first.renderUntil("the selection to be shown") { firstSession.selected().isNotEmpty() }
        assertEquals("hello", shared.text)

        second.middlePress(at(8.5f, 3.5f))

        second.renderUntil("the other program to read the selection") {
            "hello" in secondSession.frames.value.rows.indices.joinToString("") { secondSession.frames.value.text(it) }.replace(Regex("\\s+"), "")
        }
    }

    @Test
    fun aMiddleClickPastesWhatWasSelectedLastEvenWhenItIsNotSelectedAnyMore() {
        val (scene, session) = selectionScene("""printf 'hello world'; stty raw -echo; head -c5 | od -An -c""")
        scene.drag(at(0.2f, 0.5f), at(4.7f, 0.5f))
        // A click unselects.
        scene.click(at(2.5f, 2.5f))
        scene.renderUntil("the selection to go") { session.selected().isEmpty() }

        scene.middlePress(at(8.5f, 3.5f))

        scene.renderUntil("the program to read the selection") { "hello" in session.frames.value.rows.indices.joinToString("") { session.frames.value.text(it) }.replace(Regex("\\s+"), "") }
    }

    @Test
    fun aMiddleClickWithNothingSelectedSentNothing() {
        val (scene, session) = selectionScene("""printf 'hello world'; stty raw -echo; head -c1 | od -An -c""")
        clipboard.content = "other"

        scene.middlePress(at(8.5f, 3.5f))
        session.sendKey(app.katty.terminal.KeyInput(app.katty.terminal.TerminalKey.ENTER))

        // The first byte that the program read is the Enter.
        scene.renderUntil("the Enter to be read") { "\\r" in session.frames.value.rows.indices.joinToString("") { session.frames.value.text(it) } }
    }

    @Test
    fun aProgramThatHasTheMouseGetsTheMiddleClickAndShiftPastes() {
        val (scene, session) = selectionScene(
            """printf '\033[?1000h\033[?1006h'; printf 'hello world'; stty raw -echo; head -c14 | tr -d '\033' | od -An -c""",
        )
        scene.renderUntil("the mouse to be asked for") { session.frames.value.mouseTracking }
        // Select with Shift, which is the terminal's.
        scene.drag(at(0.2f, 0.5f), at(4.7f, 0.5f), shift = true)
        scene.renderUntil("the selection to be shown") { session.selected().isNotEmpty() }

        // The middle button is the program's: it is reported (9 bytes, with the escape).
        scene.middlePress(at(2.5f, 3.5f))
        // With Shift it pastes the selection (5 bytes).
        scene.middlePress(at(2.5f, 3.5f), shift = true)

        session.awaitReports(scene, "[<1;3;4M")
        session.awaitReports(scene, "hello")
    }

    // Red and green, two pixels, as a program sends them with the Kitty graphics protocol.
    private val twoPixels = java.util.Base64.getEncoder().encodeToString(byteArrayOf(-1, 0, 0, -1, 0, -1, 0, -1))

    private fun ImageComposeScene.pixelOfCell(col: Int, row: Int): Int =
        cursorCell(((col + 0.5f) * typography!!.cellWidth).toInt(), ((row + 0.5f) * typography!!.cellHeight).toInt())

    @Test
    fun drawsAnImageThatTheProgramSentAndRemovesItWhenItIsDeleted() {
        // The program waits for a key before it deletes the image. q=2 tells the terminal not to answer: the answer is input, which the program
        // would take for the key.
        val session = session(
            """printf '\033_Ga=T,f=32,s=2,v=1,i=1,c=4,r=2,q=2;$twoPixels\033\\'; stty raw -echo; head -c1 >/dev/null; printf '\033_Ga=d,d=I,i=1\033\\'; sleep 30""",
            cols = 80, rows = 24,
        )
        val scene = show(session)
        scene.renderUntil("the terminal to fit the scene and show the image") { session.frames.value.cols != 80 && session.frames.value.images.isNotEmpty() }
        scene.settle()

        // 4 columns by 2 rows at the top left: red on the left, green on the right.
        scene.renderUntil("the left of the image to be red") { scene.pixelOfCell(0, 0) == 0xFF0000 }
        assertEquals(0xFF0000, scene.pixelOfCell(0, 1))
        assertEquals(0x00FF00, scene.pixelOfCell(3, 0))
        assertEquals(0x00FF00, scene.pixelOfCell(3, 1))
        assertNotEquals(0x00FF00, scene.pixelOfCell(4, 0), "Not beyond it")

        session.sendKey(app.katty.terminal.KeyInput(app.katty.terminal.TerminalKey.ENTER))

        scene.renderUntil("the image to be gone") { scene.pixelOfCell(0, 0) != 0xFF0000 }
    }
}
