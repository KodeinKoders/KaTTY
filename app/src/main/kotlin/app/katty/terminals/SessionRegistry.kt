package app.katty.terminals

import androidx.compose.ui.focus.FocusRequester
import app.katty.core.Agent
import app.katty.core.CursorShape
import app.katty.core.EnvironmentChange
import app.katty.core.claudeConfigDirectory
import app.katty.core.EnvironmentResolution
import app.katty.core.Environments
import app.katty.core.environmentOf
import app.katty.core.GitInfo
import app.katty.core.GitReader
import app.katty.core.KattyState
import app.katty.core.KattyStore
import app.katty.core.RestorePolicy
import app.katty.core.SessionLookups
import app.katty.core.Settings
import app.katty.core.ShellLaunch
import app.katty.core.runArgv
import app.katty.core.TerminalId
import app.katty.core.TerminalSnapshotStore
import app.katty.core.TerminalSpec
import app.katty.core.apartFromOthers
import app.katty.core.isWindows
import app.katty.core.sessionOf
import app.katty.core.restartDirectory
import app.katty.core.toRunning
import app.katty.core.toTyped
import app.katty.terminal.TerminalCursorShape
import app.katty.terminal.TerminalSession
import app.katty.terminal.TerminalSnapshot
import app.katty.terminal.TerminalSnapshotException
import app.katty.terminal.TerminalTheme
import app.katty.terminal.themes.ITermColorSchemes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path
import app.katty.terminal.TerminalEvent
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val logger = LoggerFactory.getLogger("app.katty.terminals.SessionRegistry")

/**
 * A terminal of the store as it runs: its session, or why there is none, and what gives it the keyboard focus.
 *
 * @param session `null` when the shell could not be started.
 * @param failure What went wrong then.
 * @param generation Which shell of the terminal this is: it changes when the shell is started again, so that what shows it is made again.
 */
class TerminalHandle(
    val id: TerminalId,
    val session: TerminalSession?,
    val failure: String? = null,
    val generation: Int = 0,
    /** The name of the shell that runs, as its executable is called: `zsh`. */
    val shellName: String = "zsh",
    /** What the shell that runs is called for the user (`Git Bash`, `zsh`), which an AI is told when it is asked for a command. */
    val shellLabel: String = shellName,
) {
    val focus: FocusRequester = FocusRequester()

    internal val gitState = MutableStateFlow<GitInfo?>(null)

    internal val processState = MutableStateFlow<String?>(null)

    /** The program that has the terminal now (`emacs`, or the shell's own name at its prompt), `null` when it is not known. */
    val processName: StateFlow<String?> get() = processState

    /**
     * The branch, worktree or commit that the terminal is in: the one of the directory of the program that runs, else of the shell's. `null` when it
     * is not in a repository.
     */
    val git: StateFlow<GitInfo?> get() = gitState
}

/**
 * The shells of the terminals: there is one session for each terminal of the store, in whatever workspace and project, as long as the
 * terminal is there. A shell goes on running when its workspace is not the one shown, which is the point of keeping them.
 *
 * The registry follows the store: [sync] starts the sessions of the terminals that are new, closes the ones of the terminals that are
 * gone, and gives each session its color scheme. It also tells the store where each shell goes, so that a terminal that is started again
 * starts there.
 *
 * A shell is started on [starter], not on the thread that calls [sync] (the UI's: starting a program and reading a color scheme take a moment, and
 * a folder on a network drive longer), and its handle is in [handles] once it has started: a terminal has none for that moment. A terminal that
 * is gone, or started again, before its shell has started has that shell closed.
 *
 * @param start Starts the shell of a terminal. Tests give their own program.
 * @param loadTheme The colors of a color scheme, `null` when it cannot be read. Each one is read once.
 * @param shellIntegration Where the scripts of the shell integration are kept (see [TerminalSession.start]).
 * @param snapshots Where what the terminals showed is kept (while `Settings.restoreContents` is on): a terminal that starts with one has its screen
 * and history back, under a line that says it is restored, and its shell below. They are saved every [autosaveMillis] for the terminals that changed,
 * and when the registry is closed. The snapshot of a terminal that is gone, or that is started again by the user, is deleted. What a terminal that is
 * closed and can be opened again (`KattyStore.reopenableTerminals`) showed is kept **in memory** instead, for as long as it can, and the terminal that
 * comes back starts with it. The terminals of a project that was removed and whose state is kept ([savedTerminals]) have theirs **saved** in its file as
 * their shells are closed, and kept until that state is dropped: a project that is opened again as it was starts its terminals from them.
 * @param startRestored Starts the shell of a terminal that has a snapshot, which [start] starts without.
 * @param starter Where the shells are started and the color schemes read. Tests give one that does it at once, on the caller's thread.
 * @param savedTerminals The terminals of the projects that were removed and whose state is kept (`RecentProjects.savedTerminals`), which have that set
 * before their project is gone from the store.
 * @param startRun Starts the command of a run terminal ([runs]) in a directory.
 * @param resolveEnvironment What the environment of a workspace (see `Environments`), by its name, changes in the environment of its shells, read
 * each time a shell starts: a file that was edited is read again. Tests give their own folders.
 * @param shellLaunch The shell that a terminal starts with the settings (`Settings.shell`), decided each time a shell starts: a change of the
 * setting is for the shells that start after it.
 */
