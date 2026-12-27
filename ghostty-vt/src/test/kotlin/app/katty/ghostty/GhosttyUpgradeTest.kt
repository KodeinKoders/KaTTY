package app.katty.ghostty

import app.katty.ghostty.ffm.GhosttyVt
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What an update of libghostty-vt can break without any error, neither when it compiles nor when it runs: an option that has another number, a
 * struct that has another layout or other flags, a default that is not the same, a result that is thrown away. The other tests of the module see
 * most of it: these are for what they missed when each mistake was made on purpose, for the update to 1.1.0.
 */
class GhosttyUpgradeTest {
    private val terminal = GhosttyTerminal(cols = 40, rows = 5, imageStorageLimitBytes = 10_000_000)
    private val state = GhosttyRenderState()
    private val keys = GhosttyKeyEncoder()
    private val replies = StringBuilder()
    private val esc = "\u001b"

    init {
        terminal.onWritePty = { replies.append(it.toString(Charsets.UTF_8)) }
    }

    @AfterTest
    fun close() {
        keys.close()
        state.close()
        terminal.close()
    }

    private fun base64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

    private fun readable(text: CharSequence) = text.toString().replace(esc, "ESC")

    // The style of an `x` that is written with these attributes.
    private fun styleOf(sgr: String): GhosttyCellStyle {
        terminal.vtWrite("$esc[H$esc[0;${sgr}mx$esc[0m")
        state.update(terminal)
        return state.readRows()[0].cells!![0].style
    }

    // One attribute at a time: two that are always together can be read one for the other.
    @Test
    fun eachAttributeOfAStyleIsReadAsItselfAndNoOther() {
        val styles = mapOf(
            "1" to GhosttyCellStyle(bold = true),
            "2" to GhosttyCellStyle(faint = true),
            "3" to GhosttyCellStyle(italic = true),
            "5" to GhosttyCellStyle(blink = true),
            "7" to GhosttyCellStyle(inverse = true),
            "8" to GhosttyCellStyle(invisible = true),
            "9" to GhosttyCellStyle(strikethrough = true),
            "53" to GhosttyCellStyle(overline = true),
        )

        assertEquals(styles, styles.keys.associateWith(::styleOf))
    }

    // An underline of a kind that is not known is read as a single one: only the others say whether the kind is read right.
    @Test
    fun eachKindOfUnderlineIsReadAsItself() {
        val kinds = mapOf(
            "4:1" to GhosttyUnderline.SINGLE,
            "4:2" to GhosttyUnderline.DOUBLE,
            "4:3" to GhosttyUnderline.CURLY,
            "4:4" to GhosttyUnderline.DOTTED,
            "4:5" to GhosttyUnderline.DASHED,
        )

        assertEquals(kinds.mapValues { GhosttyCellStyle(underline = it.value) }, kinds.keys.associateWith(::styleOf))
    }

    @Test
    fun anUnderlineHasTheColorOfThePaletteOrTheOneThatItIsGiven() {
        assertEquals(GhosttyCellStyle(underline = GhosttyUnderline.SINGLE, underlineColor = GhosttyRgb(0x010203)), styleOf("4;58:2::1:2:3"))
        // Not the color 0, whose index has no bit of its own.
        assertEquals(GhosttyCellStyle(underline = GhosttyUnderline.SINGLE, underlineColor = state.palette[5]), styleOf("4;58:5:5"))
    }

    @Test
    fun boldTextInANormalColorTakesTheBrightOneWhenAsked() {
        state.boldIsBright = true
        terminal.vtWrite("$esc[1;32mx")
        state.update(terminal)

        assertEquals(state.palette[10], state.readRows()[0].cells!![0].foreground)
    }

