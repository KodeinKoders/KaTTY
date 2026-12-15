package app.katty.screens

import app.katty.AppShortcut
import app.katty.SplitLabels
import app.katty.TerminalKeys
import app.katty.core.ProjectOrder
import app.katty.core.displayedProjects
import app.katty.core.moveIndex
import app.katty.core.shownProjects
import app.katty.core.shownWorkspaces
import app.katty.core.Direction
import app.katty.core.AgentInfo
import app.katty.core.AgentState
import app.katty.core.GitChangesDisplay
import app.katty.core.Ide
import app.katty.core.KattyState
import app.katty.core.LayoutMode
import app.katty.core.MainView
import app.katty.core.PaletteEntry
import app.katty.core.PaletteGroup
import app.katty.core.ProjectId
import app.katty.core.TerminalId
import app.katty.core.TerminalSpec
import app.katty.core.BellMode
import app.katty.core.CursorShape
import app.katty.core.MinimumContrast
import app.katty.core.InstalledShell
import app.katty.core.OptionKey
import app.katty.core.ScrollbackSize
import app.katty.core.UpdateAction
import app.katty.core.UpdateCheck
import app.katty.update.label
import app.katty.core.SecureInput
import app.katty.core.ThemeMode
import app.katty.core.WorkspaceId
import app.katty.core.isMacOs
import app.katty.core.terminals

/** What the palette knows of the run terminal of the selected workspace: whether it is [shown] over the panes, and whether its command has [ended]. */
data class RunCommandState(val shown: Boolean, val ended: Boolean)