class SessionRegistry(
    private val store: KattyStore,
    private val scope: CoroutineScope,
    private val loadTheme: (String) -> TerminalTheme? = ::loadColorScheme,
    shellIntegration: Path? = null,
    private val starter: CoroutineDispatcher = Dispatchers.IO,
    private val shellLaunch: (Settings) -> ShellLaunch = ShellCatalog::launch,
    private val start: (TerminalSpec, TerminalTheme?, EnvironmentChange) -> TerminalSession = { spec, theme, environment ->
        val settings = store.state.value.settings
        startShell(spec, theme, shellIntegration, settings, environment, shellLaunch(settings))
    },
    private val snapshots: TerminalSnapshotStore? = null,
    private val startRestored: (TerminalSpec, TerminalTheme?, TerminalSnapshot, EnvironmentChange) -> TerminalSession = { spec, theme, snapshot, environment ->
        val settings = store.state.value.settings
        startShell(spec, theme, shellIntegration, settings, environment, shellLaunch(settings), snapshot)
    },
    private val autosaveMillis: Long = AUTOSAVE_MS,
    private val savedTerminals: StateFlow<Set<TerminalId>> = MutableStateFlow(emptySet()),
    private val startRun: (command: String, directory: String, TerminalTheme?, EnvironmentChange) -> TerminalSession = { command, directory, theme, environment ->
        val settings = store.state.value.settings
        startCommand(command, directory, theme, settings, environment, shellLaunch(settings))
    },
    private val resolveEnvironment: (String?) -> EnvironmentResolution = { Environments.resolve(it, store.state.value.settings.environmentDirectories) },
) {
    private val mutableHandles = MutableStateFlow<Map<TerminalId, TerminalHandle>>(emptyMap())

    init {
        // What the terminals show is kept as it changes, so that a crash restores it as well as a quit does.
        if (snapshots != null) {
            scope.launch {
                while (isActive) {
                    delay(autosaveMillis)
                    autosave()
                    // What the closed terminals showed, once they cannot be opened again.
                    val wanted = store.state.value.allTerminals().map { it.terminal.id }.toSet()
                    synchronized(this@SessionRegistry) { forgetClosedContents(wanted) }
                }
            }
            // The snapshots of the saved terminals that are dropped (a project opened fresh, or that left the recent list) are deleted. The store's
            // terminals as they are now, not as the last sync saw them: a project that is restored is in the store before its state is dropped.
            scope.launch {
                savedTerminals.collect {
                    synchronized(this@SessionRegistry) {
                        if (contentsKept == true) keepSnapshots(store.state.value.allTerminals().map { it.terminal.id }.toSet())
                    }
                }
            }
        }
    }

    /** Every terminal that is running, by its id. */
    val handles: StateFlow<Map<TerminalId, TerminalHandle>> get() = mutableHandles

    private val mutableProcessNames = MutableStateFlow<Map<TerminalId, String?>>(emptyMap())

    /**
     * The program that has each terminal (`claude`, or the shell's own name at its prompt), which is what each handle's [TerminalHandle.processName]
     * says, all in one place for the ones that want them all: the board tells the terminals that run an agent by it.
     */
    val processNames: StateFlow<Map<TerminalId, String?>> get() = mutableProcessNames

    private val mutableGitInfos = MutableStateFlow<Map<TerminalId, GitInfo?>>(emptyMap())

    // What tells the terminals that their working tree changed, and what git says of each tree, read once for all its terminals.
    private val gitWatcher = GitTreeWatcher()
    private val gitTrees = GitTrees(scope, gitWatcher::watch)

    /**
     * Where each terminal is in git (`null` for one that is not in a repository), which is what each handle's [TerminalHandle.git] says, all in one
     * place for the ones that want them all: a workspace says the branch that its terminals share.
     */
    val gitInfos: StateFlow<Map<TerminalId, GitInfo?>> get() = mutableGitInfos

    // What each session follows, the scheme it has now, and the generation of the shell that is being started for each terminal. Under the
    // registry's monitor: a shell that has started is published from [starter].
    private val followers = HashMap<TerminalId, Job>()

    // Whether the followers of each session may still write: they are cancelled when it stops, but a poll that is between two suspensions goes on
    // to its writes. Checked and cleared under the flag's own monitor, so that nothing is written once [stop] has returned.
    private val alive = HashMap<TerminalId, AtomicBoolean>()
    private val schemes = HashMap<TerminalId, String>()

    // The shell that is being started for each terminal, by a number of its own: a terminal that is closed and opened again before the first has
    // started has the same id and generation, and the first must not be taken for the second.
    private val starting = HashMap<TerminalId, Long>()
    private var starts = 0L

    // What the terminals that were closed and can be opened again showed, made when they were closed (`null` when it could not be), compressed: a few
    // dozen kB for megabytes of history, and a workspace that is closed may have many terminals. In memory, never in a file. Under the monitor.
    private val closedContents = HashMap<TerminalId, CompletableDeferred<ByteArray?>>()
    private var visible: Set<TerminalId>? = null
    private var generations = HashMap<TerminalId, Int>()
    private var closed = false

    // The terminals whose snapshots are kept (in the store, or saved with a removed project), as they were last seen, and whether what they showed is kept (`Settings.restoreContents`).
    private var snapshotsWanted: Set<TerminalId>? = null
    private var contentsKept: Boolean? = null

    // What each terminal's content was when its snapshot was last saved: a terminal that has not changed is not saved again. Under the monitor.
    private val savedVersions = HashMap<TerminalId, Long>()

    // What the sessions have been given of the settings of the terminals: a change is given to the ones that are running.
    private var preferences: TerminalPreferences? = null

    // The color schemes that were read, by name: a change of the default one is given to every terminal.
    private val themes = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<TerminalTheme>>()

    private fun theme(name: String): TerminalTheme? = themes.computeIfAbsent(name) { java.util.Optional.ofNullable(loadTheme(it)) }.orElse(null)

    /**
     * The run terminals of the workspaces (see [RunTerminals]): their sessions take the settings of the terminals, and the color scheme of the
     * application's theme, as the terminals that have none of their own do.
     */
    val runs: RunTerminals = RunTerminals(scope, starter) { workspace, command, directory ->
        val environment = environmentChange(store.state.value.environmentOf(workspace), "the run of ${workspace.value}")
        startRun(command, directory, theme(store.state.value.settings.colorScheme(dark)), environment)
    }

    /**
     * What the environment [name] changes for the shells that start with it, read now: nothing for none, or one that has no file (which is logged).
     * The shell is told the name of the environment that it has (see [EnvironmentChange.named]), and none for a standard one, a missing one
     * included. Only names are logged, never values.
     */
    private fun environmentChange(name: String?, of: String): EnvironmentChange = when (val resolution = resolveEnvironment(name)) {
        EnvironmentResolution.Standard -> resolution.change.named(null)
        is EnvironmentResolution.Missing -> {
            logger.warn("The environment {} of {} has no file: it starts without it", resolution.name, of)
            resolution.change.named(null)
        }
        is EnvironmentResolution.Resolved -> {
            for (problem in resolution.problems) logger.info("Environment {}: {} at {}:{}{}", resolution.name, problem.kind, problem.file, problem.line ?: "-", problem.variable?.let { " ($it)" }.orEmpty())
            logger.info("Environment {} for {}: {} variables, {} taken out", resolution.name, of, resolution.change.variables.size, resolution.change.unset.size)
            resolution.change.named(resolution.name)
        }
    }

    // The scheme that the runs were last given.
    private var runScheme: String? = null

    /** The environments that the folders of the settings have, for the menus, the settings and the badges of both windows. */
    val environments: EnvironmentCatalog = EnvironmentCatalog(scope, { store.state.value.settings.environmentDirectories })

    // The folders of the environments at the last sync: the catalog is read again when they change.
    private var environmentDirectories: List<String>? = null

    // The `CLAUDE_CONFIG_DIR` that the shell of each terminal was started with (see [claudeConfigDir]). Under the monitor.
    private val claudeDirs = HashMap<TerminalId, String?>()

    // What a terminal that is started again with another environment had before.
    private class Before(val claudeConfigDir: String?)

    // Whether the application was dark at the last sync: the terminals that have no scheme of their own take the one of that mode, and so does one
    // that is started again.
    @Volatile
    private var dark = false

    /**
     * Makes the sessions match the terminals of [state]: the shells of the new ones are started, the ones that are gone are closed. The terminals
     * that have no color scheme of their own take the one of the settings for a [dark] or a light application, and are given the other when it
     * changes.
     */
    @Synchronized
    fun sync(state: KattyState, dark: Boolean = false) {
        this.dark = dark
        val terminals = state.allTerminals()
        val wanted = terminals.map { it.terminal.id }.toSet()
        val current = mutableHandles.value
        var next = current

        syncSnapshots(wanted, state.settings.restoreContents)

        if (state.settings.environmentDirectories != environmentDirectories) {
            if (environmentDirectories != null) environments.refresh()
            environmentDirectories = state.settings.environmentDirectories
        }

        forgetClosedContents(wanted)

        val settingsPreferences = state.settings.toPreferences()
        if (settingsPreferences != preferences) {
            val before = preferences
            preferences = settingsPreferences
            for (handle in current.values) handle.session?.apply(settingsPreferences, before)
            for (run in runs.terminals.value.values) run.session?.apply(settingsPreferences, before)
        }
        // A run belongs to its workspace, and follows the theme of the application.
        runs.keepOnly(state.projects.flatMap { project -> project.workspaces.map { it.id } }.toSet())
        val defaultScheme = state.settings.colorScheme(dark)
        if (runScheme != defaultScheme) {
            val first = runScheme == null
            runScheme = defaultScheme
            val sessions = runs.terminals.value.values.mapNotNull { it.session }
            if (!first && sessions.isNotEmpty()) scope.launch(starter) { theme(defaultScheme)?.let { theme -> sessions.forEach { it.setTheme(theme) } } }
        }

        for (id in current.keys - wanted) {
            next = next - id
            stop(current.getValue(id))
        }
        // A shell that is being started for a terminal that is gone is closed when it has started.
        starting.keys.retainAll(wanted)
        // And which shell a terminal that is gone was at: not in [stop], since [restart] reads it after stopping the old shell.
        generations.keys.retainAll(wanted)
        claudeDirs.keys.retainAll(wanted)
        for (place in terminals) {
            val id = place.terminal.id
            val scheme = place.terminal.colorScheme ?: state.settings.colorScheme(dark)
            if (id !in current && id !in starting) {
                // Where it starts is only worked out for a terminal that is new: it asks the file system.
                begin(startingPlace(place.terminal, place.project.directory), scheme, generations[id] ?: 0, place.workspace.environment)
            } else if (schemes[id] != scheme) {
                schemes[id] = scheme
                current[id]?.session?.let { session -> scope.launch(starter) { theme(scheme)?.let(session::setTheme) } }
            }
        }
        if (next !== current) mutableHandles.value = next
        applyVisibility()
    }

    // What the snapshots follow of the store: the ones of the terminals that are gone are deleted, and all of them when the setting is turned off.
    // Under the monitor; the files are touched on [starter].
    private fun syncSnapshots(wanted: Set<TerminalId>, keep: Boolean) {
        val store = snapshots ?: return
        if (keep != contentsKept) {
            contentsKept = keep
            if (!keep) {
                savedVersions.clear()
                closedContents.clear()
                scope.launch(starter) { store.clear() }
            }
        }
        if (keep) keepSnapshots(wanted)
    }

    // Deletes the snapshots of the terminals that are neither in the store ([wanted]) nor saved with a project, when that changed. Under the monitor.
    private fun keepSnapshots(wanted: Set<TerminalId>) {
        val store = snapshots ?: return
        val kept = wanted + savedTerminals.value
        if (kept != snapshotsWanted) {
            snapshotsWanted = kept
            scope.launch(starter) { store.keepOnly(kept) }
        }
    }

    // Saves the snapshot of each terminal whose content is not what it was when it was last saved: the terminals do not wait for it.
    private suspend fun autosave() {
        val store = snapshots ?: return
        if (contentsKept != true) return
        val due = synchronized(this) {
            mutableHandles.value.mapNotNull { (id, handle) ->
                val session = handle.session ?: return@mapNotNull null
                val version = session.contentVersion()
                if (savedVersions[id] == version) null else Triple(id, session, version)
            }
        }
        for ((id, session, version) in due) {
            val saved = withContext(Dispatchers.IO) { saveSnapshot(store, id, session) }
            if (saved) synchronized(this) { if (mutableHandles.value[id]?.session === session && contentsKept == true) savedVersions[id] = version }
        }
    }

    // The snapshot of [session], saved. `false` when it could not be made (a program in the middle of a long sequence) or written.
    private fun saveSnapshot(store: TerminalSnapshotStore, id: TerminalId, session: TerminalSession): Boolean = try {
        store.save(id, session.snapshot())
    } catch (e: TerminalSnapshotException) {
        logger.info("No snapshot of {}: {}", id.value, e.message)
        false
    }

    // The snapshot that a terminal that starts is made from, if it has one and what the terminals showed is kept: what it showed when it was closed,
    // for one that is opened again, else its file.
    private suspend fun snapshotOf(id: TerminalId): TerminalSnapshot? {
        // It is made as the old shell is closed, which takes a few milliseconds: one that is never made does not keep the terminal from starting.
        val closed = synchronized(this) { closedContents.remove(id) }?.let { withTimeoutOrNull(CLOSED_SNAPSHOT_WAIT_MS) { it.await() } }
        if (!store.state.value.settings.restoreContents) return null
        return closed?.let { decompressed(id, it) } ?: snapshots?.load(id)
    }

    // The snapshot that [bytes] are, compressed; `null` when they cannot be read.
    private fun decompressed(id: TerminalId, bytes: ByteArray): TerminalSnapshot? = try {
        TerminalSnapshot.fromByteArray(GZIPInputStream(bytes.inputStream()).use { it.readBytes() })
    } catch (e: Exception) {
        logger.warn("What {} showed when it was closed cannot be read", id.value, e)
        null
    }

    // Lets go of what the closed terminals showed once they cannot be opened again: not of one that was opened again and whose shell is to start with
    // it, which is in the store ([wanted]) and has no handle yet. Under the monitor.
    private fun forgetClosedContents(wanted: Set<TerminalId>) {
        if (closedContents.isEmpty()) return
        closedContents.keys.retainAll(store.reopenableTerminals() + (wanted - mutableHandles.value.keys))
    }

    /** The terminals whose content is kept since they were closed, so that it comes back if they are opened again. */
    @Synchronized
    internal fun closedContentsKept(): Set<TerminalId> = closedContents.keys.toSet()

    /** The color scheme that the terminal [id] is given. */
    @Synchronized
    internal fun schemeOf(id: TerminalId): String? = schemes[id]

    /** Shows the sessions of [ids] and pauses the others: what is not on the screen does not need frames. */
    @Synchronized
    fun setVisible(ids: Set<TerminalId>) {
        visible = ids
        applyVisibility()
    }

    private fun applyVisibility() {
        val shown = visible ?: return
        for ((id, handle) in mutableHandles.value) handle.session?.setVisible(id in shown)
    }

    /** Ends the shell of the terminal and starts another in its place: what "Reopen shell" does. */
    @Synchronized
    fun restart(id: TerminalId) {
        val state = store.state.value
        val location = state.locate(id) ?: return
        // At the root of the project, or of the worktree it was in: a new shell starts where the work is, not in the folder the last one was in.
        val directory = restartDirectory(location.project.directory, location.terminal.directory)
        if (directory != location.terminal.directory) store.setDirectory(id, directory)
        val spec = startingPlace(location.terminal.copy(directory = directory), location.project.directory).copy(running = null)
        val old = mutableHandles.value[id] ?: return
        stop(old)
        // And a plain one has none of what the old one showed, which must be gone before the new one starts (stop deletes it on another thread).
        snapshots?.delete(id)
        // A new shell is a plain one: what ran over the old is not started again. After the old one's poll can write no more.
        store.setRunning(id, null)
        mutableHandles.value = mutableHandles.value - id
        val generation = (generations[id] ?: 0) + 1
        generations[id] = generation
        begin(spec, spec.colorScheme ?: state.settings.colorScheme(dark), generation, location.workspace.environment)
        applyVisibility()
    }

    /**
     * Ends the shells of the terminals [ids] and starts others in their places, with the environment that their workspaces have now: what changing
     * the environment of a workspace does. Unlike [restart], each one goes on where it was: in its folder, with what it showed, and with the program
     * that ran over its shell typed again, as at launch (an agent comes back on its conversation).
     */
    @Synchronized
    fun restartWithEnvironment(ids: Collection<TerminalId>) {
        val state = store.state.value
        for (id in ids) {
            val location = state.locate(id) ?: continue
            val old = mutableHandles.value[id]
            // One whose shell is still starting is started again too: the one that starts is closed when it has (its token is not the latest).
            if (old == null && id !in starting) continue
            val spec = startingPlace(location.terminal, location.project.directory)
            // What it shows is given to the new shell; [stop] also leaves what ran over it in the store, since its poll can write no more.
            if (old != null) {
                stop(old, keepContents = true)
                mutableHandles.value = mutableHandles.value - id
            }
            val generation = (generations[id] ?: 0) + 1
            generations[id] = generation
            begin(spec, spec.colorScheme ?: state.settings.colorScheme(dark), generation, location.workspace.environment, Before(claudeDirs[id]))
        }
        applyVisibility()
    }

    /**
     * Closes every session: the application is quitting. The followers are cancelled first, so that the shells ending does not clear what
     * ran over them. The sessions are closed together, off the calling thread, which waits for them for [CLOSE_ALL_TIMEOUT_MS] at most: each
     * one waits for its program to end.
     */
    fun close() {
        val all = synchronized(this) {
            closed = true
            starting.clear()
            alive.values.forEach { flag -> synchronized(flag) { flag.set(false) } }
            alive.clear()
            followers.values.forEach { it.cancel() }
            followers.clear()
            gitWatcher.close()
            mutableHandles.value.also { mutableHandles.value = emptyMap() }
        }
        // The commands that run are stopped with the shells.
        val sessions = all.values.mapNotNull { it.session } + runs.close()
        // What the terminals show now, before their shells are ended, for the next launch.
        snapshots?.takeIf { contentsKept == true }?.let { store -> saveAll(store, all) }
        val closed = CountDownLatch(sessions.size)
        for (session in sessions) {
            thread(name = "katty-close-session", isDaemon = true) {
                try {
                    session.close()
                } finally {
                    closed.countDown()
                }
            }
        }
        if (!closed.await(CLOSE_ALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)) logger.warn("Some sessions did not close within {}ms", CLOSE_ALL_TIMEOUT_MS)
    }

    // Starts the shell of [place] on [starter], with the [environment] of its workspace, and publishes its handle once it has started, if the terminal
    // still wants it. Under the monitor.
    private fun begin(place: TerminalSpec, scheme: String, generation: Int, environment: String?, before: Before? = null) {
        schemes[place.id] = scheme
        val token = ++starts
        starting[place.id] = token
        scope.launch(starter) {
            // Read when it starts, not under the monitor: it reads files.
            val change = environmentChange(environment, place.id.value)
            val claudeDir = claudeConfigDir(change)
            // A Claude Code started again under another account would not find its conversation, which is the other account's: it starts a new one.
            val running = place.running
            val spec = if (before != null && running?.agent == Agent.CLAUDE.id && running.agentSession != null && before.claudeConfigDir != claudeDir) {
                place.copy(running = running.copy(agentSession = null)).also { store.setRunning(place.id, it.running) }
            } else {
                place
            }
            val started = try {
                Result.success(startWithContents(spec, theme(scheme), change))
            } catch (e: Exception) {
                logger.error("Could not start the shell of {}", spec.id.value, e)
                Result.failure(e)
            }
            val session = started.getOrNull()
            val wanted = synchronized(this@SessionRegistry) {
                // The terminal is gone, was started again, or the application quits: this shell is nobody's.
                if (closed || starting[spec.id] != token) {
                    false
                } else {
                    starting.remove(spec.id)
                    if (session != null) claudeDirs[spec.id] = claudeDir
                    val handle = session?.let { follow(spec, it, generation, claudeDir) }
                        ?: TerminalHandle(spec.id, null, started.exceptionOrNull()?.let { it.message ?: it.toString() }, generation)
                    // What was chosen while it started: the settings as they are now, not as the last sync saw them.
                    session?.apply(store.state.value.settings.toPreferences(), null)
                    // A scheme that was chosen while it started.
                    schemes[spec.id]?.takeIf { it != scheme }?.let { latest -> session?.let { s -> scope.launch(starter) { theme(latest)?.let(s::setTheme) } } }
                    mutableHandles.update { it + (spec.id to handle) }
                    applyVisibility()
                    true
                }
            }
            if (!wanted) session?.close()
        }
    }

    // Starts the shell of [spec], with what the terminal showed when there is a snapshot of it. A snapshot that cannot be restored is deleted, and the shell
    // starts without it: a terminal never fails to start for its history.
    private suspend fun startWithContents(spec: TerminalSpec, theme: TerminalTheme?, environment: EnvironmentChange): TerminalSession {
        val snapshot = snapshotOf(spec.id) ?: return start(spec, theme, environment)
        return try {
            startRestored(spec, theme, snapshot, environment)
        } catch (e: TerminalSnapshotException) {
            logger.warn("The snapshot of {} could not be restored: its shell starts without it", spec.id.value, e)
            snapshots?.delete(spec.id)
            start(spec, theme, environment)
        }
    }

    // The handle of the shell that started, with what follows it. Under the monitor.
    // [claudeConfigDir] is the `CLAUDE_CONFIG_DIR` that the shell was started with, where a Claude Code that runs in it keeps its sessions.
    private fun follow(spec: TerminalSpec, session: TerminalSession, generation: Int, claudeConfigDir: String?): TerminalHandle {
        val launch = shellLaunch(store.state.value.settings)
        val handle = TerminalHandle(spec.id, session, generation = generation, shellName = launch.name, shellLabel = launch.label)
        // Where the shell goes is where it starts the next time.
        val flag = AtomicBoolean(true).also { alive[spec.id] = it }
        // What the followers write, only while the session is followed.
        val whileFollowed = { write: () -> Unit -> synchronized(flag) { if (flag.get()) write() } }
        // The directory of the program that has the terminal, which may not be the shell's (an agent that works in another folder); `null` at the prompt.
        val programDirectory = MutableStateFlow<String?>(null)
        followers[spec.id] = scope.launch {
            // The session that an OpenCode in this terminal last reported working or waiting: it reports a record for each of those, with the
            // session's id as its id, and takes it off when the session rests, so it is kept here. It is the terminal's own session, which a
            // directory and times are not when two run in one. It goes when the shell has the terminal again.
            val reportedSession = java.util.concurrent.atomic.AtomicReference<String?>(null)
            launch {
                session.programStatus.collect { records -> records.sessionOf(Agent.OPENCODE)?.let(reportedSession::set) }
            }
            launch { session.workingDirectory.filterNotNull().collect { store.setDirectory(spec.id, it) } }
            // What runs in the terminal is its name: asked often, since it takes two system calls and a shell tells nothing when a program ends.
            launch {
                // A terminal that is restored starts as a shell, which is at its prompt for a moment before it has typed the program: that is not
                // the program having ended, and what is kept of it stays until the program has been seen again, or for [RESTORE_GRACE_MS].
                var graceUntil = if (spec.running != null) System.nanoTime() + RESTORE_GRACE_MS * 1_000_000 else 0L
                // The session that a restored agent came back on: a conversation that has had no new message since is not the newest of its directory,
                // so it is kept for that program (the first of the agent that is seen), and not for another that is started after it.
                val resumed = spec.running?.takeIf { it.agent != null }?.let { it.agent to it.agentSession }
                var resumedPid = 0
                // Finding the conversation of an agent reads its files: it is done again every few seconds, not at every poll.
                val lookups = SessionLookups()
                while (isActive) {
                    // The shell ended (after `exec vim`, the program was the shell): nothing runs over it any more, and nothing is to be started
                    // again over it at the next launch. Quitting cancels this before it closes the sessions, which keeps what ran then.
                    if (session.exited.value != null) {
                        whileFollowed { store.setRunning(spec.id, null) }
                        break
                    }
                    val systemName = session.foregroundProcessName()
                    // A program that is a script has its interpreter's name (Aider is `Python`): the agent that it is says its own.
                    val command = if (systemName != null) withContext(Dispatchers.IO) { session.foregroundCommand() } else null
                    // A program that is a script has its interpreter's name (Aider is `Python`), and one that renames its process to the path it was
                    // started with (OpenCode 1) has one that the system cuts: its command line says which agent it is.
                    val name = Agent.executableOf(systemName, command?.argv)
                    handle.processState.value = name
                    programDirectory.value = command?.directory
                    if (name == null || name == handle.shellName) reportedSession.set(null)
                    if (mutableProcessNames.value[spec.id] != name || spec.id !in mutableProcessNames.value) whileFollowed { mutableProcessNames.update { it + (spec.id to name) } }
                    // What the program is, to be started again: with what the shell is for the program that is not there (a name that is not known says nothing).
                    if (name != null) {
                        var running = command?.let { withContext(Dispatchers.IO) { it.toRunning(reportedSession = reportedSession.get(), lookups = lookups, claudeConfigDir = claudeConfigDir) } }
                        // An agent that only guesses its conversation by its directory cannot tell it from another's when another terminal runs the same agent there:
                        // it comes back on none (an OpenCode, unless it reported its session, guesses as well).
                        var ambiguous = false
                        if (running != null) {
                            val agent = running.agent?.let(Agent::byId)
                            val guessed = agent?.byDirectory == true || (agent == Agent.OPENCODE && reportedSession.get() == null)
                            val others = store.state.value.allTerminals().filter { it.terminal.id != spec.id }.map { it.terminal.running }
                            val apart = running.apartFromOthers(others, guessed)
                            ambiguous = apart != running
                            running = apart
                        }
                        // omp says itself what session its terminal is in, and `fresh` for none (after `/new`), and a Cursor agent whose chat is empty is the same: not
                        // knowing is not what that is, so the session it came back on is not put back.
                        if (command != null && running != null && resumed?.second != null && running.agent == resumed.first && running.agent != Agent.OMP.id && running.agent != Agent.CURSOR.id &&
                            // What an Aider comes back on is the chat of the directory, and the other Aider loads the same one: it is not the one that was resumed.
                            !(ambiguous && running.agent == Agent.AIDER.id)
                        ) {
                            if (resumedPid == 0) resumedPid = command.pid
                            // An OpenCode that has not worked has said nothing of its session, and its directory only says the newest one: that may be another
                            // OpenCode's, so the session it came back on stays until it says its own.
                            val guessed = running.agent == Agent.OPENCODE.id && reportedSession.get() == null
                            if (command.pid == resumedPid && (running.agentSession == null || guessed)) running = running.copy(agentSession = resumed.second)
                        }
                        if (command != null) graceUntil = 0L
                        if (running != null || System.nanoTime() >= graceUntil) whileFollowed { store.setRunning(spec.id, running) }
                    }
                    delay(PROCESS_POLL_MS)
                }
            }
            // What the shell wrote stays on the screen, and says that it is over.
            launch {
                session.exited.filterNotNull().first()
                session.writeToScreen("\r\n[Process completed]\r\n")
            }
            // Where the terminal is in git: the working tree of the directory of the program that runs, else of the shell's, found again when
            // either changes. What git says of the tree is read and followed by [gitTrees], for all of its terminals: when its files change (an
            // agent or an IDE edits them, a branch is checked out, while the shell says nothing), and when a command ends here.
            val follower = this
            var lease: GitTrees.Lease? = null
            var publishing: Job? = null
            val publish = { info: GitInfo? ->
                handle.gitState.value = info
                whileFollowed { mutableGitInfos.update { it + (spec.id to info) } }
            }
            try {
                var first = true
                merge(
                    session.workingDirectory.map { false }, programDirectory.map { false },
                    session.events.filterIsInstance<TerminalEvent.CommandFinished>().map { true },
                ).collect { commandEnded ->
                    val directory = Path.of(programDirectory.value ?: session.workingDirectory.value ?: spec.directory)
                    val tree = withContext(Dispatchers.IO) { GitReader.locate(directory) }
                    if (first || tree?.root != lease?.tree?.root) {
                        first = false
                        publishing?.cancel()
                        lease?.close()
                        val held = tree?.let(gitTrees::acquire)
                        lease = held
                        if (held == null) publish(null) else publishing = follower.launch { held.info.collect { publish(it) } }
                    } else if (commandEnded) {
                        lease?.refresh()
                    }
                }
            } finally {
                publishing?.cancel()
                lease?.close()
            }
        }
        return handle
    }

    // Saves the snapshot of every terminal together, on threads of their own, waiting [CLOSE_ALL_TIMEOUT_MS] at most: the application is quitting.
    private fun saveAll(store: TerminalSnapshotStore, handles: Map<TerminalId, TerminalHandle>) {
        val withSessions = handles.mapNotNull { (id, handle) -> handle.session?.let { id to it } }
        val done = CountDownLatch(withSessions.size)
        for ((id, session) in withSessions) {
            thread(name = "katty-save-snapshot", isDaemon = true) {
                try {
                    saveSnapshot(store, id, session)
                } finally {
                    done.countDown()
                }
            }
        }
        if (!done.await(CLOSE_ALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)) logger.warn("Some snapshots were not saved within {}ms", CLOSE_ALL_TIMEOUT_MS)
    }

    // Stops following [handle] and closes its shell. With [keepContents], what it shows is kept in memory for the shell that takes its place, as for a
    // terminal that is closed and can be opened again.
    private fun stop(handle: TerminalHandle, keepContents: Boolean = false) {
        alive.remove(handle.id)?.let { flag -> synchronized(flag) { flag.set(false) } }
        followers.remove(handle.id)?.cancel()
        mutableProcessNames.update { it - handle.id }
        mutableGitInfos.update { it - handle.id }
        schemes.remove(handle.id)
        // A terminal of a project that was removed with its state: what it shows is kept, in its file, until that state is dropped.
        val saved = snapshots?.takeIf { contentsKept == true && handle.id in savedTerminals.value && store.state.value.locate(handle.id) == null }
        val session = handle.session ?: run {
            if (saved == null) snapshots?.let { store -> scope.launch(Dispatchers.IO) { store.delete(handle.id) } }
            return
        }
        savedVersions.remove(handle.id)
        if (saved != null) {
            // Before its shell is hung up. Closing waits for the shell to end: not on the thread that draws.
            scope.launch(Dispatchers.IO) {
                try {
                    saveSnapshot(saved, handle.id, session)
                } finally {
                    session.close()
                }
            }
            return
        }
        // The terminal is gone, or its shell is started again: what it showed is not for the next launch.
        snapshots?.let { store -> scope.launch(Dispatchers.IO) { store.delete(handle.id) } }
        // A terminal that was closed and can be opened again keeps what it shows now, in memory, for when it is (not one that is started again: it is in
        // the store still). Before its shell is hung up.
        val kept = if (contentsKept == true && (keepContents || handle.id in store.reopenableTerminals())) CompletableDeferred<ByteArray?>().also { closedContents[handle.id] = it } else null
        // Closing waits for the shell to end: not on the thread that draws.
        scope.launch(Dispatchers.IO) {
            try {
                kept?.complete(closingSnapshot(handle.id, session))
            } finally {
                kept?.complete(null)
                session.close()
            }
        }
    }

    // What [session] shows, as it is closed, compressed; `null` when it cannot be made.
    private fun closingSnapshot(id: TerminalId, session: TerminalSession): ByteArray? = try {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(session.snapshot().toByteArray()) }
        bytes.toByteArray()
    } catch (e: Exception) {
        logger.info("What {} showed is not kept: {}", id.value, e.message)
        null
    }
}