    // The escape sequences that are written for a host to show: the palette (OSC 4) would change the one of the terminal that shows them.
    @Test
    fun theWholeTextSetsNoPaletteUnlessItIsAskedFor() {
        terminal.vtWrite("$esc[31mred$esc[0m")

        val vt = terminal.formatAll(GhosttyTextFormat.VT, palette = false)
        assertTrue("$esc[" in vt && "red" in vt, "The styles are there: ${readable(vt)}")
        assertFalse("$esc]4;" in vt, "The palette is not: ${readable(vt).take(200)}")
        assertFalse("--vt-palette-1:" in terminal.formatAll(GhosttyTextFormat.HTML, palette = false))
        assertTrue("--vt-palette-1:" in terminal.formatAll(GhosttyTextFormat.HTML, palette = true))
    }

    // What is copied as HTML names the colors of the palette by a variable, which means nothing without its definition.
    @Test
    fun theHtmlOfASelectionDefinesTheColorsThatItUses() {
        terminal.vtWrite("$esc[31mred$esc[0m")
        terminal.selectAll()

        val html = terminal.selectedText(GhosttyTextFormat.HTML)!!

        assertTrue("var(--vt-palette-1)" in html, html.take(400))
        assertTrue("--vt-palette-1:" in html, "It is used and not defined: $html".take(400))
        assertEquals("red", terminal.selectedText())
        assertTrue("$esc[" in terminal.selectedText(GhosttyTextFormat.VT)!!)
    }

    @Test
    fun aKeyWithoutTextDoesNotSendTheTextOfTheOneBefore() {
        keys.setOptionsFrom(terminal)
        assertEquals("a", keys.encode(GhosttyKeyEvent(GhosttyKey.A, text = "a", unshiftedCodepoint = 'a'.code)).decodeToString())

        assertEquals("", keys.encode(GhosttyKeyEvent(GhosttyKey.B)).decodeToString())
    }

    // On macOS libghostty drops the Alt of a key that has text, unless it is told that Option is Alt: and taking the modes of the terminal
    // makes it forget it.
    @Test
    fun altIsStillAltOnceTheModesOfTheTerminalWereTaken() {
        repeat(2) {
            keys.setOptionsFrom(terminal)

            val altB = GhosttyKeyEvent(GhosttyKey.B, mods = GhosttyMods.ALT, text = "b", unshiftedCodepoint = 'b'.code)
            assertEquals("ESCb", readable(keys.encode(altB).decodeToString()))
        }
    }

    @Test
    fun aSecondClickCanBeALittleAwayFromTheFirst() {
        terminal.vtWrite("hello world")
        GhosttySelectionGesture(terminal).use { gesture ->
            fun press(xPx: Double, timeMs: Long) =
                gesture.press(7, 0, xPx, 8.0, timeNs = timeMs * 1_000_000, repeatDistancePx = 5.0, repeatIntervalNs = 500_000_000)
                    .also { gesture.release(7, 0) }

            press(71.0, 1_000)
            assertTrue(press(74.0, 1_100), "3 pixels away, and 5 are allowed")
            assertEquals("world", terminal.selectedText())

            press(71.0, 5_000)
            assertFalse(press(79.0, 5_100), "8 pixels away")
        }
    }

    @Test
    fun aKittyWriteOfTheClipboardIsAcknowledged() {
        val written = mutableListOf<String>()
        terminal.onClipboardWrite = { _, text -> written += text; true }

        terminal.vtWrite("$esc]5522;type=write$esc\\$esc]5522;type=wdata:mime=${base64("text/plain")};${base64("hi")}$esc\\$esc]5522;type=wdata$esc\\")

        assertEquals(listOf("hi"), written)
        assertEquals("ESC]5522;type=write:status=DONE$esc\\".replace(esc, "ESC"), readable(replies))
    }

    @Test
    fun sharedMemoryIsAMediumOnlyOnceTheHostAllowsIt() {
        if (System.getProperty("os.name").startsWith("Windows")) return
        // No object has this name: the terminal says that it does not take the medium, or that it could not read it.
        val request = "${esc}_Ga=t,t=s,f=32,s=1,v=1,i=1;${base64("/katty-no-such-object")}$esc\\"

        terminal.vtWrite(request)
        assertTrue("unsupported medium" in replies, readable(replies))

        replies.clear()
        terminal.setKittyImageMediums(file = false, temporaryDirectory = null, sharedMemory = true)
        terminal.vtWrite(request)
        assertTrue("i=1;" in replies && "unsupported medium" !in replies, readable(replies))
    }

