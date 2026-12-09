package app.katty.update

import app.katty.BuildConfig
import app.katty.core.AppVersion
import app.katty.core.parseDesktopEntry
import app.katty.core.parseExec
import app.katty.terminal.withoutLauncherVariables
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.readText

/**
 * Where KaTTY installs itself on Linux: [app], the folder of the application (next to its data, `KaTTY`, and apart from it), and [desktopEntry],
 * its entry in the applications menu. Both are in the user's data folder (`XDG_DATA_HOME`, else `~/.local/share`), where a desktop reads the
 * entries of the user.
 */
internal class LinuxPlaces(val app: Path, val desktopEntry: Path) {
    companion object {
        fun of(environment: Map<String, String> = System.getenv(), home: Path = Paths.get(System.getProperty("user.home"))): LinuxPlaces {
            val data = environment["XDG_DATA_HOME"]?.takeIf { it.isNotBlank() }?.let { Paths.get(it) } ?: home.resolve(".local").resolve("share")
            return LinuxPlaces(data.resolve("KaTTY-app"), data.resolve("applications").resolve("katty.desktop"))
        }
    }
}

/** A copy of KaTTY as jpackage makes it: its [folder] (`bin/KaTTY`, `lib/…`) and its [version], `null` when it cannot be read. */
internal data class LinuxCopy(val folder: Path, val version: AppVersion?) {
    val launcher: Path get() = launcherOf(folder)
    val icon: Path get() = folder.resolve("lib").resolve("KaTTY.png")
}

internal fun launcherOf(folder: Path): Path = folder.resolve("bin").resolve("KaTTY")

/** The copy of KaTTY in [folder], `null` when it holds none: its launcher and the configuration that jpackage writes, which has its version. */
internal fun linuxCopyOf(folder: Path): LinuxCopy? {
    val configuration = folder.resolve("lib").resolve("app").resolve("KaTTY.cfg")
    if (!launcherOf(folder).isRegularFile() || !configuration.isRegularFile()) return null
    val version = try {
        configuration.readLines().firstNotNullOfOrNull { line -> line.trim().removePrefix("java-options=-Djpackage.app-version=").takeIf { it != line.trim() } }
    } catch (_: IOException) {
        null
    }
    return LinuxCopy(folder, version?.let(AppVersion::parse))
}

/**
 * The copy that runs, from the path of its launcher that jpackage gives in `jpackage.app-path` (`…/bin/KaTTY`, measured), by its real path;
 * `null` when the application runs from Gradle or a jar.
 */
internal fun runningLinuxCopy(appPath: String? = System.getProperty("jpackage.app-path")): LinuxCopy? {
    val launcher = appPath?.takeIf { it.isNotBlank() }?.let { Paths.get(it) } ?: return null
    val folder = try {
        launcher.toRealPath().parent?.parent
    } catch (_: IOException) {
        null
    } ?: return null
    return linuxCopyOf(folder)
}

/** Where the copy that runs is, against the place of the installation. */
internal sealed interface LinuxInstallPlace {
    /** Not a copy that jpackage made (Gradle, a jar), or not Linux: nothing is offered. */
    data object None : LinuxInstallPlace

    /** The installed copy runs: it can be uninstalled. */
    data class Installed(val copy: LinuxCopy) : LinuxInstallPlace

    /** A copy that runs from elsewhere (an archive that was unpacked), and the copy that is installed, if there is one. */
    data class NotInstalled(val running: LinuxCopy, val installed: LinuxCopy?) : LinuxInstallPlace
}

internal fun linuxInstallPlace(running: LinuxCopy?, places: LinuxPlaces): LinuxInstallPlace {
    if (running == null) return LinuxInstallPlace.None
    val installed = places.app.takeIf { it.exists() }?.let { folder -> runCatching { folder.toRealPath() }.getOrNull() }
    if (installed != null && installed == running.folder) return LinuxInstallPlace.Installed(running)
    return LinuxInstallPlace.NotInstalled(running, installed?.let(::linuxCopyOf))
}

/**
 * Whether the copy that runs asks to be installed when it starts: when none is installed, or when it is newer than the one that is (a version
 * that cannot be read is not known to be newer, but one that is installed and cannot be read is taken for older).
 */
internal fun asksToInstallAtLaunch(place: LinuxInstallPlace): Boolean {
    if (place !is LinuxInstallPlace.NotInstalled) return false
    val installed = place.installed ?: return true
    val installedVersion = installed.version ?: return true
    val version = place.running.version ?: return false
    return version > installedVersion
}

/** Thrown when a copy cannot be installed, with a sentence that says why. */
internal class LinuxInstallRefused(message: String) : Exception(message)

/**
 * Installs [running] in [places]: copied next to the place, on its file system, then moved in place, the copy that was there (if any) taken away
 * once the new one is in place; then the entry of the applications menu. Refused while a process runs from the installed copy (the user's choice:
 * replacing the files of a KaTTY that runs could break it), and when the place holds something that is not a copy of KaTTY. Returns the installed
 * copy.
 */