// What the shell is called, as its program is: the one that the user's login shell is.
/** How long a terminal that is opened again waits for what it showed when it was closed, which is made as its old shell is closed. */
private const val CLOSED_SNAPSHOT_WAIT_MS = 2_000L

/** How long quitting waits for the sessions to close, all together. */
private const val CLOSE_ALL_TIMEOUT_MS = 3_000L

// How a restored terminal says when what it shows was saved.
private val RESTORED_FORMAT: DateTimeFormatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

// How often what the terminals show is saved, for the ones that changed: a crash loses what came after.
private const val AUTOSAVE_MS = 30_000L

/** How often the program that has a terminal is asked for. */
private const val PROCESS_POLL_MS = 500L

/** How long a restored terminal keeps what it is to start again while its shell has not yet got to it: a shell's startup files can be slow. */
private const val RESTORE_GRACE_MS = 15_000L

/** The `CLAUDE_CONFIG_DIR` of a shell started with [change]: what it sets, else the application's unless it takes it out. */
internal fun claudeConfigDir(change: EnvironmentChange): String? = claudeConfigDirectory(change)

/**
 * Where a shell starts: where the terminal last was, if that folder is still there, else the folder of its project, else (for [startShell])
 * the user's home. A terminal that is restored starts there, and a shell that is started again does.
 */