    @Test
    fun reportsTheHoldsOfTheScreen() {
        val holds = mutableListOf<Boolean>()
        terminal.onRenderHold = { holds += it }

        terminal.vtWrite("$esc[?2026hx$esc[?2026l")

        assertEquals(listOf(true, false), holds)
    }

    @Test
    fun reportsThatAProgramAsksForAnotherSize() {
        val requests = mutableListOf<GhosttyResizeRequest>()
        terminal.onResizeRequest = { requests += it }

        terminal.vtWrite("$esc[8;30;100t")

        assertEquals(listOf(GhosttyResizeRequest(columns = 100, rows = 30)), requests)
    }

    @Test
    fun answersWithItsNameAndItsTerminfoEntry() {
        GhosttyTerminal(cols = 20, rows = 5, terminfoName = "xterm-katty").use { named ->
            named.xtVersion = "KaTTY 1.0"
            named.onWritePty = { replies.append(it.toString(Charsets.UTF_8)) }

            // XTVERSION, then XTGETTCAP of TN, the name of the entry, in hexadecimal.
            named.vtWrite("$esc[>q$esc" + "P+q544e$esc\\")

            val name = "xterm-katty".toByteArray().joinToString("") { "%02X".format(it) }
            assertEquals("ESCP>|KaTTY 1.0ESC\\ESCP1+r544E=${name}ESC\\", readable(replies))
        }
    }

    /**
     * The library writes in the memory that it is given: when what it writes is larger than what was asked for, it is other memory that changes,
     * and nothing says so. The JVM tracks its native memory here, with a guard after each allocation that it checks when it is freed, and stops
     * when one has changed.
     */
    @Test
    fun noCallWritesPastTheMemoryThatItIsGiven() {
        val folder = Files.createTempDirectory("katty-memory").toFile()
        try {
            val process = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/java").path, "-XX:NativeMemoryTracking=summary", "--enable-native-access=ALL-UNNAMED",
                "-XX:-CreateCoredumpOnCrash", "-cp", System.getProperty("java.class.path"), EveryStruct::class.java.name,
            ).directory(folder).redirectErrorStream(true).redirectOutput(File(folder, "output")).start()
            assertTrue(process.waitFor(60, TimeUnit.SECONDS).also { if (!it) process.destroyForcibly() }, "It did not end")

            val output = File(folder, "output").readText()
            assertTrue(process.exitValue() == 0 && "every struct was read" in output, "Exit ${process.exitValue()}: ${output.take(2000)}")
        } finally {
            folder.deleteRecursively()
        }
    }

    // A call that says how it went and is not listened to: what it was to set stays what it was. It cannot be seen from outside, since what KaTTY
    // gives these calls is right: so it is looked for in the source.
    @Test
    fun theResultOfEveryCallIsLookedAt() {
        val giveAResult = GhosttyVt::class.java.methods.filter { it.name.startsWith("ghostty_") && it.returnType == Int::class.java }.map { it.name }.toSet()
        // A call that starts a statement: what comes before it is not an operator, a parenthesis or a comma that waits for its value.
        val statement = Regex("""([^\s])[ \t]*(?://[^\n]*)?\n\s*(?:if \([^\n]*\) |else )?GhosttyVt\.(ghostty_\w+)\(""")

        val sources = File("src/main/kotlin").walk().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size > 10, "The sources are read from ${File("").absolutePath}")
        val ignored = sources.flatMap { file ->
            statement.findAll(file.readText()).filter { it.groupValues[1] !in listOf("(", ",", "=", "&", "|", "?", ":", ">") && it.groupValues[2] in giveAResult }
                .map { "${file.name}: ${it.groupValues[2]}" }
        }

        assertEquals(emptyList(), ignored)
    }
}

