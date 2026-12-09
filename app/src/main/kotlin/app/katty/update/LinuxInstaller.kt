package app.katty.update

import app.katty.core.KattyDirectories
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicReference

private val logger = LoggerFactory.getLogger("app.katty.update.LinuxInstaller")

/**
 * Where the copy that runs is ([place]), and what is being done with it: [working] while it is copied, [failure] when that failed (a sentence),
 * [installed] once it was installed, when this copy quits and opens the installed one.
 */
internal data class InstallStatus(
    val place: LinuxInstallPlace,
    val working: Boolean = false,
    val failure: String? = null,
    val installed: Boolean = false,
)

/**
 * What the windows show of the installation on Linux and what they can do with it: install the copy that runs, or uninstall it. [places] are
 * where it installs, and [data] the folder of its data, which uninstalling keeps.
 */
internal class InstallControls(
    val status: StateFlow<InstallStatus>,
    val onInstall: () -> Unit,
    val onUninstall: () -> Unit,
    val places: LinuxPlaces = LinuxPlaces.of(),
    val data: Path? = null,
) {
    companion object {
        /** Another system, a test, or a copy that runs from Gradle: nothing to install. */
        val NONE = InstallControls(MutableStateFlow(InstallStatus(LinuxInstallPlace.None)), {}, {})
    }
}

/**
 * The installation of KaTTY on Linux: the copy that runs ([running], `null` from Gradle) is installed in [places] off the UI thread, then the
 * application quits (asking first, as any quit, through [requestQuit], which answers whether it quits) and the installed copy is opened by a
 * process that waits for it to have exited ([finishAtExit]); uninstalling removes the installed copy the same way, once it has quit.
 */
internal class LinuxInstaller(
    private val places: LinuxPlaces,
    private val running: LinuxCopy?,
    private val scope: CoroutineScope,
    private val log: Path,
    private val data: Path,
    private val requestQuit: (answer: (Boolean) -> Unit) -> Unit,
    private val install: (LinuxCopy, LinuxPlaces) -> LinuxCopy = { copy, at -> installLinuxCopy(copy, at) },
    private val finish: (pid: Long, LinuxExitStep, log: Path) -> Unit = { pid, step, at -> startLinuxFinisher(pid, step, at) },
    /** Whether another process than this one runs from a folder: the installed copy is not removed from under it. */
    private val othersRunFrom: (Path) -> Boolean = { processesRunningFrom(it).isNotEmpty() },
) {
    private val state = MutableStateFlow(InstallStatus(place()))
    val status: StateFlow<InstallStatus> = state

    // What is done once the application has exited, set when the user asked for it and taken back when they did not quit after all.
    private val atExit = AtomicReference<LinuxExitStep?>(null)

    val controls = InstallControls(status, ::install, ::uninstall, places, data)

    private fun place() = linuxInstallPlace(running, places)

    /** Installs the copy that runs, then quits so that the installed one opens. */
    fun install() {
        val current = state.value
        val place = current.place as? LinuxInstallPlace.NotInstalled ?: return
        if (current.working) return
        state.value = InstallStatus(place, working = true)
        scope.launch(Dispatchers.IO) {
            val installed = try {
                install(place.running, places)
            } catch (e: Exception) {
                logger.warn("Could not install KaTTY in {}", places.app, e)
                state.value = InstallStatus(place(), failure = installFailure(e, places))
                return@launch
            }
            logger.info("Installed KaTTY {} in {}", installed.version, installed.folder)
            // What is done at exit first, then the question goes, then the quit (which asks first when something runs).
            atExit.set(LinuxExitStep.Open(installed.launcher))
            state.value = InstallStatus(place(), installed = true)
            requestQuit { quits -> if (!quits) atExit.set(null) }
        }
    }

    /** Quits, then removes the installed copy, which runs, and its menu entry. */
    fun uninstall() {
        if (state.value.place !is LinuxInstallPlace.Installed) return
        if (othersRunFrom(places.app)) {
            state.value = state.value.copy(failure = "Another KaTTY runs from ${displayPath(places.app)}: quit it, then uninstall KaTTY.")
            return
        }
        state.value = state.value.copy(failure = null)
        val entry = places.desktopEntry.takeIf { desktopEntryLaunches(it, places.app) }
        atExit.set(LinuxExitStep.Remove(places.app, entry))
        requestQuit { quits -> if (!quits) atExit.set(null) }
    }

    /** Called just before the application exits, once everything is saved: starts what was asked for, if anything. */
    fun finishAtExit() {
        val step = atExit.getAndSet(null) ?: return
        try {
            finish(ProcessHandle.current().pid(), step, log)
        } catch (e: Exception) {
            logger.warn("Could not start what finishes {}", step, e)
        }
    }

    companion object {
        /** The installation of the copy that runs. */
        fun current(directories: KattyDirectories, scope: CoroutineScope, requestQuit: (answer: (Boolean) -> Unit) -> Unit): LinuxInstaller =
            LinuxInstaller(LinuxPlaces.of(), runningLinuxCopy(), scope, directories.updates.resolve("install.log"), directories.support, requestQuit)
    }
}

/** What the user is told when the installation failed. */
internal fun installFailure(e: Exception, places: LinuxPlaces): String =
    if (e is LinuxInstallRefused) e.message.orEmpty()
    else "KaTTY could not be copied to ${displayPath(places.app)}: ${e.message ?: e.javaClass.simpleName}."

/** A path as the user reads it: their home as `~`. */
internal fun displayPath(path: Path, home: Path = Paths.get(System.getProperty("user.home"))): String =
    // Joined with slashes whatever the system: the paths are Linux's, and the tests that run on Windows read them the same.
    if (path.startsWith(home) && path != home) "~/" + home.relativize(path).joinToString("/") else path.toString()

/** The question that the copy that runs asks at launch, or that the settings and the palette offer: its title, its text and its button. */
internal data class InstallOffer(val title: String, val message: String, val action: String)

internal fun installOffer(place: LinuxInstallPlace.NotInstalled, places: LinuxPlaces, home: Path = Paths.get(System.getProperty("user.home"))): InstallOffer {
    val app = displayPath(places.app, home)
    val kept = "Your settings, projects and terminals are kept."
    val installed = place.installed
    return if (installed == null) {
        InstallOffer(
            "Install KaTTY?",
            "This KaTTY runs from ${displayPath(place.running.folder, home)}. Installing it copies it to $app, adds it to the applications menu " +
                "and lets it update itself, then opens it from there. $kept",
            "Install",
        )
    } else {
        val version = place.running.version?.let { "KaTTY $it" } ?: "this KaTTY"
        val current = installed.version?.let { "KaTTY $it is" } ?: "A KaTTY is"
        InstallOffer(
            "Replace the installed KaTTY?",
            "$current installed in $app. Replacing it installs $version there instead, then opens it from there. $kept",
            "Replace",
        )
    }
}
