package app.katty.platform.linux

import app.katty.core.AgentDetection
import app.katty.core.DesktopEntry
import app.katty.core.Ide
import app.katty.core.InstalledShell
import app.katty.core.ProcessCommandRunner
import app.katty.core.defaultApplication
import app.katty.core.detectLinuxIdes
import app.katty.core.execWithFile
import app.katty.core.findExecutable
import app.katty.core.linuxLauncherWords
import app.katty.core.linuxOpenFileCommand
import app.katty.core.linuxProgramOf
import app.katty.core.linuxbrewShellFolders
import app.katty.core.mimeAppsLists
import app.katty.core.parseExec
import app.katty.platform.DesktopIntegration
import app.katty.platform.browse
import app.katty.platform.unixShells
import app.katty.terminal.TerminalFilePosition
import app.katty.terminal.withoutLauncherVariables
import app.katty.ui.WindowButtonLayout
import app.katty.ui.parseButtonLayout
import java.awt.Desktop
import java.io.File
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.Flow
import org.slf4j.LoggerFactory

/**
 * Linux: the IDEs are found by their desktop entries, the scripts of JetBrains Toolbox and the `PATH` ([detectLinuxIdes]), and run as their entry
 * says; the file manager of the desktop is asked through D-Bus ([showInFileManager]), and its folder is opened when there is none; a page of the web
 * opens in the browser that the desktop has for `https` addresses. The buttons of a window are where GNOME's setting puts them (`button-layout`, read
 * with `gsettings`; [WindowButtonLayout.DEFAULT] without it, on KDE), whether the desktop is dark is the settings portal's
 * ([portalDarkAppearance]), and the folders and the files are chosen with the desktop's own dialog, through its portal ([choosePortalFile]). No key is held for accents.
 */
internal object LinuxDesktopIntegration : DesktopIntegration {
    private val logger = LoggerFactory.getLogger(LinuxDesktopIntegration::class.java)

    override fun installedIdes(): Map<Ide, String> = try {
        val path = searchPath()
        val toolbox = Path.of(System.getProperty("user.home"), ".local/share/JetBrains/Toolbox/scripts")
        detectLinuxIdes(
            desktopEntries(),
            toolboxScript = { name -> toolbox.resolve(name).toFile().takeIf { it.isFile && it.canExecute() }?.path },
            onPath = { name -> findExecutable(name, path)?.toString() },
            isInstalled = { isInstalled(it, path) },
            fileManager = FILE_MANAGER_BUS_NAME,
        )
    } catch (e: Throwable) {
        logger.warn("Could not look for the IDEs", e)
        mapOf(Ide.FINDER to FILE_MANAGER_BUS_NAME)
    }

    // Asking D-Bus may start the file manager, and finding the browser reads the desktop entries: not on the caller's thread, which may be the UI's.
    override fun openIn(application: String, directory: String) = inBackground { openInNow(application, directory) }

    override fun openFile(ide: Ide, application: String, file: TerminalFilePosition) = inBackground { openFileNow(ide, application, file) }

    override fun reveal(path: String) = inBackground { revealNow(path) }

    override fun openWebPage(page: File) = inBackground { openWebPageNow(page) }

    // `xdg-open`, started without the launcher's variables (AWT's `open` would give it `:<app>/lib/app` in `LD_LIBRARY_PATH`), else AWT.
    override fun openImage(file: File) = inBackground {
        val xdgOpen = findExecutable("xdg-open", searchPath())
        if (xdgOpen == null) app.katty.platform.openWithAwt(file) else start(listOf(xdgOpen.toString(), file.absolutePath), file.path)
    }

    private fun inBackground(action: () -> Unit) {
        thread(name = "katty-desktop", isDaemon = true) {
            try {
                action()
            } catch (e: Throwable) {
                logger.warn("Could not ask the desktop", e)
            }
        }
    }

    private fun openInNow(application: String, directory: String) {
        if (application == FILE_MANAGER_BUS_NAME) showFolder(directory) else start(linuxLauncherWords(application) + directory, directory)
    }

    private fun openFileNow(ide: Ide, application: String, file: TerminalFilePosition) {
        when {
            ide != Ide.FINDER -> start(linuxOpenFileCommand(ide, application, file.path, file.line, file.column, file.directory), file.path)
            // A folder with an extension is shown selected, as the Finder does for a bundle that opening could run.
            file.directory && File(file.path).extension.isEmpty() -> showFolder(file.path)
            else -> revealNow(file.path)
        }
    }