/** What the commands of the palette do: the window gives them, since it is what holds the dialogs and the selection. */
class PaletteHandlers(
    val addProject: () -> Unit,
    /** The environments that exist, which the selected project and workspace can be given: one command each. */
    val environments: Set<String> = emptySet(),
    val setProjectEnvironment: (String?) -> Unit = {},
    val setWorkspaceEnvironment: (String?) -> Unit = {},
    /** Opens the list of the projects that were opened before and are not open now. */
    val openRecent: () -> Unit = {},
    /** Opens what was closed last again, and what the palette calls it; `null` when nothing was closed lately. */
    val reopenClosed: (() -> Unit)? = null,
    val reopenLabel: String = "Reopen closed terminal",
    val newWorkspace: () -> Unit,
    val renameWorkspace: () -> Unit,
    val closeWorkspace: () -> Unit,
    val splitRight: () -> Unit,
    val splitDown: () -> Unit,
    val renameTerminal: () -> Unit,
    val closeTerminal: () -> Unit,
    val restartTerminal: () -> Unit,
    /** Asks what to run in the run terminal of the selected workspace. */
    val run: () -> Unit = {},
    /**
     * The run terminal of the selected workspace, `null` when it has none, and what shows it or minimizes it, stops it and runs its command again.
     * While it is shown, the commands of a terminal act on it (the window routes them), and the ones of a pane are not offered.
     */
    val runTerminal: RunCommandState? = null,
    val toggleRun: () -> Unit = {},
    val stopRun: () -> Unit = {},
    val restartRun: () -> Unit = {},
    val find: () -> Unit,
    /** Opens the search of every terminal's history. */
    val searchAll: () -> Unit = {},
    /** Clears the screen and the history of the terminal. */
    val clearScreen: () -> Unit,
    /** Asks the AI why the last command of the terminal (or the command of the run that is shown) failed; `null` when it did not, or the AI is off. */
    val explainFailure: (() -> Unit)? = null,
    /** Asks the AI what the result of the last command of the terminal says; `null` when it failed or has not ended, or the AI is off. */
    val explainResult: (() -> Unit)? = null,
    /** Asks the AI for a command to type in the terminal, described in plain words; `null` while the AI is off, or for the run. */
    val askForCommand: (() -> Unit)? = null,
    val maximize: () -> Unit,
    val colorScheme: () -> Unit,
    val toggleSidebar: () -> Unit,
    val showView: (MainView) -> Unit,
    val setLayout: (LayoutMode) -> Unit,
    val setTheme: (ThemeMode) -> Unit,
    /** When what is typed in the terminals is kept from the other applications. */
    val setSecureInput: (SecureInput) -> Unit = {},
    /** The shape of the cursor of the terminals. */
    val setCursorShape: (CursorShape) -> Unit = {},
    /** Whether that cursor blinks. */
    val toggleCursorBlink: () -> Unit = {},
    /** Whether what a terminal showed comes back when the application starts again. */
    val toggleRestoreContents: () -> Unit = {},
    /** Which Option keys are the program's Alt. */
    val setOptionKey: (OptionKey) -> Unit = {},
    /** What a BEL character does. */
    val setBell: (BellMode) -> Unit = {},
    /** Whether a sound is made when an agent starts needing the user. */
    val toggleAttentionSound: () -> Unit = {},
    /** Whether what is selected is copied at once. */
    val toggleCommandMarks: () -> Unit = {},
    /** Whether the git labels say the changes with a dot or with their counts. */
    val toggleGitChanges: () -> Unit = {},
    val toggleCopyOnSelect: () -> Unit = {},
    /** Whether bold text uses the bright colors. */
    val toggleBoldIsBright: () -> Unit = {},
    /** The least contrast between a text and its background. */
    val setMinimumContrast: (MinimumContrast) -> Unit = {},
    /** How much history a terminal keeps. */
    val setScrollback: (ScrollbackSize) -> Unit = {},
    val jumpToWaiting: () -> Unit,
    val markAllSeen: () -> Unit,
    /** Opens the board in a window of its own, or brings that window to the front when it is open. */
    val openBoardWindow: () -> Unit,
    val openTerminal: (TerminalId) -> Unit,
    val openWorkspace: (WorkspaceId) -> Unit,
    /** Goes to a project: the one that is selected stays as it is, another one is shown at its first workspace. */
    val selectProject: (ProjectId) -> Unit = {},
    /** What the selected project can be given: a new name, a removal (which asks first), the file manager, a place earlier or later in the list. */
    val renameProject: () -> Unit = {},
    val removeProject: () -> Unit = {},
    val revealProject: () -> Unit = {},
    /** The editors that are installed, and what opens the selected project's folder in one: they have no shortcut. */
    val ides: List<Ide> = emptyList(),
    val openProjectIn: (Ide) -> Unit = {},
    /**
     * The linked working tree (`git worktree add`) of the project's repository that the selected terminal is in, when it is in one: the editors
     * open it instead of the project, and say so. `null` otherwise.
     */
    val worktree: String? = null,
    /** Opens the choice of the IDE of the selected workspace, which opens the files whose paths are clicked; `null` when there is nothing to choose. */
    val workspaceIde: (() -> Unit)? = null,
    val moveProject: (Int) -> Unit = {},
    val toggleProjectOrder: () -> Unit = {},
    /** Moves the selected workspace one place up or down in its project: -1 or 1. */
    val moveWorkspace: (Int) -> Unit = {},
    /** Moves the selected terminal to another workspace of its project. */
    val moveTerminalTo: (WorkspaceId) -> Unit = {},
    /** Goes back to calling the selected terminal after what runs in it. */
    val useProcessName: () -> Unit = {},
    val copyDirectory: () -> Unit = {},
    /** Asks in which format the history of the selected terminal is exported, then where. */
    val exportHistory: () -> Unit = {},
    /** Opens the choice of the color scheme that the terminals have unless they have one of their own, in the dark or the light application. */
    val defaultColorScheme: (dark: Boolean) -> Unit = {},
    val toggleLigatures: () -> Unit = {},
    val refreshUsage: () -> Unit = {},
    val toggleCompactUsage: () -> Unit = {},
    val toggleShowUsage: () -> Unit = {},
    val toggleUsageInWindow: () -> Unit = {},
    /** Makes the font of the terminals bigger or smaller by a step, or what it is by default. */
    val fontBigger: () -> Unit = {},
    val fontSmaller: () -> Unit = {},
    val fontReset: () -> Unit = {},
    /** Starts presentation mode, or stops it. */
    val togglePresentation: () -> Unit = {},
    /** Starts or stops teach mode, which only shows the keys that are pressed. */
    val toggleTeaching: () -> Unit = {},
    /** Opens the settings window on the page of the AI command. */
    val editAiCommand: () -> Unit = {},
    /** The shell that the terminals start: `null` for the default one, else the id of an installed one (see `Settings.shell`). */
    val setShell: (String?) -> Unit = {},
    /** Makes the terminals start the command that the user types, and opens the settings where it is typed. */
    val editShellCommand: () -> Unit = {},
    /** Moves the focus to the pane in that direction, or the nearest divider that way (the keyboard does the same). */
    val focusPane: (Direction) -> Unit = {},
    val resizeSplit: (Direction) -> Unit = {},
    /** Steps through the matches of the search of the terminal, which it opens when there is none. */
    val findNext: () -> Unit = {},
    val findPrevious: () -> Unit = {},
    /** What the terminal does with its own keys: copy what is selected, paste, select everything. */
    val copy: () -> Unit = {},
    val paste: () -> Unit = {},
    val selectAll: () -> Unit = {},
    /** Goes to the previous or the next prompt that the shell marked, scrolls the history by a page or to its ends. */
    val previousPrompt: () -> Unit = {},
    val nextPrompt: () -> Unit = {},
    val scrollPageUp: () -> Unit = {},
    val scrollPageDown: () -> Unit = {},
    val scrollToTop: () -> Unit = {},
    val scrollToBottom: () -> Unit = {},
    /** Makes the text of the application bigger or smaller by a step, or what it is by default. */
    val uiBigger: () -> Unit = {},
    val uiSmaller: () -> Unit = {},
    val uiReset: () -> Unit = {},
    /** Opens the settings window on its page of the shortcuts. */
    val editShortcuts: () -> Unit = {},
    /** Opens the About window. */
    val openAbout: () -> Unit = {},
    /** Opens the settings window. */
    val openSettings: () -> Unit = {},
    /** Opens the list of the agents that need the user. */
    val openAttention: () -> Unit = {},
    /** Goes to the project before or after the selected one, wrapping around. */
    val previousProject: () -> Unit = {},
    val nextProject: () -> Unit = {},
    /** Goes to the workspace before the selected one, crossing projects. */
    val previousWorkspace: () -> Unit = {},
    val nextWorkspace: () -> Unit = {},
    /** Looks for a new version of the application now; `null` when it cannot update itself. */
    val checkForUpdates: (() -> Unit)? = null,
    /** The new version that was found or that is ready, which the two next say. */
    val updateVersion: String? = null,
    /** Downloads the version that was found and only said; `null` when there is none. */
    val downloadUpdate: (() -> Unit)? = null,
    /** Quits, installs the version that is ready and starts it; `null` when there is none. */
    val restartToUpdate: (() -> Unit)? = null,
    /** How often the updates are looked for, and what is done with what is found; `null` when the organization imposes it. */
    val setUpdateCheck: ((UpdateCheck) -> Unit)? = null,
    val setUpdateAction: ((UpdateAction) -> Unit)? = null,
    /** On Linux, installs the copy that runs ([installLabel] says it: install, or replace the one that is installed); `null` when it is installed. */
    val installApp: (() -> Unit)? = null,
    val installLabel: String = "Install KaTTY",
)