internal fun startingPlace(spec: TerminalSpec, projectDirectory: String): TerminalSpec =
    if (File(spec.directory).isDirectory) spec else spec.copy(directory = projectDirectory)

private val RESTORE_POLICY = RestorePolicy()

private fun loadColorScheme(name: String): TerminalTheme? =
    try {
        ITermColorSchemes.load(name)
    } catch (e: Exception) {
        logger.error("Could not load the color scheme {}", name, e)
        null
    }

private fun CursorShape.toTerminal(): TerminalCursorShape = when (this) {
    CursorShape.BLOCK -> TerminalCursorShape.BLOCK
    CursorShape.BAR -> TerminalCursorShape.BAR
    CursorShape.UNDERLINE -> TerminalCursorShape.UNDERLINE
}

// The settings that a running session takes without being started again.
private data class TerminalPreferences(
    val cursorShape: TerminalCursorShape,
    val cursorBlink: Boolean,
    val boldIsBright: Boolean,
    val scrollbackBytes: Long,
)

private fun Settings.toPreferences() = TerminalPreferences(cursorShape.toTerminal(), cursorBlink, boldIsBright, scrollback.bytes)

// Gives a session what changed since [before] (all of it for `null`): lowering the scrollback deletes older history at once, and the others make
// the session read what it shows again, so only what is not what it was.
private fun TerminalSession.apply(preferences: TerminalPreferences, before: TerminalPreferences?) {
    if (before == null || before.cursorShape != preferences.cursorShape || before.cursorBlink != preferences.cursorBlink) {
        setDefaultCursor(preferences.cursorShape, preferences.cursorBlink)
    }
    if (before == null || before.boldIsBright != preferences.boldIsBright) setBoldIsBright(preferences.boldIsBright)
    if (before == null || before.scrollbackBytes != preferences.scrollbackBytes) setScrollbackLimit(preferences.scrollbackBytes)
}

