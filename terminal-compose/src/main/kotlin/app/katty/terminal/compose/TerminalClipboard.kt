package app.katty.terminal.compose

import androidx.compose.ui.platform.Clipboard
import app.katty.terminal.TerminalMouseButton
import app.katty.terminal.TerminalSelectionAdjust
import java.awt.Toolkit
import java.awt.datatransfer.Clipboard as AwtClipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.event.KeyEvent as AwtKeyEvent

internal enum class ClipboardShortcut {
    COPY,
    PASTE,
}

internal val isMac: Boolean = System.getProperty("os.name").orEmpty().startsWith("Mac")

internal val isWindows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows")

internal val isLinux: Boolean = System.getProperty("os.name").orEmpty().startsWith("Linux")

/**
 * The keys that copy and paste: Command and C or V on macOS, and Control and Shift and C or V elsewhere, where Control and C
 * is the program's own (an interrupt). Nothing else must be held. They are the terminal's: the program is told nothing of
 * them, nor of their release.
 */
internal fun clipboardShortcut(key: KeyInfo, mac: Boolean = isMac): ClipboardShortcut? {
    if (key.kind == KeyInfo.Kind.TYPED) return null
    val modifiers = if (mac) {
        key.meta && !key.ctrl && !key.alt && !key.shift
    } else {
        key.ctrl && key.shift && !key.alt && !key.meta
    }
    if (!modifiers) return null
    return when (key.keyCode) {
        AwtKeyEvent.VK_C -> ClipboardShortcut.COPY
        AwtKeyEvent.VK_V -> ClipboardShortcut.PASTE
        else -> null
    }
}

/**
 * How the key extends a selection: Shift and an arrow, which are the program's when nothing is selected. The release is the terminal's as
 * well as the press, so that the program is not told of the release of a key that it did not see go down.
 */
internal fun selectionAdjustment(key: KeyInfo): TerminalSelectionAdjust? {
    if (key.kind == KeyInfo.Kind.TYPED || !key.shift || key.ctrl || key.alt || key.meta) return null
    return when (key.keyCode) {
        AwtKeyEvent.VK_LEFT -> TerminalSelectionAdjust.LEFT
        AwtKeyEvent.VK_RIGHT -> TerminalSelectionAdjust.RIGHT
        AwtKeyEvent.VK_UP -> TerminalSelectionAdjust.UP
        AwtKeyEvent.VK_DOWN -> TerminalSelectionAdjust.DOWN
        else -> null
    }
}

/**
 * What was selected last in the terminal, which a middle click pastes: it is not the clipboard, which is the user's own and
 * which selecting does not touch. It stays when the selection goes.
 *
 * Every terminal has one of its own, unless the host gives them the same: then what is selected in one is pasted by the middle click of
 * another. It is used from the UI thread.
 *
 * **On Linux it is the system's PRIMARY selection** ([system], AWT's `Toolkit.getSystemSelection`, which X11 has): what is selected in a
 * terminal is pasted by the middle click of another application, and what is selected in another application by the middle click of a
 * terminal, so every terminal shares it whatever the host gives. macOS and Windows have none, and keep the text here.
 */
public class TerminalPrimarySelection internal constructor(private val system: AwtClipboard?) {
    public constructor() : this(systemSelection())

    private var own: String? = null

    /** The text, `null` until something was selected (on Linux, while the selection of the system has no text). */
    public var text: String?
        get() = if (system == null) own else readText(system)
        set(value) {
            own = value
            if (value != null && system != null) {
                try {
                    system.setContents(StringSelection(value), null)
                } catch (_: IllegalStateException) {
                    // Another thread of AWT has the selection for a moment: what is kept here is still pasted by the terminals.
                }
            }
        }

    private fun readText(selection: AwtClipboard): String? = try {
        if (selection.isDataFlavorAvailable(DataFlavor.stringFlavor)) selection.getData(DataFlavor.stringFlavor) as? String else null
    } catch (_: Exception) {
        // IllegalStateException while it is busy, UnsupportedFlavorException or IOException when its owner changed meanwhile.
        own
    }
}

// The PRIMARY selection of X11, on Linux only: a test or a host may make a [TerminalPrimarySelection] where AWT has no display.
private fun systemSelection(): AwtClipboard? = if (!isLinux) null else try {
    Toolkit.getDefaultToolkit().systemSelection
} catch (_: java.awt.HeadlessException) {
    null
}

/**
 * Whether a press of the middle button pastes the last selection: when the program did not ask for the mouse, and with Shift
 * held when it did, since then the other presses are the program's.
 */
internal fun middleClickPastes(event: PointerInfo, mouseTracking: Boolean): Boolean =
    event.kind == PointerInfo.Kind.PRESS && event.button == TerminalMouseButton.MIDDLE && (!mouseTracking || event.shift)

/**
 * A text that the clipboard offers in two ways: as it is, and as HTML, for the programs that paste with their styles. The AWT's own flavors
 * for them: the plain one is what a program that does not know HTML reads.
 */
internal class RichText(private val text: String, private val html: String) : Transferable {
    private val flavors = arrayOf(DataFlavor.stringFlavor, DataFlavor.allHtmlFlavor)

    override fun getTransferDataFlavors(): Array<DataFlavor> = flavors.copyOf()

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavors.any { it.equals(flavor) }

    override fun getTransferData(flavor: DataFlavor): Any = when {
        flavor.equals(DataFlavor.stringFlavor) -> text
        flavor.equals(DataFlavor.allHtmlFlavor) -> html
        else -> throw java.awt.datatransfer.UnsupportedFlavorException(flavor)
    }
}

/** The text that is on the clipboard, or `null` if there is none. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal suspend fun Clipboard.readText(): String? {
    val transferable = getClipEntry()?.nativeClipEntry as? Transferable ?: return null
    if (!transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) return null
    return try {
        transferable.getTransferData(DataFlavor.stringFlavor) as? String
    } catch (_: java.io.IOException) {
        null
    } catch (_: java.awt.datatransfer.UnsupportedFlavorException) {
        null
    }
}
