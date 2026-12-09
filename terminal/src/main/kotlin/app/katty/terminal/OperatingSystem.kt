package app.katty.terminal

import java.io.File
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path

/** Whether the terminal runs on Windows, where what differs only by a value (a path, a shell, a signal) differs. */
internal val isWindows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows")

/** Whether the terminal runs on Linux, where what differs only by a value (a signal, a locale) differs from macOS. */
internal val isLinux: Boolean = System.getProperty("os.name").orEmpty().startsWith("Linux")

/**
 * The shell that a terminal runs when it is given no command: the user's login shell (`$SHELL -l`) on a Unix system, and PowerShell on Windows,
 * PowerShell 7 (`pwsh`) when it is on the `PATH`, else the Windows PowerShell that every Windows has.
 */
public fun defaultShell(): List<String> = if (isWindows) windowsShell() else listOf(userShell(), "-l")

/**
 * The user's shell on a Unix system: `$SHELL`, else the one of the user's entry in `/etc/passwd` on Linux (a session that set no `SHELL`), else
 * zsh, the shell of macOS, or `/bin/sh` on Linux, which every distribution has and few have zsh.
 */
public fun userShell(): String = System.getenv("SHELL")?.takeIf { it.isNotEmpty() }
    ?: if (isLinux) passwdShell(System.getProperty("user.name").orEmpty(), Path.of("/etc/passwd")) ?: "/bin/sh" else "/bin/zsh"

/** The shell of [user] in the `passwd` file [file] (`name:password:uid:gid:gecos:home:shell`), `null` when it has none. */
internal fun passwdShell(user: String, file: Path): String? = try {
    Files.readAllLines(file).asSequence().map { it.split(':') }
        .firstOrNull { it.size >= 7 && it[0] == user }?.get(6)?.takeIf { it.startsWith("/") }
} catch (e: java.io.IOException) {
    null
}

private fun windowsShell(): List<String> {
    val pwsh = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).filter { it.isNotBlank() }
        .mapNotNull { folder -> try { Path.of(folder, "pwsh.exe") } catch (_: InvalidPathException) { null } }
        // Not `File.exists`: the pwsh of the Microsoft Store is an alias of the system (`WindowsApps\pwsh.exe`, a reparse point that the JVM
        // does not follow), which it says is not there, though Windows starts it (measured).
        .firstOrNull { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
    return listOf(pwsh?.toString() ?: "powershell.exe", "-NoLogo")
}

/**
 * Takes out of [environment] what the launcher of the packaged application added to its own, which the programs that it starts must not inherit.
 * On Linux, jpackage's launcher adds the folder of the application's jars to `LD_LIBRARY_PATH` (at its end, after a colon: when there was none, an
 * empty entry first, which is the current folder) and sets `_JPACKAGE_LAUNCHER`, a key of its own: a launcher of jpackage that inherits both takes
 * itself for the one that its first process started, and prints the usage of `java` instead of starting (measured: a KaTTY opened from a terminal of
 * KaTTY, or by its installation). [appPath] is the launcher, `jpackage.app-path`, whose folder of jars is `lib/app`; without it the path is kept.
 */
public fun withoutLauncherVariables(environment: MutableMap<String, String>, appPath: String? = System.getProperty("jpackage.app-path")) {
    environment.remove("_JPACKAGE_LAUNCHER")
    val jars = appPath?.let { path ->
        try {
            Path.of(path).toAbsolutePath().normalize().parent?.parent?.resolve("lib")?.resolve("app")
        } catch (_: InvalidPathException) {
            null
        }
    } ?: return
    val libraries = environment["LD_LIBRARY_PATH"] ?: return
    val kept = libraries.split(':').filter { entry ->
        entry.isNotEmpty() && try { Path.of(entry).toAbsolutePath().normalize() != jars } catch (_: InvalidPathException) { true }
    }
    // What the launcher made of no `LD_LIBRARY_PATH` (`:<jars>`) is none again; an empty entry of the user's own goes with it.
    if (kept.isEmpty()) environment.remove("LD_LIBRARY_PATH") else environment["LD_LIBRARY_PATH"] = kept.joinToString(":")
}