/**
 * Starts [command] alone in a terminal, in [directory] (the home when it is gone), for a run terminal: the user's shell runs it as a login and
 * interactive one (`-l -i -c`), so that it has what the user's files set (the `PATH` of `.zshrc`, its aliases), and ends with it, with its exit code.
 * On Windows PowerShell runs it (`-Command`), which reads the user's profile. No prompt is drawn and the shell integration is not needed: there
 * is no prompt.
 */
internal fun startCommand(
    command: String,
    directory: String,
    theme: TerminalTheme?,
    settings: Settings,
    environment: EnvironmentChange = EnvironmentChange.NONE,
    launch: ShellLaunch = ShellLaunch.default(),
): TerminalSession {
    // The shell of the terminals runs it, or the default one for a shell that KaTTY does not know how to give a command to.
    val run = runArgv(launch, command, ShellLaunch.default())
    return TerminalSession.start(
        cols = 80, rows = 24, command = run.argv, directory = directory.takeIf { File(it).isDirectory }, theme = theme,
        // What the shell needs (MSYSTEM), under what the environment of the workspace sets.
        environment = run.environment + environment.variables, unsetEnvironment = environment.unset,
        shellIntegration = false, cursorShape = settings.cursorShape.toTerminal(), cursorBlink = settings.cursorBlink,
        boldIsBright = settings.boldIsBright, scrollbackMaxBytes = settings.scrollback.bytes,
    )
}