/** Has the library fill every struct that KaTTY gives it: what [GhosttyUpgradeTest.noCallWritesPastTheMemoryThatItIsGiven] runs, in a JVM of its own. */
internal object EveryStruct {
    @JvmStatic
    fun main(args: Array<String>) {
        val pixels = Base64.getEncoder().encodeToString(ByteArray(16) { 0x7F })
        GhosttyTerminal(cols = 20, rows = 5, terminfoName = "xterm", imageStorageLimitBytes = 1_000_000).use { terminal ->
            terminal.resize(20, 5, 10, 20)
            terminal.onClipboardWrite = { _, _ -> true }
            terminal.setClipboardReader { "hi" }
            terminal.setDefaultColors(GhosttyRgb(1), GhosttyRgb(2), GhosttyRgb(3), List(256) { GhosttyRgb(it) })
            terminal.vtWrite("\u001b]2;title\u0007\u001b]7;file:///tmp\u0007\u001b]52;c;aGk=\u0007\u001b]52;c;?\u0007\u001b[c\u001b[>c\u001b[=c\u001b[14t\u001b[>q")
            terminal.vtWrite("\u001b]133;A\u0007$ \u001b]133;B\u0007ls\r\n\u001b]133;C\u0007")
            val output = terminal.trackCursor()
            terminal.vtWrite("\u001b[1;4:3;31;42;58:5:2mneedle\u001b[0m é界\r\n\u001b]133;D;0\u0007\u001b_Ga=T,f=32,s=2,v=2,i=1;$pixels\u001b\\")

            check(terminal.title == "title" && terminal.pwd == "file:///tmp")
            check(terminal.kittyImage(1)!!.bytes.size == 16 && terminal.kittyPlacements().size == 1 && terminal.kittyGeneration != 0L)
            terminal.scrollbar; terminal.activeScreen; terminal.mouseTracking; terminal.mouseShape; terminal.totalRows; terminal.memoryUsage()
            terminal.compressionActivity(); terminal.compress(GhosttyCompressionMode.FULL)
            terminal.screenPoint(output); terminal.commandOutput(output); terminal.hyperlinkAt(0, 0)
            terminal.encodePaste("a\nb"); terminal.encodeFocus(true); terminal.readRows(0, 1)

            GhosttySearch(terminal).use { search ->
                search.setNeedle("needle")
                repeat(100) { search.feed(); search.tick() }
                check(search.totalMatches == 1 && search.selectNext() && search.selectedIndex == 0)
                search.selectedMatch(); search.viewportMatches()
            }
            GhosttySelectionGesture(terminal).use { gesture ->
                gesture.press(0, 1, 2.0, 28.0, 1_000_000_000, 5.0, 500_000_000)
                gesture.drag(5, 1, 57.0, 28.0, cols = 20, cellWidthPx = 10, screenHeightPx = 100, rectangle = false)
                gesture.autoscroll()
                gesture.release(5, 1)
            }
            check(terminal.selectedText() == "needle")
            GhosttyTextFormat.entries.forEach { terminal.selectedText(it); terminal.formatAll(it, palette = true) }

            GhosttyRenderState().use { state ->
                state.boldIsBright = true
                state.update(terminal)
                state.cursor; state.colors; state.palette; state.dirty; state.cols; state.rows
                check(state.readRows().any { it.selection != null })
                state.clean()
            }
            GhosttyKeyEncoder().use { it.setOptionsFrom(terminal); it.encode(GhosttyKeyEvent(GhosttyKey.A, text = "a")) }
            GhosttyMouseEncoder().use {
                it.setOptionsFrom(terminal)
                it.setSize(20, 5, 10, 20)
                it.encode(GhosttyMouseEvent(GhosttyMouseAction.PRESS, GhosttyMouseButton.LEFT, GhosttyMods.NONE, 5f, 5f), true)
            }
            GhosttyTerminal.restore(terminal.snapshot()).close()
            output.close()
        }
        GhosttyBuildInfo.current()
        println("every struct was read")
    }
}