internal fun installLinuxCopy(
    running: LinuxCopy,
    places: LinuxPlaces,
    runsFrom: (Path) -> Boolean = { folder -> processesRunningFrom(folder).isNotEmpty() },
): LinuxCopy {
    val app = places.app
    if (app.exists(LinkOption.NOFOLLOW_LINKS)) {
        // The place is KaTTY's by its name, but what is there and is no copy of KaTTY is not deleted: it may be the user's.
        if (linuxCopyOf(app) == null) throw LinuxInstallRefused("$app is not a copy of KaTTY: move it away, then install KaTTY.")
        if (runsFrom(app)) throw LinuxInstallRefused("A KaTTY runs from $app: quit it, then install this one.")
    }
    Files.createDirectories(app.parent)
    val staged = app.resolveSibling(".${app.name}.install")
    val old = app.resolveSibling(".${app.name}.old")
    deleteTree(staged)
    deleteTree(old)
    try {
        copyTree(running.folder, staged)
        if (app.exists(LinkOption.NOFOLLOW_LINKS)) {
            Files.move(app, old, StandardCopyOption.ATOMIC_MOVE)
            try {
                Files.move(staged, app, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: IOException) {
                // The copy that was installed is put back: there is always one.
                Files.move(old, app, StandardCopyOption.ATOMIC_MOVE)
                throw e
            }
            deleteTree(old)
        } else {
            Files.move(staged, app, StandardCopyOption.ATOMIC_MOVE)
        }
    } finally {
        deleteTree(staged)
    }
    val installed = LinuxCopy(app, running.version)
    writeDesktopEntry(places.desktopEntry, installed)
    return installed
}

/** The class of the windows of KaTTY on X11: AWT names it after the class whose `main` started the program, its dots as dashes (`app-katty-MainKt`). */
internal fun windowClass(mainClass: String = BuildConfig.MAIN_CLASS): String = mainClass.replace('.', '-')

/**
 * The entry of the applications menu of [copy]: its launcher and its icon, by their absolute paths (an update replaces the folder in place, so they
 * stay right), and the class of its windows, by which the dock puts them under this entry.
 */
internal fun desktopEntryText(copy: LinuxCopy): String = buildString {
    appendLine("[Desktop Entry]")
    appendLine("Type=Application")
    appendLine("Name=KaTTY")
    appendLine("GenericName=Terminal")
    appendLine("Comment=A terminal manager for coding agents")
    appendLine("Exec=${execArgument(copy.launcher.toString())}")
    appendLine("TryExec=${desktopString(copy.launcher.toString())}")
    appendLine("Icon=${desktopString(copy.icon.toString())}")
    appendLine("Terminal=false")
    appendLine("Categories=System;TerminalEmulator;")
    appendLine("Keywords=terminal;shell;agent;")
    appendLine("StartupWMClass=${windowClass()}")
}

// An argument of `Exec`: in double quotes, where `"`, `` ` ``, `$` and `\` take a backslash, and `%` is doubled since it starts a field code; then
// written as a string of the file, whose backslashes are doubled again (the Desktop Entry Specification).
private fun execArgument(argument: String): String {
    val quoted = buildString {
        append('"')
        for (c in argument) {
            when (c) {
                '"', '`', '$', '\\' -> append('\\').append(c)
                '%' -> append("%%")
                else -> append(c)
            }
        }
        append('"')
    }
    return desktopString(quoted)
}

// A value of the file: a backslash, a line break, a tab and a carriage return are escaped.
private fun desktopString(value: String): String = buildString {
    for (c in value) {
        when (c) {
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\t' -> append("\\t")
            '\r' -> append("\\r")
            else -> append(c)
        }
    }
}

/** Writes the entry of [copy] at [entry], through a file of its own moved in its place, so that a desktop never reads half of it. */
internal fun writeDesktopEntry(entry: Path, copy: LinuxCopy) {
    Files.createDirectories(entry.parent)
    val temporary = Files.createTempFile(entry.parent, ".katty", ".desktop.part")
    try {
        Files.writeString(temporary, desktopEntryText(copy))
        Files.move(temporary, entry, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temporary)
    }
}

/** Whether the entry at [entry] starts a launcher of [folder]: an entry that the user made, or another KaTTY's, is not KaTTY's to remove. */
internal fun desktopEntryLaunches(entry: Path, folder: Path): Boolean {
    val text = try {
        entry.takeIf { it.isRegularFile() }?.readText()
    } catch (_: IOException) {
        null
    } ?: return false
    val program = parseDesktopEntry(entry.name.removeSuffix(".desktop"), text)?.exec?.let(::parseExec)?.firstOrNull() ?: return false
    return Paths.get(program).normalize().startsWith(folder.normalize())
}

/**
 * The processes whose executable is in [folder], other than [self]: the launcher of jpackage runs the JVM in its own process, so a KaTTY that
 * runs from a folder has its launcher as its executable (measured: `/proc/<pid>/exe`). Only the processes of the user can be read, which are the
 * ones that matter.
 */
internal fun processesRunningFrom(folder: Path, proc: Path = Paths.get("/proc"), self: Long = ProcessHandle.current().pid()): List<Long> {
    val real = runCatching { folder.toRealPath() }.getOrElse { folder.toAbsolutePath().normalize() }
    val entries = try {
        Files.newDirectoryStream(proc).use { it.toList() }
    } catch (_: IOException) {
        return emptyList()
    }
    return entries.mapNotNull { entry ->
        val pid = entry.name.toLongOrNull()?.takeIf { it != self } ?: return@mapNotNull null
        val executable = try {
            Files.readSymbolicLink(entry.resolve("exe")).toString().removeSuffix(" (deleted)")
        } catch (_: Exception) {
            return@mapNotNull null
        }
        pid.takeIf { Paths.get(executable).startsWith(real) }
    }
}

/** Copies the tree at [source] to [target], which must not exist: with the permissions and times of its files, and its links as links. */
internal fun copyTree(source: Path, target: Path) {
    Files.walkFileTree(source, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.copy(dir, target.resolve(source.relativize(dir).toString()), StandardCopyOption.COPY_ATTRIBUTES)
            return FileVisitResult.CONTINUE
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            val to = target.resolve(source.relativize(file).toString())
            if (attrs.isSymbolicLink) Files.createSymbolicLink(to, Files.readSymbolicLink(file))
            else Files.copy(file, to, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
            return FileVisitResult.CONTINUE
        }
    })
}