    private fun revealNow(path: String) {
        if (showInFileManager(path)) return
        // No file manager on the bus: the folder that holds it is opened, which runs nothing.
        File(path).absoluteFile.parentFile?.let(::openFolder)
    }

    // A snap or a Flatpak browser may not read every file: Ubuntu's Firefox (a snap) reads the home but not its hidden folders, nor `/tmp`.
    private fun openWebPageNow(page: File) {
        val browser = try {
            browserEntry()
        } catch (e: Throwable) {
            logger.info("Could not find the browser of the desktop", e)
            null
        }
        val command = browser?.exec?.let { execWithFile(it, page.absolutePath) }
        if (command == null) browse(page) else start(command, page.path)
    }

    override fun disablePressAndHold() {}

    override fun installedShells(): List<InstalledShell> = unixShells(linuxbrewShellFolders(System.getProperty("user.home")))

    override fun windowButtonLayout(): WindowButtonLayout {
        val command = listOf("gsettings", "get", "org.gnome.desktop.wm.preferences", "button-layout")
        val result = ProcessCommandRunner.run(command, Path.of(System.getProperty("user.home")), GSETTINGS_TIMEOUT_MS)
        if (result == null || result.exitCode != 0) {
            logger.debug("No button layout from gsettings: the buttons of the windows are on the right")
            return WindowButtonLayout.DEFAULT
        }
        return parseButtonLayout(result.output)
    }

    override fun darkAppearance(): Flow<Boolean> = portalDarkAppearance()

    override fun chooseFolder(title: String, initial: String?): DesktopIntegration.Chosen? =
        choosePortalFile(title, initial)?.let { DesktopIntegration.Chosen(it.path) }

    override fun chooseSaveFile(title: String, directory: String?, name: String): DesktopIntegration.Chosen? =
        choosePortalFile(title, directory, save = true, name = name)?.let { DesktopIntegration.Chosen(it.path) }

    // The folder opened in the file manager, else by the system (`xdg-open` of a folder, which is the file manager too).
    private fun showFolder(folder: String) {
        if (!showInFileManager(folder, open = true)) openFolder(File(folder))
    }

    private fun openFolder(folder: File) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) Desktop.getDesktop().open(folder)
            else logger.warn("This system has no way to open the folder {}", folder)
        } catch (e: Exception) {
            logger.warn("Could not open the folder {}", folder, e)
        }
    }

    /**
     * The desktop entry of the browser of the desktop, the default application of `https` addresses (the `mimeapps.list` of XDG): `null` when none
     * is said or installed. A page of the web is opened with it, and not with the application of the type `.html`, which may be an editor; the
     * portal that opens addresses (`OpenURI`) refuses the `file:` ones.
     */
    private fun browserEntry(): DesktopEntry? {
        val folders = dataFolders()
        val entries = desktopEntries(folders).associateBy { "${it.id}.desktop" }
        val lists = mimeAppsLists(System.getenv(), System.getProperty("user.home"), folders)
            .mapNotNull { runCatching { File(it).takeIf(File::isFile)?.readText() }.getOrNull() }
        val id = defaultApplication("x-scheme-handler/https", lists) { id -> entries[id]?.let(::runnable) != null } ?: return null
        return entries[id]
    }

    // The words that an entry runs, when it is shown and its `TryExec` is there.
    private fun runnable(entry: DesktopEntry): List<String>? {
        if (!entry.shown || entry.tryExec?.let { isInstalled(it, searchPath()) } == false) return null
        return entry.exec?.let(::parseExec)?.takeIf { it.isNotEmpty() && linuxProgramOf(it) != null }
    }

    private fun searchPath(): String = AgentDetection.knownLoginPath ?: System.getenv("PATH").orEmpty()

    private fun isInstalled(program: String, path: String): Boolean =
        if (program.startsWith("/")) File(program).let { it.isFile && it.canExecute() } else findExecutable(program, path) != null

    // The command, which is never given to a shell, in the home, with nothing to read on its input and its output going nowhere.
    private fun start(command: List<String>, what: String) {
        try {
            ProcessBuilder(command).directory(File(System.getProperty("user.home"))).redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
                .also { withoutLauncherVariables(it.environment()) }.start()
        } catch (e: Exception) {
            logger.warn("Could not open {} with {}", what, command.first(), e)
        }
    }

    private const val GSETTINGS_TIMEOUT_MS = 2_000L
}