private fun startShell(
    spec: TerminalSpec,
    theme: TerminalTheme?,
    shellIntegration: Path?,
    settings: Settings,
    environment: EnvironmentChange,
    launch: ShellLaunch,
    snapshot: TerminalSnapshot? = null,
): TerminalSession {
    // A folder that is gone is not a reason for the terminal to have no shell: it starts in the user's home.
    // The program that ran over the shell is typed in the new one, in the folder it was in, which is the folder that the shell goes back to when
    // it ends.
    val running = spec.running
    val directory = (running?.directory ?: spec.directory).takeIf { File(it).isDirectory } ?: spec.directory.takeIf { File(it).isDirectory }
    return TerminalSession.start(
        // At the size that the old terminal had, so that its content is reflowed once, when the pane gives the real size, and not twice.
        cols = snapshot?.cols ?: 80, rows = snapshot?.rows ?: 24, command = launch.argv, directory = directory, theme = theme,
        typeAtPrompt = running?.toTyped(RESTORE_POLICY),
        // What the shell needs (MSYSTEM), under what the environment of the workspace sets.
        environment = launch.environment + environment.variables, unsetEnvironment = environment.unset,
        cursorShape = settings.cursorShape.toTerminal(), cursorBlink = settings.cursorBlink,
        boldIsBright = settings.boldIsBright, scrollbackMaxBytes = settings.scrollback.bytes,
        snapshot = snapshot, restoredNote = snapshot?.let { "Restored session: ${RESTORED_FORMAT.format(Instant.ofEpochMilli(it.createdAt).atZone(ZoneId.systemDefault()))}" },
        shellIntegrationDirectory = shellIntegration,
    )
}