/** The entries of the palette, and what each does. */
class PaletteCommands(val entries: List<PaletteEntry>, private val actions: Map<String, () -> Unit>) {
    /** Does what [entry] says; nothing for one that is not there any more. */
    fun run(entry: PaletteEntry) {
        actions[entry.id]?.invoke()
    }
}

private fun AgentState.word(): String = when (this) {
    AgentState.IDLE -> "idle"
    AgentState.WORKING -> "working"
    AgentState.NEEDS_INPUT, AgentState.ERROR -> "needs input"
    AgentState.DONE -> "done"
}

/**
 * What the palette lists: the workspaces of every project (with their project), the terminals (with their workspace and what they are
 * doing), and the commands (with their shortcuts). A command that acts on a terminal or a workspace is there only when there is one.
 *
 * @param titleOf What a terminal is called: its name, its agent's, or its shell's.
 * @param vertical Whether the layout is the vertical one, where the main direction of a split is down and not right: it decides which of the
 * two ways of splitting has the shortcut without Shift.
 * @param hasSelection Whether something is selected in the terminal: there is nothing to copy otherwise.
 * @param presenting Whether the window is in presentation mode, which its command stops then.
 * @param teaching Whether the window is in teach mode, which its command stops then.
 * @param shells The shells that are installed, which the terminals can start instead of the default one, which [defaultShellLabel] names.
 */
