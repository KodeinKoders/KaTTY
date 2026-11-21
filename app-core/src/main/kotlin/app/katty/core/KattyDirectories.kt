package app.katty.core

import java.nio.file.Path
import java.nio.file.Paths

/**
 * Where KaTTY keeps what it writes: the state of the application, the geometry of its window, and the directory that the usage commands of the agents run in.
 *
 * @param support The directory of the application's files. It is created when something is written in it.
 */
public class KattyDirectories(public val support: Path) {
    /** What is saved of the projects, the workspaces and the settings. */
    public val stateFile: Path get() = support.resolve("state.json")

    /** Where the window was, how big and in which mode: not in the state file, which it would make change at every move. */
    public val windowFile: Path get() = support.resolve("window.json")

    /** Where the board window was, how big and in which mode: the main window's own file is [windowFile]. */
    public val boardWindowFile: Path get() = support.resolve("board-window.json")

    /** The last projects that were opened, for "Open recent": a history of its own, which the state file does not hold. */
    public val recentProjectsFile: Path get() = support.resolve("recent-projects.json")

    /** Where the agent usage window was, how big and in which mode, when the usage is shown in a window. */
    public val usageWindowFile: Path get() = support.resolve("usage-window.json")

    /** Where the settings window was, how big and in which mode. */
    public val settingsWindowFile: Path get() = support.resolve("settings-window.json")

    /**
     * The directory that the commands of the agents that report their usage run in. `claude -p` records a session for the directory it
     * runs in, which must not be one of the user's projects.
     */
    public val usageDirectory: Path get() = support.resolve("usage")

    /**
     * Where the scripts of the shell integration are, which the shells that KaTTY starts read: not a temporary directory, which macOS cleans
     * of what is not used for a few days, and a zsh pointed to one that is gone reads none of the user's files.
     */
    public val shellIntegration: Path get() = support.resolve("shell-integration")

    /** What the terminals showed, one file for each, for the next launch (see [TerminalSnapshotStore]). */
    public val snapshots: Path get() = support.resolve("snapshots")

    /** The disk image of a new version while it is downloaded and checked, when the application last looked for one, and the log of the last install. */
    public val updates: Path get() = support.resolve("updates")

    public companion object {
        /** The system property that changes the directory, for tests and for running a second copy of the application. */
        public const val PROPERTY: String = "katty.support"

        /**
         * `~/Library/Application Support/KaTTY` on macOS, `%APPDATA%\KaTTY` on Windows, `$XDG_DATA_HOME/KaTTY` or `~/.local/share/KaTTY`
         * elsewhere, unless [PROPERTY] says another one.
         */
        public fun default(): KattyDirectories {
            System.getProperty(PROPERTY)?.takeIf { it.isNotBlank() }?.let { return KattyDirectories(Paths.get(it)) }
            val home = Paths.get(System.getProperty("user.home"))
            val support = if (isMacOs) {
                home.resolve("Library").resolve("Application Support").resolve("KaTTY")
            } else if (isWindows) {
                (System.getenv("APPDATA")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) } ?: home.resolve("AppData").resolve("Roaming")).resolve("KaTTY")
            } else {
                (System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) } ?: home.resolve(".local").resolve("share")).resolve("KaTTY")
            }
            return KattyDirectories(support)
        }
    }
}