/** Deletes the tree at [path], whose links are deleted and not followed; nothing when it is not there. */
internal fun deleteTree(path: Path) {
    if (!path.exists(LinkOption.NOFOLLOW_LINKS)) return
    if (!path.isDirectory(LinkOption.NOFOLLOW_LINKS)) {
        Files.delete(path)
        return
    }
    Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.delete(file)
            return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
            if (exc != null) throw exc
            Files.delete(dir)
            return FileVisitResult.CONTINUE
        }
    })
}

/** What the process that outlives KaTTY does once it has exited: open the installed copy, remove the installation, or finish an update. */
internal sealed interface LinuxExitStep {
    data class Open(val launcher: Path) : LinuxExitStep

    /** The folder of the application, and its menu entry when it is KaTTY's ([desktopEntryLaunches]). */
    data class Remove(val folder: Path, val desktopEntry: Path?) : LinuxExitStep

    /** The previous version, which an update put aside ([old]), is deleted, and the new one opened when [launcher] is given. */
    data class Replace(val old: Path, val launcher: Path?) : LinuxExitStep
}

/**
 * Starts the process that waits for KaTTY ([pid]) to exit, then does [step]: KaTTY cannot delete the folder it runs from, and the copy it opens
 * must not read the state before this one has written it. Its output goes to [log]. The copy that it opens is given the environment of this one
 * without the variables of KaTTY's terminals (`KATTY_…`), in case this one was started from one of them.
 */
internal fun startLinuxFinisher(pid: Long, step: LinuxExitStep, log: Path, shell: String = "/bin/sh", waitSeconds: Int = 120): Process {
    Files.createDirectories(log.parent)
    // The hang-up is ignored while it waits (a KaTTY started from a terminal that closes), and given back to what it opens, which would otherwise
    // ignore it, and so would the shells of its terminals. A KaTTY that still runs when the wait is over (a quit that hangs) is left as it is: the
    // copy it runs from is neither opened twice nor removed from under it.
    val script = """
        trap '' HUP
        i=0
        while kill -0 "${'$'}1" 2>/dev/null && [ ${'$'}i -lt ${'$'}((${'$'}2 * 5)) ]; do sleep 0.2; i=${'$'}((i + 1)); done
        if kill -0 "${'$'}1" 2>/dev/null; then echo "KaTTY ${'$'}1 still runs after ${'$'}2 s: nothing is done"; exit 1; fi
        echo "KaTTY ${'$'}1 has exited"
        case "${'$'}3" in
            open) trap - HUP; echo "Opening ${'$'}4"; exec "${'$'}4" </dev/null >/dev/null 2>&1 ;;
            remove) echo "Removing ${'$'}4"; rm -rf -- "${'$'}4"; if [ -n "${'$'}5" ]; then rm -f -- "${'$'}5"; fi ;;
            replace)
                echo "Deleting the previous version, ${'$'}4"; rm -rf -- "${'$'}4"
                if [ -n "${'$'}5" ]; then trap - HUP; echo "Opening ${'$'}5"; exec "${'$'}5" </dev/null >/dev/null 2>&1; fi ;;
        esac
    """.trimIndent()
    val arguments = when (step) {
        is LinuxExitStep.Open -> listOf("open", step.launcher.toString())
        is LinuxExitStep.Remove -> listOf("remove", step.folder.toString(), step.desktopEntry?.toString().orEmpty())
        is LinuxExitStep.Replace -> listOf("replace", step.old.toString(), step.launcher?.toString().orEmpty())
    }
    val builder = ProcessBuilder(listOf(shell, "-c", script, "katty-finisher", pid.toString(), waitSeconds.toString()) + arguments)
        .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        .redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
    builder.environment().keys.removeIf { it.startsWith("KATTY_") }
    // What the launcher of this KaTTY added to its environment would make the one it opens fail to start.
    withoutLauncherVariables(builder.environment())
    return builder.start()
}