fun paletteCommands(
    state: KattyState,
    infos: Map<TerminalId, AgentInfo>,
    titleOf: (TerminalSpec) -> String,
    handlers: PaletteHandlers,
    vertical: Boolean = false,
    hasSelection: Boolean = false,
    presenting: Boolean = false,
    teaching: Boolean = false,
    home: String = System.getProperty("user.home"),
    macOs: Boolean = isMacOs,
    shells: List<InstalledShell> = emptyList(),
    defaultShellLabel: String = "",
): PaletteCommands {
    val entries = ArrayList<PaletteEntry>()
    val actions = HashMap<String, () -> Unit>()
    fun add(entry: PaletteEntry, action: () -> Unit) {
        entries += entry
        actions[entry.id] = action
    }

    // What the environment filter hides is not listed: the palette does not go there.
    val filter = state.settings.environmentFilter
    for (project in state.shownProjects(filter)) {
        // The folder with ~ for the home, as the sidebar and the recent projects write it: the user's name has no use there, and is better not shown.
        add(PaletteEntry("project:${project.id.value}", PaletteGroup.PROJECTS, project.name, project.directory.abbreviatedHome(home))) {
            handlers.selectProject(project.id)
        }
    }
    for (project in state.displayedProjects) for (workspace in project.shownWorkspaces(filter)) {
        add(PaletteEntry("workspace:${workspace.id.value}", PaletteGroup.WORKSPACES, workspace.name, project.name)) { handlers.openWorkspace(workspace.id) }
    }
    for (location in state.allTerminals().filter { filter.shows(it.workspace) }) {
        val agent = infos[location.terminal.id]?.state ?: AgentState.IDLE
        add(PaletteEntry("terminal:${location.terminal.id.value}", PaletteGroup.TERMINALS, titleOf(location.terminal), "${location.workspace.name}  ·  ${agent.word()}")) {
            handlers.openTerminal(location.terminal.id)
        }
    }

    fun command(key: String, label: String, shortcut: String? = null, action: () -> Unit) =
        add(PaletteEntry("command:$key", PaletteGroup.COMMANDS, label, shortcut = shortcut?.takeIf { it.isNotEmpty() }), action)

    val hasWorkspace = state.selectedWorkspace != null
    val hasTerminal = state.selection.terminal != null
    val selectedTerminal = state.selection.terminal?.let { state.locate(it) }
    val split = SplitLabels.of(vertical)
    command("add-project", "Add project folder…", AppShortcut.ADD_PROJECT.label, handlers.addProject)
    command("open-recent", "Open recent project…", AppShortcut.OPEN_RECENT.label, handlers.openRecent)
    handlers.reopenClosed?.let { command("reopen-closed", handlers.reopenLabel, AppShortcut.REOPEN_CLOSED.label, it) }
    if (state.allTerminals().isNotEmpty()) command("search-all", "Search in all terminals…", AppShortcut.SEARCH_ALL.label, handlers.searchAll)
    // As the button of the sidebar: nothing to group when no environment exists, unless the order was left grouped.
    if (handlers.environments.isNotEmpty() || state.settings.projectOrder != ProjectOrder.MANUAL) {
        command("project-order", if (state.settings.projectOrder == ProjectOrder.MANUAL) "Group projects by environment" else "Order projects manually", action = handlers.toggleProjectOrder)
    }
    if (state.selection.project != null) command("new-workspace", "New workspace", AppShortcut.NEW_WORKSPACE.label, handlers.newWorkspace)
    state.selectedProject?.let { project ->
        command("rename-project", "Rename project", action = handlers.renameProject)
        command("reveal-project", "Reveal project in the file manager", action = handlers.revealProject)
        val what = if (handlers.worktree != null) "worktree" else "project"
        for (ide in handlers.ides) command("open-in-${ide.name.lowercase()}", "Open $what in ${ide.displayName}") { handlers.openProjectIn(ide) }
        // Grouped by environment, a project moves among the ones of its group, and stops at its ends.
        if (state.moveIndex(project.id, -1) != null) command("project-up", "Move project up") { handlers.moveProject(-1) }
        if (state.moveIndex(project.id, 1) != null) command("project-down", "Move project down") { handlers.moveProject(1) }
        command("remove-project", "Remove project…", AppShortcut.REMOVE_PROJECT.label, handlers.removeProject)
        // One command for each environment that it does not have: "Project environment: sunday".
        for (name in listOf<String?>(null) + handlers.environments.sorted()) {
            if (name != project.environment) command("project-environment:${name.orEmpty()}", "Project environment: ${name ?: "None"}") { handlers.setProjectEnvironment(name) }
        }
    }
    state.selectedWorkspace?.let { workspace ->
        for (name in listOf<String?>(null) + handlers.environments.sorted()) {
            if (name != workspace.environment) command("workspace-environment:${name.orEmpty()}", "Workspace environment: ${name ?: "None"}") { handlers.setWorkspaceEnvironment(name) }
        }
    }
    if (hasWorkspace) {
        command("rename-workspace", "Rename workspace", AppShortcut.RENAME_WORKSPACE.label, handlers.renameWorkspace)
        handlers.workspaceIde?.let { command("workspace-ide", "Default IDE of this workspace…", action = it) }
        val workspaces = state.selectedProject?.workspaces.orEmpty()
        val index = workspaces.indexOfFirst { it.id == state.selection.workspace }
        if (index > 0) command("workspace-up", "Move workspace up") { handlers.moveWorkspace(-1) }
        if (index in 0 until workspaces.lastIndex) command("workspace-down", "Move workspace down") { handlers.moveWorkspace(1) }
        command("close-workspace", "Close workspace", AppShortcut.CLOSE_WORKSPACE.label, handlers.closeWorkspace)
        command("run", "Run a command…", AppShortcut.RUN.label, handlers.run)
        handlers.runTerminal?.let { run ->
            command("run-toggle", if (run.shown) "Minimize run terminal" else "Show run terminal", AppShortcut.RUN_TOGGLE.label, handlers.toggleRun)
            // What closes and restarts a terminal acts on the run while it is shown, and only then.
            if (run.shown) {
                command("run-stop", if (run.ended) "Close run terminal" else "Stop run", AppShortcut.CLOSE_TERMINAL.label, handlers.stopRun)
                command("run-restart", "Run the command again", AppShortcut.RESTART_TERMINAL.label, handlers.restartRun)
            }
        }
    }
    // What a terminal does, for the selected pane or for the run that is shown over it.
    fun terminalCommands() {
        command("find", "Find in terminal", AppShortcut.FIND.label, handlers.find)
        command("find-next", "Find next match", AppShortcut.FIND_NEXT.label, handlers.findNext)
        command("find-previous", "Find previous match", AppShortcut.FIND_PREVIOUS.label, handlers.findPrevious)
        command("clear-screen", "Clear screen and scrollback", AppShortcut.CLEAR_SCREEN.label, handlers.clearScreen)
        handlers.explainFailure?.let { command("explain-failure", commandQuestionLabel(app.katty.core.CommandQuestion.WHY_FAILED), action = it) }
        handlers.explainResult?.let { command("explain-result", commandQuestionLabel(app.katty.core.CommandQuestion.EXPLAIN), action = it) }
        handlers.askForCommand?.let { command("ask-ai-command", "Ask AI for a command…", AppShortcut.ASK_AI_COMMAND.label, it) }
        // What the terminal does with its own keys.
        if (hasSelection) command("copy", "Copy", TerminalKeys.COPY, handlers.copy)
        command("paste", "Paste", TerminalKeys.PASTE, handlers.paste)
        command("select-all", "Select all", TerminalKeys.SELECT_ALL, handlers.selectAll)
        command("previous-prompt", "Jump to the previous prompt", TerminalKeys.PREVIOUS_PROMPT, handlers.previousPrompt)
        command("next-prompt", "Jump to the next prompt", TerminalKeys.NEXT_PROMPT, handlers.nextPrompt)
        command("scroll-page-up", "Scroll up a page", TerminalKeys.SCROLL_PAGE_UP, handlers.scrollPageUp)
        command("scroll-page-down", "Scroll down a page", TerminalKeys.SCROLL_PAGE_DOWN, handlers.scrollPageDown)
        command("scroll-top", "Scroll to the top", TerminalKeys.SCROLL_TO_TOP, handlers.scrollToTop)
        command("scroll-bottom", "Scroll to the bottom", TerminalKeys.SCROLL_TO_BOTTOM, handlers.scrollToBottom)
    }
    if (handlers.runTerminal?.shown == true) {
        terminalCommands()
    } else if (hasTerminal) {
        command("split-right", "Split right", split.rightShortcut, handlers.splitRight)
        command("split-down", "Split down", split.downShortcut, handlers.splitDown)
        command("rename-terminal", "Rename terminal", AppShortcut.RENAME_TERMINAL.label, handlers.renameTerminal)
        command("restart-terminal", "Restart terminal", AppShortcut.RESTART_TERMINAL.label, handlers.restartTerminal)
        command("maximize", if (state.maximized == null) "Maximize terminal" else "Restore terminal", AppShortcut.MAXIMIZE.label, handlers.maximize)
        command("color-scheme", "Change the color scheme of the terminal", action = handlers.colorScheme)
        if (selectedTerminal?.terminal?.name != null) command("process-name", "Use process name for the terminal", action = handlers.useProcessName)
        command("copy-directory", "Copy working directory", action = handlers.copyDirectory)
        command("export-history", "Export history…", action = handlers.exportHistory)
        // The other workspaces of its project: what the menu of the pane offers in a submenu.
        for (destination in destinationsOf(state, state.selection.terminal!!)) {
            command("move-terminal:${destination.id.value}", "Move terminal to “${destination.label}”") { handlers.moveTerminalTo(destination.id) }
        }
        command("close-terminal", "Close terminal", AppShortcut.CLOSE_TERMINAL.label, handlers.closeTerminal)
        terminalCommands()
        // Moving between the panes, and resizing them, is for a workspace that has more than one.
        if ((state.selectedWorkspace?.layout?.terminals()?.size ?: 0) > 1) {
            command("focus-left", "Focus the pane on the left", AppShortcut.FOCUS_LEFT.label) { handlers.focusPane(Direction.LEFT) }
            command("focus-right", "Focus the pane on the right", AppShortcut.FOCUS_RIGHT.label) { handlers.focusPane(Direction.RIGHT) }
            command("focus-up", "Focus the pane above", AppShortcut.FOCUS_UP.label) { handlers.focusPane(Direction.UP) }
            command("focus-down", "Focus the pane below", AppShortcut.FOCUS_DOWN.label) { handlers.focusPane(Direction.DOWN) }
            command("resize-left", "Move the divider to the left", AppShortcut.RESIZE_LEFT.label) { handlers.resizeSplit(Direction.LEFT) }
            command("resize-right", "Move the divider to the right", AppShortcut.RESIZE_RIGHT.label) { handlers.resizeSplit(Direction.RIGHT) }
            command("resize-up", "Move the divider up", AppShortcut.RESIZE_UP.label) { handlers.resizeSplit(Direction.UP) }
            command("resize-down", "Move the divider down", AppShortcut.RESIZE_DOWN.label) { handlers.resizeSplit(Direction.DOWN) }
        }
    }
    if (state.projects.size > 1) {
        command("previous-project", "Previous project", AppShortcut.PROJECT_PREVIOUS.label, handlers.previousProject)
        command("next-project", "Next project", AppShortcut.PROJECT_NEXT.label, handlers.nextProject)
    }
    if (state.projects.sumOf { it.workspaces.size } > 1) {
        command("previous-workspace", "Previous workspace", AppShortcut.WORKSPACE_PREVIOUS.label, handlers.previousWorkspace)
        command("next-workspace", "Next workspace", AppShortcut.WORKSPACE_NEXT.label, handlers.nextWorkspace)
    }
    command("jump", JUMP_LABEL, AppShortcut.JUMP_TO_WAITING.label, handlers.jumpToWaiting)
    command("attention", "Show the agents that need you", AppShortcut.ATTENTION.label, handlers.openAttention)
    command("mark-seen", "Mark all agents seen", action = handlers.markAllSeen)
    command("view", if (state.settings.view == MainView.BOARD) "Show terminals" else "Show the agent board", AppShortcut.BOARD.label) {
        handlers.showView(if (state.settings.view == MainView.BOARD) MainView.TERMINALS else MainView.BOARD)
    }
    command("board-window", "Open the board in a window", action = handlers.openBoardWindow)
    command("presentation", if (presenting) "Stop presentation mode" else "Start presentation mode", AppShortcut.PRESENTATION.label, handlers.togglePresentation)
    command("teach", if (teaching) "Stop teach mode" else "Start teach mode", AppShortcut.TEACH.label, handlers.toggleTeaching)
    command("sidebar", "Toggle project sidebar", AppShortcut.SIDEBAR.label, handlers.toggleSidebar)
    command("settings", "Open the settings", AppShortcut.SETTINGS.label, handlers.openSettings)
    command("edit-shortcuts", "Edit keyboard shortcuts…", action = handlers.editShortcuts)
    command("ai-command", "AI command…", action = handlers.editAiCommand)
    command("shell-default", if (defaultShellLabel.isEmpty()) "Shell: default" else "Shell: default ($defaultShellLabel)") { handlers.setShell(null) }
    for (shell in shells) command("shell:${shell.id}", "Shell: ${shell.label}") { handlers.setShell(shell.id) }
    command("shell-custom", "Shell: custom command…", action = handlers.editShellCommand)
    command("about", "About KaTTY", action = handlers.openAbout)
    command("light-color-scheme", "Choose the light color scheme…") { handlers.defaultColorScheme(false) }
    command("dark-color-scheme", "Choose the dark color scheme…") { handlers.defaultColorScheme(true) }
    command("ligatures", if (state.settings.ligatures) "Turn font ligatures off" else "Turn font ligatures on", action = handlers.toggleLigatures)
    command("usage-refresh", "Refresh the usage of the agents", action = handlers.refreshUsage)
    command("usage-compact", if (state.settings.compactUsage) "Show the usage in full" else "Show the usage in a compact form", action = handlers.toggleCompactUsage)
    command("usage-show", if (state.settings.showUsage) "Hide agent usage" else "Show agent usage", action = handlers.toggleShowUsage)
    if (state.settings.showUsage) {
        command("usage-window", if (state.settings.usageInWindow) "Show agent usage in the panel" else "Show agent usage in a window", action = handlers.toggleUsageInWindow)
    }
    command("ui-bigger", "Bigger interface text", action = handlers.uiBigger)
    command("ui-smaller", "Smaller interface text", action = handlers.uiSmaller)
    command("ui-reset", "Default interface text size", action = handlers.uiReset)
    command("font-bigger", "Bigger terminal font", AppShortcut.FONT_BIGGER.label, handlers.fontBigger)
    command("font-smaller", "Smaller terminal font", AppShortcut.FONT_SMALLER.label, handlers.fontSmaller)
    command("font-reset", "Default terminal font size", AppShortcut.FONT_RESET.label, handlers.fontReset)
    command("layout-auto", "Layout: auto") { handlers.setLayout(LayoutMode.AUTO) }
    command("layout-horizontal", "Layout: horizontal") { handlers.setLayout(LayoutMode.HORIZONTAL) }
    command("layout-vertical", "Layout: vertical") { handlers.setLayout(LayoutMode.VERTICAL) }
    command("theme-light", "Theme: light") { handlers.setTheme(ThemeMode.LIGHT) }
    command("theme-dark", "Theme: dark") { handlers.setTheme(ThemeMode.DARK) }
    command("theme-system", "Theme: system") { handlers.setTheme(ThemeMode.SYSTEM) }
    command("cursor-block", "Cursor: block") { handlers.setCursorShape(CursorShape.BLOCK) }
    command("cursor-bar", "Cursor: bar") { handlers.setCursorShape(CursorShape.BAR) }
    command("cursor-underline", "Cursor: underline") { handlers.setCursorShape(CursorShape.UNDERLINE) }
    command("cursor-blink", if (state.settings.cursorBlink) "Turn cursor blinking off" else "Turn cursor blinking on", action = handlers.toggleCursorBlink)
    // The Option keys and the secure keyboard entry are macOS's: elsewhere they would do nothing.
    if (macOs) {
        command("option-characters", "Option key: types characters") { handlers.setOptionKey(OptionKey.CHARACTERS) }
        command("option-left", "Option key: left Option is Alt") { handlers.setOptionKey(OptionKey.LEFT_IS_ALT) }
        command("option-right", "Option key: right Option is Alt") { handlers.setOptionKey(OptionKey.RIGHT_IS_ALT) }
        command("option-both", "Option key: both Option keys are Alt") { handlers.setOptionKey(OptionKey.BOTH_ARE_ALT) }
    }
    command("bell-off", "Bell: off") { handlers.setBell(BellMode.OFF) }
    command("bell-visual", "Bell: visual") { handlers.setBell(BellMode.VISUAL) }
    command("bell-sound", "Bell: sound") { handlers.setBell(BellMode.SOUND) }
    command("bell-both", "Bell: visual and sound") { handlers.setBell(BellMode.VISUAL_AND_SOUND) }
    command(
        "attention-sound",
        if (state.settings.attentionSound) "Turn the sound when an agent needs you off" else "Turn the sound when an agent needs you on",
        action = handlers.toggleAttentionSound,
    )
    command("command-marks", if (state.settings.commandMarks) "Hide command marks" else "Show command marks", action = handlers.toggleCommandMarks)
    command(
        "git-changes",
        if (state.settings.gitChanges == GitChangesDisplay.DOT) "Git changes: show the counts" else "Git changes: show a dot",
        action = handlers.toggleGitChanges,
    )
    command("copy-on-select", if (state.settings.copyOnSelect) "Turn copy on select off" else "Turn copy on select on", action = handlers.toggleCopyOnSelect)
    command("bold-is-bright", if (state.settings.boldIsBright) "Turn bold text with bright colors off" else "Turn bold text with bright colors on", action = handlers.toggleBoldIsBright)
    command("contrast-off", "Minimum contrast: off") { handlers.setMinimumContrast(MinimumContrast.OFF) }
    command("contrast-low", "Minimum contrast: 3") { handlers.setMinimumContrast(MinimumContrast.LOW) }
    command("contrast-normal", "Minimum contrast: 4.5") { handlers.setMinimumContrast(MinimumContrast.NORMAL) }
    command("contrast-high", "Minimum contrast: 7") { handlers.setMinimumContrast(MinimumContrast.HIGH) }
    for (size in ScrollbackSize.entries) command("scrollback-${size.megabytes}", "Scrollback: ${size.megabytes} MB") { handlers.setScrollback(size) }
    command(
        "restore-contents",
        if (state.settings.restoreContents) "Turn restoring terminal contents off" else "Turn restoring terminal contents on",
        action = handlers.toggleRestoreContents,
    )
    if (macOs) {
        command("secure-never", "Secure keyboard entry: never") { handlers.setSecureInput(SecureInput.NEVER) }
        command("secure-passwords", "Secure keyboard entry: at password prompts") { handlers.setSecureInput(SecureInput.PASSWORD_PROMPTS) }
        command("secure-always", "Secure keyboard entry: always") { handlers.setSecureInput(SecureInput.ALWAYS) }
    }
    handlers.checkForUpdates?.let { command("check-updates", "Check for updates", action = it) }
    handlers.downloadUpdate?.let { command("download-update", "Download KaTTY ${handlers.updateVersion}", action = it) }
    handlers.restartToUpdate?.let { command("restart-to-update", "Restart to update to KaTTY ${handlers.updateVersion}", action = it) }
    handlers.setUpdateCheck?.let { set ->
        for (check in UpdateCheck.entries) command("update-check-${check.name.lowercase()}", "Check for updates: ${check.label().lowercase()}") { set(check) }
    }
    handlers.setUpdateAction?.let { set ->
        for (action in UpdateAction.entries) command("update-action-${action.name.lowercase()}", "When an update is found: ${action.label().lowercase()}") { set(action) }
    }
    handlers.installApp?.let { command("install-katty", handlers.installLabel, action = it) }
    return PaletteCommands(entries, actions)
}
