package app.katty.platform

import app.katty.core.AgentDetection
import app.katty.core.Ide
import app.katty.core.InstalledShell
import app.katty.core.UNIX_SHELL_FOLDERS
import app.katty.core.detectUnixShells
import app.katty.platform.linux.LinuxDesktopIntegration
import app.katty.platform.macos.MacosDesktopIntegration
import app.katty.platform.windows.WindowsDesktopIntegration
import org.slf4j.LoggerFactory
import app.katty.terminal.TerminalFilePosition
import app.katty.ui.WindowButtonLayout
import java.io.File
import kotlinx.coroutines.flow.Flow

// What the application asks of the system it runs on, which each system does its own way: one implementation for each, in a package of its own
// (`macos`, `windows`, `linux`), chosen once by [desktopIntegration]. Nothing outside this package uses an implementation directly (PlatformBoundaryTest checks it).

/** What the application does with the desktop of the system: the applications that are installed, and its own behaviour there. */
internal interface DesktopIntegration {
    /**
     * The IDEs that are installed, with what the system knows each one as (a bundle identifier on macOS), which is what [openIn] and [openFile]
     * are given back. It asks the system: not for the UI thread.
     */
    fun installedIdes(): Map<Ide, String>

    /** Opens [directory] in [application], one of the values of [installedIdes]. A failure is logged. */
    fun openIn(application: String, directory: String)

    /** Opens [file] at its line in [ide], installed as [application]. Not for the UI thread. A failure is logged. */
    fun openFile(ide: Ide, application: String, file: TerminalFilePosition)

    /**
     * Shows the file or the folder at [path] selected in its folder, in the file manager of the system (the Finder, File Explorer), and opens
     * nothing: a file that is opened may run (a script, an application). A failure is logged.
     */
    fun reveal(path: String)

    /**
     * Opens the page of the web [page] (a `.html` file that is there) in the browser of the user, and not in the application of its type, which
     * may be an editor. Not for the UI thread. A failure is logged.
     */
    fun openWebPage(page: File)

    /**
     * Opens the image [file] in the application that the system has for its type (Preview, Photos, the image viewer of the desktop): only for a
     * regular file whose extension is an image's (`isImageFile`), since a file opened that way may run (a script, an application). Not for the UI
     * thread. A failure is logged.
     */
    fun openImage(file: File) = openWithAwt(file)

    /** Keeps a held key from showing a menu of accents instead of repeating it, before the first key is typed. A failure is logged. */
    fun disablePressAndHold()

    /** The shells that are installed, which the terminals can start (see `Settings.shell`). It looks at the disk: not for the UI thread. */
    fun installedShells(): List<InstalledShell>

    /**
     * Where the buttons of a window are, which only a window that draws them itself reads (on Linux, see `KattyTitleBar`). It may ask the desktop:
     * not for the UI thread.
     */
    fun windowButtonLayout(): WindowButtonLayout = WindowButtonLayout.DEFAULT

    /**
     * Whether the desktop is dark, and again whenever that changes, when the system says it in a way of its own: `null` where Skiko reads it
     * (macOS, Windows), and a flow that ends without a value when the desktop could not be asked.
     */
    fun darkAppearance(): Flow<Boolean>? = null

    /**
     * Asks for a folder, opened on [initial], with the desktop's own chooser, where the system has one that Java does not show: `null` when it has
     * none and the caller asks with its own dialog, else the folder chosen, `null` inside when the user cancelled.
     */
    fun chooseFolder(title: String, initial: String?): Chosen? = null

    /** Asks where a file is saved, proposing [name] in [directory], with the desktop's own chooser: as [chooseFolder]. */
    fun chooseSaveFile(title: String, directory: String?, name: String): Chosen? = null

    /** What the desktop's chooser answered: [path] is `null` when the user cancelled. */
    class Chosen(val path: String?)
}

/**
 * The shells of a Unix system: zsh, bash, fish and pwsh in the folders of the system and of Homebrew, then in [extraFolders] (Linuxbrew's on Linux),
 * in those of the `PATH` of the user's login shell (or the application's own), and in `/etc/shells`.
 */
internal fun unixShells(extraFolders: List<String> = emptyList()): List<InstalledShell> = try {
    val path = AgentDetection.knownLoginPath ?: System.getenv("PATH").orEmpty()
    val etcShells = File("/etc/shells").takeIf { it.isFile }?.readLines().orEmpty()
    detectUnixShells(
        UNIX_SHELL_FOLDERS + extraFolders + path.split(':').filter { it.isNotBlank() },
        etcShells,
        isExecutable = { File(it).let { file -> file.isFile && file.canExecute() } },
        canonical = { runCatching { File(it).canonicalPath }.getOrDefault(it) },
    )
} catch (e: Exception) {
    LoggerFactory.getLogger(DesktopIntegration::class.java).warn("Could not look for the shells", e)
    emptyList()
}

/** The system browses the `file:` address of [page], which opens the application of its type. A failure is logged. */
internal fun browse(page: File) {
    try {
        java.awt.Desktop.getDesktop().browse(page.toURI())
    } catch (e: Exception) {
        LoggerFactory.getLogger(DesktopIntegration::class.java).warn("Could not open {} in a browser", page, e)
    }
}

/** AWT opens [file] in the application of its type: LaunchServices on macOS, the association of its extension on Windows. A failure is logged. */
internal fun openWithAwt(file: File) {
    try {
        val desktop = java.awt.Desktop.getDesktop()
        if (desktop.isSupported(java.awt.Desktop.Action.OPEN)) desktop.open(file)
        else LoggerFactory.getLogger(DesktopIntegration::class.java).warn("This system has no way to open {}", file)
    } catch (e: Exception) {
        LoggerFactory.getLogger(DesktopIntegration::class.java).warn("Could not open {}", file, e)
    }
}

/** The implementation of the system the application runs on: a system that has none has no IDE to offer, and changes nothing. */
internal val desktopIntegration: DesktopIntegration = when {
    System.getProperty("os.name").orEmpty().startsWith("Mac") -> MacosDesktopIntegration
    System.getProperty("os.name").orEmpty().startsWith("Windows") -> WindowsDesktopIntegration
    System.getProperty("os.name").orEmpty().startsWith("Linux") -> LinuxDesktopIntegration
    else -> UnknownDesktopIntegration
}

/** What a system that has no implementation of its own does: it knows of no IDE, and shows nothing. */
internal object UnknownDesktopIntegration : DesktopIntegration {
    override fun installedIdes(): Map<Ide, String> = emptyMap()

    override fun openIn(application: String, directory: String) {}

    override fun openFile(ide: Ide, application: String, file: TerminalFilePosition) {}

    override fun reveal(path: String) {
        LoggerFactory.getLogger(DesktopIntegration::class.java).warn("This system has no way to show {} in a file manager", path)
    }

    override fun openWebPage(page: File) = browse(page)

    override fun disablePressAndHold() {}

    override fun installedShells(): List<InstalledShell> = unixShells()
}
