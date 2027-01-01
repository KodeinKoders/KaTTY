package app.katty

import app.katty.ui.ShortcutTooltip
import app.katty.core.UpdateState
import app.katty.screens.TitleBarUpdate
import app.katty.update.UpdateControls
import app.katty.update.asksToInstallAtLaunch
import app.katty.screens.InstallDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import app.katty.core.programName
import app.katty.core.usageKey
import app.katty.platform.desktopIntegration
import app.katty.core.AgentState
import app.katty.core.OPEN_SESSIONS_KEY
import app.katty.core.openSessionsCost
import app.katty.screens.CommandAnswerDialog
import app.katty.screens.CommandRequestDialog
import app.katty.screens.LocalGitChangesDisplay
import app.katty.screens.OpenSessionsLine
import app.katty.core.Agent
import app.katty.core.AgentDetection
import app.katty.core.usageStatus
import app.katty.core.AgentStates
import app.katty.core.AttentionItem
import app.katty.core.KattyDirectories
import app.katty.core.UsageService
import app.katty.core.environmentsInUse
import app.katty.core.usageSources
import app.katty.core.SpendOptions
import app.katty.core.Environments
import app.katty.core.isActive
import app.katty.core.projectsOffFolder
import app.katty.core.projectsWithoutEnvironment
import app.katty.screens.EnvironmentActions
import app.katty.screens.EnvironmentControls
import app.katty.screens.EmptyBecauseOfFilter
import app.katty.screens.emptyBecauseOfFilter
import app.katty.screens.emptyBoardMessage
import app.katty.screens.RestartWorkspacesDialog
import app.katty.core.KattyStore
import app.katty.core.KattyState
import app.katty.core.MainView
import app.katty.core.Orientation
import app.katty.core.orientation
import app.katty.core.Project
import app.katty.core.ProjectId
import app.katty.core.TerminalId
import app.katty.core.TerminalSpec
import app.katty.core.attention
import app.katty.core.terminalIdentity
import app.katty.core.EnvironmentFilter
import app.katty.core.environmentNames
import app.katty.core.shownProjects
import app.katty.core.board
import app.katty.core.Ide
import app.katty.core.InstalledShell
import app.katty.core.ShellLaunch
import app.katty.core.WorkspaceId
import app.katty.core.terminals
import app.katty.screens.AgentBoard
import app.katty.screens.AgentToast
import app.katty.core.RecentProjects
import app.katty.core.RecentProjectsFile
import app.katty.core.RunningCommand
import app.katty.screens.CommandPalette
import app.katty.screens.SearchAllPopup
import app.katty.screens.SearchedTerminal
import app.katty.screens.RecentProjectsPopup
import app.katty.screens.paletteCommands
import app.katty.screens.AttentionBell
import app.katty.screens.AttentionPopover
import app.katty.screens.BoardSidebar
import app.katty.screens.BoardTabs
import app.katty.screens.CloseLastTerminalDialog
import app.katty.screens.CloseTerminalDialog
import app.katty.screens.DetectedAgents
import app.katty.screens.UsageBarRow
import app.katty.screens.UsageList
import app.katty.screens.UsageSection
import app.katty.screens.UsageVariant
import app.katty.screens.ColorSchemePicker
import app.katty.screens.SettingsContent
import app.katty.screens.CloseWorkspaceDialog
import app.katty.screens.RestartTerminalDialog
import app.katty.screens.ExportHistoryDialog
import app.katty.screens.MessageDialog
import app.katty.screens.PresentedKeysOverlay
import app.katty.screens.OpenFileDialog
import app.katty.screens.OpenImageDialog
import app.katty.screens.PasteDialog
import app.katty.screens.WorkspaceIdeDialog
import app.katty.screens.QuitDialog
import app.katty.screens.RunActions
import app.katty.screens.RunDialog
import app.katty.screens.StopRunDialog
import app.katty.core.AiPrompt
import app.katty.core.RUN_COMMAND_PROMPT
import app.katty.core.aiCommand
import app.katty.screens.StopRunConfirmation
import app.katty.screens.RestartRunConfirmation
import app.katty.terminals.RunTerminal
import app.katty.ui.AgentGlyph
import app.katty.screens.PaneActions
import app.katty.screens.ProjectTabs
import app.katty.screens.Rail
import app.katty.screens.WorkspaceTabs
import app.katty.screens.Sidebar
import app.katty.screens.TerminalSummary
import app.katty.screens.destinationsOf
import app.katty.screens.TitleBarContent
import app.katty.screens.Welcome
import app.katty.screens.WorkspaceArea
import app.katty.terminals.AgentTracker
import app.katty.terminals.AllTerminalsSearch
import app.katty.terminals.SearchTarget
import app.katty.terminals.searchOrder
import app.katty.terminals.SessionRegistry
import app.katty.terminals.ShellCatalog
import app.katty.terminals.SessionUsageTracker
import app.katty.ui.glyph
import app.katty.terminal.compose.TerminalFont
import app.katty.terminal.themes.ITermColorSchemes
import app.katty.ui.ConfirmDialog
import app.katty.ui.KattyIconButton
import app.katty.ui.KattyIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.katty.ui.Katty
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.window.DecoratedWindowScope
import org.jetbrains.jewel.window.TitleBarScope
import java.awt.Desktop
import java.io.File

/**
 * What is in the window: the title bar, and under it the sidebar and the workspace, or the welcome of an application that has no project.
 */
@Composable
internal fun DecoratedWindowScope.KattyWindowContent(
    store: KattyStore,
    registry: SessionRegistry,
    tracker: AgentTracker,
    sessionUsage: SessionUsageTracker,
    directories: KattyDirectories,
    attentionSound: AttentionSound,
    bridge: WindowBridge = WindowBridge(),
    onOpenBoardWindow: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    keys: WindowKeys = WindowKeys(),
    recent: RecentProjects? = null,
    updates: UpdateControls = UpdateControls.NONE,
) {
    KattyWindowContent(store, registry, tracker, sessionUsage, directories, attentionSound, bridge, onOpenBoardWindow, onOpenAbout, keys, window, recent, updates) { content ->
        KattyTitleBar { content() }
    }
}

/**
 * The window's content, given the [window] it is in (`null` in a test, where there is none: it is brought to the front and is the parent of
 * the folder chooser) and the [titleBar] that holds what the title bar shows, Jewel's in the window.
 */
@Composable
internal fun KattyWindowContent(
    store: KattyStore,
    registry: SessionRegistry,
    tracker: AgentTracker,
    sessionUsage: SessionUsageTracker,
    directories: KattyDirectories,
    attentionSound: AttentionSound,
    bridge: WindowBridge,
    onOpenBoardWindow: () -> Unit,
    onOpenAbout: () -> Unit,
    keys: WindowKeys,
    window: java.awt.Frame?,
    recent: RecentProjects? = null,
    updates: UpdateControls = UpdateControls.NONE,
    titleBar: @Composable (content: @Composable TitleBarScope.() -> Unit) -> Unit,
) {
    val state by store.state.collectAsState()
    val settings = state.settings
    val handles by registry.handles.collectAsState()
    // Where each terminal is in git: a workspace says the branch that its terminals share.
    val gits by registry.gitInfos.collectAsState()
    // What each terminal is doing comes from what its program reports (OSC 7501).
    val infos by tracker.infos.collectAsState()
    // The commands that ended where the user was not looking, until they have seen them.
    val finishedCommands by tracker.finishedCommands.collectAsState()
    // What the session of the agent in each terminal has used.
    val usages by sessionUsage.usages.collectAsState()
    // The shape of the window decides the layout when the user left it to Auto.
    val size = LocalWindowInfo.current.containerSize
    val vertical = settings.layout.orientation(size.width.toFloat(), size.height.toFloat()) == Orientation.VERTICAL

    // What the window holds and does: the shortcuts and the palette run its actions. What it is given is what this composition collected.
    val openBoardWindow by rememberUpdatedState(onOpenBoardWindow)
    val openAbout by rememberUpdatedState(onOpenAbout)
    val windowScope = rememberCoroutineScope()
    // The projects that were opened before, and the state of the ones that were removed: the application's, else (in a test) the window's own, kept
    // for as long as the window is.
    val ownRecent = remember(recent) { if (recent == null) RecentProjects(store, RecentProjectsFile(directories.recentProjectsFile), windowScope) else null }
    DisposableEffect(ownRecent) { onDispose { ownRecent?.stop() } }
    val recent = recent ?: ownRecent!!
    val controller = remember {
        val platform = object : WindowPlatform {
            override fun chooseFolder(title: String, initial: String?) = chooseFolder(window, title, initial)
            override fun chooseSaveFile(title: String, directory: String?, name: String) = chooseSaveFile(window, title, directory, name)
            override fun copy(text: String) = copyToClipboard(text)
            override fun readClipboard() = app.katty.readClipboard()
            override fun reveal(directory: String) = revealInFileManager(directory)
            override fun openIn(application: String, directory: String) = desktopIntegration.openIn(application, directory)
            // The system is asked where the IDE is.
            override fun openFile(ide: Ide, application: String, file: app.katty.terminal.TerminalFilePosition) {
                windowScope.launch(Dispatchers.IO) { desktopIntegration.openFile(ide, application, file) }
            }
            override fun openImage(path: String) {
                windowScope.launch(Dispatchers.IO) { desktopIntegration.openImage(java.io.File(path)) }
            }
            override fun openBoardWindow() = openBoardWindow()
            override fun openAbout() = openAbout()
        }
        WindowController(store, windowScope, platform, registry::restart, tracker::markAllSeen, tracker::markSeen, recent, registry.runs, restartWithEnvironment = registry::restartWithEnvironment)
    }
    // On Linux, a copy that is not installed asks to be when it starts, unless the installed one is as recent (the user's choice: every time).
    LaunchedEffect(Unit) {
        if (asksToInstallAtLaunch(updates.install.status.value.place)) controller.installQuestion = true
    }
    SideEffect {
        controller.updates = updates
        controller.handles = handles
        controller.infos = infos
        controller.commands = finishedCommands
        controller.vertical = vertical
    }
    var renamingWorkspace by controller::renamingWorkspace
    var renamingProject by controller::renamingProject
    var removing by controller::removing
    var renamingTerminal by controller::renamingTerminal
    var findingTerminal by controller::findingTerminal
    var attentionOpen by controller::attentionOpen
    var paletteOpen by controller::paletteOpen
    val recentOpen = controller.recentOpen
    val openRecent = controller::openRecent
    var focusTick by controller::focusTick
    var boardFilter by controller::boardFilter
    var toast by controller::toast
    var picking by controller::picking
    var closingWorkspace by controller::closingWorkspace
    var closingTerminal by controller::closingTerminal
    var restartingTerminal by controller::restartingTerminal
    val pasting = controller.pasting

    val families by produceState(emptyList<String>()) { value = withContext(Dispatchers.IO) { SystemFonts.monospacedFamilies() } }
    // The font of the terminals: the family that the user chose, or the bundled one when there is none or it cannot be used.
    val font by produceState(TerminalFont.bundled(), settings.fontFamily) {
        value = withContext(Dispatchers.Default) {
            settings.fontFamily?.let { family -> runCatching { TerminalFont.system(family) }.getOrNull() } ?: TerminalFont.bundled()
        }
    }
    val agentStates = remember(infos) { object : AgentStates { override fun stateOf(id: TerminalId) = infos[id]?.state ?: AgentState.IDLE } }
    val stateOf: (TerminalId) -> AgentState = agentStates::stateOf
    LaunchedEffect(handles) { tracker.sync(handles) }
    // The agents that are installed: looked for on the PATH of the user's login shell, which is read once, and again when the window gets
    // the focus, so that what is installed meanwhile appears.
    val loginPath by produceState<String?>(null) { value = withContext(Dispatchers.IO) { AgentDetection.loginShellPath() } }
    var detectTick by remember { mutableStateOf(0) }
    val detected by produceState(emptyMap<Agent, java.nio.file.Path>(), loginPath, detectTick) {
        value = withContext(Dispatchers.IO) { AgentDetection.detect(loginPath ?: System.getenv("PATH").orEmpty()) }
    }
    // What asks the AI: the user's command, else the one of the first installed agent (in the order of the README's table, which is Agent's);
    // none when the user emptied it.
    val aiCommand = aiCommand(settings.aiCommand, detected.keys)
    SideEffect { controller.aiCommand = aiCommand }
    // The editors that are installed: the system knows (LaunchServices on macOS), and is asked again when the window gets the focus, with the agents.
    val installedIdes by produceState(emptyMap<Ide, String>(), detectTick) { value = withContext(Dispatchers.IO) { desktopIntegration.installedIdes() } }
    SideEffect { controller.installedIdes = installedIdes }
    // The shells that are installed, which the settings and the palette offer: looked for again with the IDEs, once the login shell's PATH is known.
    val installedShells by produceState(emptyList<InstalledShell>(), loginPath, detectTick) { value = withContext(Dispatchers.IO) { ShellCatalog.refresh() } }
    SideEffect { controller.installedShells = installedShells }
    // What opens the files and folders that are clicked (the Finder too), and what a project's folder is offered to.
    val ides = installedIdes.keys.toList()
    val projectIdes = ides.filter { it.forProjects }
    val usageScope = rememberCoroutineScope()
    // The usage of the account of each environment that the workspaces shown use, resolved at each reading: an environment's file may be edited.
    val sources = remember(detected) { usageSources(detected, directories.usageDirectory) }
    // Only the agents that KaTTY can read a usage from are offered by the usage panel.
    val detectedAgents = Agent.entries.filter { it in sources }
    val usage = remember(sources) {
        UsageService(usageScope, sources, resolve = { name -> Environments.resolve(name, store.state.value.settings.environmentDirectories) })
    }
    DisposableEffect(usage) { onDispose { usage.stop() } }
    SideEffect { controller.refreshUsage = usage::refreshNow }
    // The environments that the usage is read for: the ones of the workspaces that the filter shows, which is none when it hides them all.
    val usageEnvironments = remember(state.projects, settings.environmentFilter) { state.environmentsInUse(settings.environmentFilter) }
    // The periods of the spend lines (when a day starts, the window of the last days), once their steppers have been left alone for a moment:
    // each change reads the agents again.
    val askedSpend = SpendOptions(settings.effectiveSpendDays, settings.effectiveDayStartHour)
    val spendOptions by produceState(askedSpend, askedSpend) {
        if (value != askedSpend) delay(SPEND_SETTLE_MS)
        value = askedSpend
    }
    LaunchedEffect(usage, settings.usageShown, usageEnvironments, spendOptions) {
        usage.want(detectedAgents.filter { it.id in settings.usageShown }.toSet(), usageEnvironments, spendOptions)
    }
    val readings by usage.readings.collectAsState()
    val refreshingUsage by usage.refreshing.collectAsState()
    val usageProblems by usage.problems.collectAsState()
    val setShown: (Agent, Boolean) -> Unit = { agent, on ->
        store.updateSettings { it.copy(usageShown = if (on) it.usageShown + agent.id else it.usageShown - agent.id) }
    }
    val setHidden: (Agent, String, Boolean) -> Unit = { agent, label, hide ->
        val key = usageKey(agent, label)
        store.updateSettings { it.copy(usageHidden = if (hide) it.usageHidden + key else it.usageHidden - key) }
    }
    val openSessions = remember(state.projects, usages) { state.openSessionsCost(usages) }
    val setOpenSessions: (Boolean) -> Unit = { on ->
        store.updateSettings { it.copy(usageHidden = if (on) it.usageHidden - OPEN_SESSIONS_KEY else it.usageHidden + OPEN_SESSIONS_KEY) }
    }
    val setCompact: (Boolean) -> Unit = { on -> store.updateSettings { it.copy(compactUsage = on) } }
    val attention = remember(state.projects, infos, finishedCommands) { state.attention(infos, finishedCommands) }
    // The time that ages are told from moves on by itself.
    val now = rememberNow()
    val usageNow = java.time.Instant.ofEpochMilli(now)
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused) {
        if (windowFocused) {
            detectTick++
            registry.environments.refresh()
            withContext(Dispatchers.IO) { WindowButtons.refresh() }
        }
    }
    // The environments that exist, read again with what is installed: the files may have been edited meanwhile.
    val environmentListing by registry.environments.listing.collectAsState()
    // What the projects and workspaces show of their environments, and what changes them, wherever they are listed.
    val environmentControls = EnvironmentControls(
        available = environmentListing.names,
        onMenu = registry.environments::refresh,
        setProject = controller::setProjectEnvironment,
        setWorkspace = controller::setWorkspaceEnvironment,
        useProjectEnvironment = controller::useProjectEnvironment,
        openFolder = { controller.openEnvironmentsFolder() },
    )
    // The filter of the environments: the lists of projects and the board follow it (see EnvironmentFilter).
    val setEnvironmentFilter: (EnvironmentFilter) -> Unit = { filter -> store.updateSettings { it.copy(environmentFilter = filter) } }
    val setEnvironmentFilterNone = { setEnvironmentFilter(EnvironmentFilter.NONE) }
    SideEffect { controller.environmentNames = environmentListing.names }
    // Seen: what a terminal finished or failed at stays until the user does something with it (types or clicks in it, or goes to it from the bell,
    // the board, the palette or a notice), not as soon as it is in front of them: coming back to the window shows it, and the bell must still say
    // it.
    // What the tracker says now, not what the last drawing saw: it is called at each key.
    val interacted: (TerminalId) -> Unit = remember(tracker) {
        { id ->
            val agent = tracker.infos.value[id]?.state
            if (agent == AgentState.DONE || agent == AgentState.ERROR || id in tracker.finishedCommands.value) tracker.markSeen(id)
        }
    }
    val describe: (TerminalSpec) -> TerminalSummary = { spec ->
        val identity = terminalIdentity(spec.name, infos[spec.id]?.report, handles[spec.id]?.processName?.value, handles[spec.id]?.shellName ?: "shell")
        TerminalSummary(spec.id, identity.title, identity.agent.glyph(), stateOf(spec.id), reporting = infos[spec.id]?.report?.reporting == true)
    }

    // The sessions follow the terminals of the store, and the ones that are not on the screen are paused.
    // Only when a terminal comes or goes, or its scheme changes: the state changes at every `cd` and every move of a divider. The terminals that have
    // no scheme of their own take the one of the application's theme, which is the one this window is drawn in.
    val dark = Katty.colors.dark
    val defaultScheme = settings.colorScheme(dark)
    val sessionsKey = remember(state.projects, defaultScheme) {
        state.allTerminals().map { it.terminal.id to (it.terminal.colorScheme ?: defaultScheme) }
    }
    // And when what the sessions take of the settings changes: the cursor, bold text, the scrollback, and whether what they show is kept.
    val sessionSettings = listOf(settings.cursorShape, settings.cursorBlink, settings.boldIsBright, settings.scrollback, settings.restoreContents)
    LaunchedEffect(sessionsKey, sessionSettings) { registry.sync(store.state.value, dark) }
    // The environment filter shows no workspace, and the selected one is one that it hides (it takes the selection to the nearest one that it shows,
    // when there is one): its area says so instead of the terminals, which go on running without being drawn.
    val selectedWorkspaceHidden = state.selectedWorkspace?.let { !settings.environmentFilter.shows(it) } == true
    // No terminal is on the screen while the board is.
    val shown = if (settings.view == MainView.TERMINALS && !selectedWorkspaceHidden) state.selectedWorkspace?.layout?.terminals()?.map { it.id }?.toSet().orEmpty() else emptySet()
    LaunchedEffect(shown, handles) { controller.dropStaleFind() }
    LaunchedEffect(shown, handles.keys) { registry.setVisible(shown) }
    // The run terminal of each workspace that has one, and what the window does with the one of the workspace that is shown.
    val runTerminals by registry.runs.terminals.collectAsState()
    val shownWorkspace = state.selection.workspace.takeIf { settings.view == MainView.TERMINALS && !selectedWorkspaceHidden }
    LaunchedEffect(shownWorkspace) { registry.runs.setVisible(shownWorkspace) }
    val selectedRun = state.selection.workspace?.let { runTerminals[it] }
    val runActions = RunActions(
        onRun = { state.selection.workspace?.let(controller::openRun) },
        onToggle = controller::toggleRun,
        onStop = { state.selection.workspace?.let(controller::stopRun) },
        onRestart = { state.selection.workspace?.let(controller::restartRun) },
        onExplain = aiCommand?.let { { state.selection.workspace?.let(controller::explainRunFailure) } },
        onMinimize = { state.selection.workspace?.let(controller::minimizeRun) },
        confirmPaste = controller::confirmPaste,
        onPaste = controller::pasteInto,
        finding = selectedRun != null && controller.findingRun == selectedRun.workspace,
        onFind = { selectedRun?.let { controller.findingRun = it.workspace } },
        onFindClosed = { controller.findingRun = null },
    )
    // A run whose command runs, as the dialogs that ask before closing list it with the terminals.
    val describeRun: (RunTerminal) -> TerminalSummary = { run ->
        TerminalSummary(TerminalId("run:${run.workspace.value}"), run.command, AgentGlyph.SHELL, AgentState.IDLE, running = true)
    }

    // The actions that the drawing below gives its parts.
    val addProject = controller::addProject
    val newWorkspace = controller::newWorkspace
    val closeWorkspace = controller::closeWorkspace
    val closeTerminal = controller::closeTerminal
    val restartTerminal = controller::restartTerminal
    val openTerminal = controller::openTerminal
    val jumpToWaiting = controller::jumpToWaiting
    val openProjectIn = controller::openProjectIn
    // The menu of a workspace chooses its IDE while there is one to choose.
    val workspaceIde: ((WorkspaceId) -> Unit)? = if (ides.isEmpty()) null else { id -> controller.editingWorkspaceIde = id }
    val running = controller::running
    val pasteInto = controller::pasteInto
    val confirmPaste: suspend (String) -> Boolean = controller::confirmPaste
    val selectedSession = controller::selectedSession
    // The vertical layout draws every split turned.
    val flipped = vertical

    // A card that is clicked in the board window: its terminal is selected here, and this window comes to the front.
    LaunchedEffect(bridge) {
        bridge.openTerminal.collect { id ->
            openTerminal(id)
            window?.let {
                it.extendedState = it.extendedState and java.awt.Frame.ICONIFIED.inv()
                it.toFront()
                it.requestFocus()
            }
        }
    }
    // The board window that opened by itself at launch took the focus: it goes back to this one.
    LaunchedEffect(bridge) {
        bridge.focusMain.collect {
            window?.toFront()
            window?.requestFocus()
        }
    }
    // A terminal that starts needing the user, finishes or fails, in one that the user is not looking at, is told in a notice.
    val windowFocusedNow by rememberUpdatedState(LocalWindowInfo.current.isWindowFocused)
    LaunchedEffect(Unit) {
        tracker.transitions.collect { transition ->
            val current = store.state.value
            if (current.lookingAt(transition.terminal, windowFocusedNow)) return@collect
            if (transition.info.state !in setOf(AgentState.NEEDS_INPUT, AgentState.ERROR, AgentState.DONE)) return@collect
            val location = current.locate(transition.terminal) ?: return@collect
            toast = AttentionItem(location.terminal, location.project, location.workspace, transition.info)
            // One that starts needing the user is heard too, wherever they are looking: the window may be behind another application. Not in
            // presentation mode, as the notice: a demo is not interrupted.
            if (current.settings.attentionSound && !controller.presenting && transition.startsNeedingTheUser()) attentionSound.play()
        }
    }
    // A command that ends in a terminal that the user is not looking at stays in the bell until they have seen it, and is told in a notice.
    LaunchedEffect(Unit) {
        tracker.commandEnds.collect { end ->
            val current = store.state.value
            if (current.lookingAt(end.terminal, windowFocusedNow)) return@collect
            val location = current.locate(end.terminal) ?: return@collect
            tracker.keepFinished(end.terminal, end.command)
            toast = AttentionItem(location.terminal, location.project, location.workspace, null, end.command)
        }
    }
    LaunchedEffect(toast) {
        if (toast != null) {
            delay(TOAST_MS)
            toast = null
        }
    }

    val overlayOpen = controller.overlayOpen
    LaunchedEffect(overlayOpen) { if (!overlayOpen) focusTick++ }
    // A rename that nothing draws, or of what is gone (closed by a shortcut, a menu, the palette), ends: it would keep the terminals from the keyboard.
    LaunchedEffect(state.projects, renamingTerminal, renamingWorkspace, renamingProject, settings.view, settings.sidebarCollapsed, vertical) {
        controller.dropStaleRenames()
    }
    // Quitting asks this window first, while it is there, and the Settings item of the application menu of macOS opens its settings window.
    DisposableEffect(bridge, controller) {
        bridge.confirmQuit = controller::confirmQuit
        bridge.openSettings = { controller.openSettings() }
        onDispose {
            if (bridge.confirmQuit != null) bridge.confirmQuit = null
            bridge.openSettings = null
        }
    }
    // The shortcuts of the window, on the window itself: they work whatever has the focus, and when nothing has it.
    // In presentation mode they are shown first, with the other keys that it shows: the window sees them all before the terminal does.
    SideEffect {
        keys.handler = { event ->
            if (controller.showingKeys) event.presented(vertical)?.let(controller.presentedKeys::show)
            controller.handle(event.appShortcut(), event.shortcutNumber())
        }
    }
    // What the user bound the shortcuts to, for the whole application: what shows a label draws it again when that changes. On the keyboard in use,
    // which is the system's (a test that presses ⌘ on a PC sets a Mac's).
    val shortcutMap = remember(settings.shortcuts) { ShortcutMap.of(settings.shortcuts, KeyboardStyle.inUse) }
    SideEffect { Shortcuts.map = shortcutMap }

    // A new version that was found or is ready has a button in the title bar, which downloads it or restarts on it.
    val updateState by updates.state.collectAsState()
    val titleBarUpdate = when (val update = updateState) {
        is UpdateState.Available -> TitleBarUpdate("Update", "Download KaTTY ${update.manifest.version}", updates.onDownload)
        is UpdateState.Ready -> TitleBarUpdate("Restart to update", "Restart KaTTY to install ${update.version}", updates.onRestart)
        else -> null
    }
    titleBar {
        TitleBarContent(
            state,
            onToggleSidebar = { store.updateSettings { it.copy(sidebarCollapsed = !it.sidebarCollapsed) } },
            showSidebarToggle = !vertical && settings.view == MainView.TERMINALS && !controller.presenting,
            presenting = controller.presenting,
            onStopPresenting = controller::togglePresentation,
            teaching = controller.teaching,
            onStopTeaching = controller::toggleTeaching,
            view = settings.view,
            onView = { view -> store.updateSettings { it.copy(view = view) } },
            boardTitle = state.projects.firstOrNull { it.id == boardFilter }?.name ?: "All projects",
            compactPalette = vertical,
            onPalette = { paletteOpen = !paletteOpen },
            environments = environmentListing.names,
            update = titleBarUpdate,
            trailing = {
                Box {
                    AttentionBell(attention.count, { attentionOpen = !attentionOpen }, waiting = attention.needsYou.isNotEmpty())
                    if (attentionOpen) {
                        AttentionPopover(
                            attention = attention,
                            now = now,
                            onOpen = openTerminal,
                            onMarkAllSeen = tracker::markAllSeen,
                            onJumpToNext = jumpToWaiting,
                            onDismiss = { attentionOpen = false },
                        )
                    }
                }
                KattyIconButton(KattyIcons.Settings, "Settings", { controller.openSettings() }, shortcut = AppShortcut.SETTINGS.label)
            },
        )
    }

    // How the git labels of the panes and the workspaces say that a tree has changes.
    CompositionLocalProvider(LocalGitChangesDisplay provides settings.gitChanges) {
        Box(Modifier.fillMaxSize().background(Katty.colors.bg)) {
            if (state.projects.isEmpty()) {
                Welcome(onAddProject = addProject, onOpenRecent = openRecent, detected = { DetectedAgents(detected) })
            } else {
                val workspace = state.selectedWorkspace
                val area: @Composable (Modifier, Boolean) -> Unit = { areaModifier, header ->
                    if (workspace == null) {
                        EmptyProject(areaModifier, onNewWorkspace = newWorkspace)
                    } else if (selectedWorkspaceHidden) {
                        EmptyBecauseOfFilter(
                            emptyBecauseOfFilter(settings.environmentFilter.hidesAll(state.environmentNames(environmentListing.names)), "workspace"),
                            setEnvironmentFilterNone,
                            areaModifier,
                        )
                    } else {
                        WorkspaceArea(
                            workspace = workspace,
                            selectedTerminal = state.selection.terminal,
                            handles = handles,
                            settings = settings,
                            store = store,
                            flipped = flipped,
                            focusTerminals = !overlayOpen,
                            focusTick = focusTick,
                            actions = PaneActions(
                                renaming = renamingTerminal,
                                onRename = { renamingTerminal = it },
                                onRenamed = { id, name ->
                                    renamingTerminal = null
                                    // A name that is blank is no name: the terminal goes back to its default one only when the user clears it on purpose.
                                    if (name != null) store.renameTerminal(id, name)
                                },
                                onClose = closeTerminal,
                                destinations = state.selection.terminal?.let { destinationsOf(state, it) }.orEmpty(),
                                onMove = { id, to -> store.moveTerminal(id, to) },
                                finding = findingTerminal,
                                findQuery = controller.findQuery,
                                findRequest = controller.findRequest,
                                onFind = controller::openFind,
                                onFindClosed = { findingTerminal = null },
                                onReopen = restartTerminal,
                                onColorScheme = { picking = SchemeTarget.Terminal(it) },
                                confirmPaste = confirmPaste,
                                onPaste = pasteInto,
                                onOpenFile = if (ides.isEmpty()) null else controller::openFile,
                                lastCommandQuestion = controller::lastCommandQuestion,
                                onAskAboutLastCommand = controller::explainLastCommand,
                                canRequestCommand = controller::canRequestCommand,
                                onRequestCommand = controller::openCommandRequest,
                                onAskAboutCommand = if (aiCommand == null) null else controller::explainCommand,
                                onInteraction = interacted,
                                onExportHistory = controller::exportHistory,
                            ),
                            maximized = state.maximized,
                            font = font,
                            // Presentation mode has a font of its own, and only the terminals: no header over them.
                            fontSize = if (controller.presenting) controller.presentationFontSize else settings.fontSize,
                            paneHeaders = !controller.presenting,
                            showHeader = header,
                            infos = infos,
                            usages = usages,
                            modifier = areaModifier,
                            run = selectedRun,
                            runActions = runActions,
                        )
                    }
                }
                // In the panel only while it is shown and not in its own window.
                val usageInPanel = settings.showUsage && !settings.usageInWindow
                val usageSection: @Composable () -> Unit = {
                    if (usageInPanel) UsageSection(detectedAgents, readings, settings.usageShown, settings.compactUsage, usageNow, setCompact, setShown, hidden = settings.usageHidden, onHidden = setHidden, refreshing = refreshingUsage, onRefresh = usage::refreshNow, openSessions = openSessions, onOpenSessions = setOpenSessions, noEnvironment = usageEnvironments.isEmpty())
                }
                val usageBar: @Composable () -> Unit = {
                    if (usageInPanel) UsageBarRow(detectedAgents, readings, settings.usageShown, settings.compactUsage, usageNow, setCompact, setShown, hidden = settings.usageHidden, onHidden = setHidden, refreshing = refreshingUsage, onRefresh = usage::refreshNow, openSessions = openSessions, onOpenSessions = setOpenSessions, noEnvironment = usageEnvironments.isEmpty())
                }
                val reveal: (ProjectId) -> Unit = controller::revealProject
                if (settings.view == MainView.BOARD) {
                    val environmentFilter = settings.environmentFilter
                    // A project that was removed, or that the environment filter hides, is not a filter any more.
                    val filter = boardFilter?.takeIf { id -> state.shownProjects(environmentFilter).any { it.id == id } }
                    val columns = remember(state.projects, infos, filter, environmentFilter) { state.board(filter, infos, environmentFilter) }
                    // "All projects" says how many agents there are whatever the project filter is, but not what the environment filter leaves out.
                    val agentsOnBoard = remember(state.projects, infos, environmentFilter) { state.board(null, infos, environmentFilter).values.sumOf { it.size } }
                    val board: @Composable (Modifier) -> Unit = { boardModifier ->
                        AgentBoard(columns, handles, now, vertical, onOpen = openTerminal, usages = usages, modifier = boardModifier, onOpenWindow = onOpenBoardWindow, environments = environmentListing.names,
                            emptyBecauseOfFilter = state.emptyBoardMessage(environmentListing.names, columns, infos, filter), onShowAllEnvironments = { setEnvironmentFilter(EnvironmentFilter.NONE) })
                    }
                    // Presentation mode shows the board alone, as it shows the terminals alone.
                    if (vertical) {
                        Column(Modifier.fillMaxSize()) {
                            if (!controller.presenting) BoardTabs(state, filter, { boardFilter = it }, states = agentStates, available = environmentListing.names, onEnvironmentFilter = setEnvironmentFilter)
                            board(Modifier.weight(1f))
                            if (!controller.presenting) usageBar()
                        }
                    } else {
                        Row(Modifier.fillMaxSize()) {
                            if (!controller.presenting) BoardSidebar(state, filter, { boardFilter = it }, states = agentStates, usage = { usageSection() }, agents = agentsOnBoard, available = environmentListing.names, onEnvironmentFilter = setEnvironmentFilter)
                            board(Modifier.weight(1f))
                        }
                    }
                } else if (vertical) {
                    Column(Modifier.fillMaxSize()) {
                        // Presentation mode shows only the terminals.
                        if (!controller.presenting) ProjectTabs(
                            state, store,
                            onAddProject = addProject,
                            onOpenRecent = openRecent,
                            onRemoveProject = { removing = it },
                            onReveal = reveal,
                            ides = projectIdes,
                            onOpenIn = openProjectIn,
                            renamingProject = renamingProject,
                            onRenamingProject = { renamingProject = it },
                            onNewWorkspace = { project -> renamingWorkspace = store.addWorkspace(project) },
                            states = agentStates,
                            environments = environmentControls,
                        )
                        if (!controller.presenting) WorkspaceTabs(
                            project = state.selectedProject,
                            selectedWorkspace = state.selection.workspace,
                            // The panes under the run that is shown are not split.
                            selectedTerminal = state.selection.terminal.takeUnless { selectedRun?.shown == true },
                            store = store,
                            renamingWorkspace = renamingWorkspace,
                            onRenamingWorkspace = { renamingWorkspace = it },
                            onCloseWorkspace = closeWorkspace,
                            onNewWorkspace = newWorkspace,
                            states = agentStates,
                            gits = gits,
                            onWorkspaceIde = workspaceIde,
                            onRunWorkspace = controller::openRun,
                            run = selectedRun,
                            runActions = runActions,
                            environments = environmentControls,
                            environmentFilter = settings.environmentFilter,
                        )
                        area(Modifier.weight(1f).fillMaxWidth(), false)
                        if (!controller.presenting) usageBar()
                    }
                } else {
                    Row(Modifier.fillMaxSize()) {
                        if (controller.presenting) {
                            // Only the terminals, without the header of their workspace either.
                        } else if (settings.sidebarCollapsed) {
                            Rail(
                                state, store, onAddProject = addProject, onOpenRecent = openRecent, states = agentStates, gits = gits, environments = environmentListing.names,
                                usage = {
                                    if (usageInPanel) Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OpenSessionsLine(openSessions, UsageVariant.RAIL, hidden = settings.usageHidden)
                                        UsageList(detectedAgents.filter { it.id in settings.usageShown }, readings, usageNow, UsageVariant.RAIL, hidden = settings.usageHidden, noEnvironment = usageEnvironments.isEmpty())
                                    }
                                },
                            )
                        } else {
                            Sidebar(
                                state = state,
                                store = store,
                                onAddProject = addProject,
                                onOpenRecent = openRecent,
                                onRemoveProject = { removing = it },
                                onCloseWorkspace = closeWorkspace,
                                onReveal = reveal,
                                ides = projectIdes,
                                onOpenIn = openProjectIn,
                                onWorkspaceIde = workspaceIde,
                                onRunWorkspace = controller::openRun,
                                renamingProject = renamingProject,
                                onRenamingProject = { renamingProject = it },
                                renamingWorkspace = renamingWorkspace,
                                onRenamingWorkspace = { renamingWorkspace = it },
                                states = agentStates,
                                gits = gits,
                                usage = { usageSection() },
                                environments = environmentControls,
                            )
                        }
                        area(Modifier.weight(1f).fillMaxHeight(), !controller.presenting)
                    }
                }
            }

            if (settings.showUsage && settings.usageInWindow) {
                UsageWindow(
                    settings.effectiveUiScale, directories.usageWindowFile,
                    onClose = { store.updateSettings { it.copy(usageInWindow = false) } },
                ) {
                    // As the window is shaped: a wide one has the bar of the vertical layout (the agents side by side), a tall one the list of the sidebar.
                    val windowSize = LocalWindowInfo.current.containerSize
                    if (windowSize.width > windowSize.height) {
                        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            UsageBarRow(detectedAgents, readings, settings.usageShown, settings.compactUsage, usageNow, setCompact, setShown, hidden = settings.usageHidden, onHidden = setHidden, refreshing = refreshingUsage, onRefresh = usage::refreshNow, openSessions = openSessions, onOpenSessions = setOpenSessions, noEnvironment = usageEnvironments.isEmpty())
                        }
                    } else {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            UsageSection(detectedAgents, readings, settings.usageShown, settings.compactUsage, usageNow, setCompact, setShown, hidden = settings.usageHidden, onHidden = setHidden, refreshing = refreshingUsage, onRefresh = usage::refreshNow, openSessions = openSessions, onOpenSessions = setOpenSessions, noEnvironment = usageEnvironments.isEmpty())
                        }
                    }
                }
            }
            // Starting the shells of workspaces again with another environment: the terminals where something runs are listed.
            val environmentRestartDialog: @Composable (EnvironmentRestart) -> Unit = { request ->
                val workspaces = state.projects.flatMap { it.workspaces }.filter { it.id in request.workspaces }
                if (workspaces.isEmpty()) {
                    controller.environmentRestart = null
                } else {
                    RestartWorkspacesDialog(
                        workspaces = workspaces.map { it.name },
                        environment = request.environment,
                        terminals = workspaces.flatMap { it.layout.terminals() }.map { describe(it).copy(running = running(it.id)) }
                            .filter { it.running || it.state.isActive() },
                        later = request.later,
                        onConfirm = { controller.answerEnvironmentRestart(now = true) },
                        onCancel = { controller.answerEnvironmentRestart(now = false) },
                    )
                }
            }
            controller.environmentRestart?.takeIf { !it.fromSettings }?.let { environmentRestartDialog(it) }
            if (controller.settingsOpen) {
                SettingsWindow(
                    settings.effectiveUiScale, directories.settingsWindowFile, controller.settingsFocusTick,
                    onClose = { controller.settingsOpen = false },
                ) {
                    SettingsContent(
                        page = controller.settingsPage,
                        onPage = { controller.settingsPage = it },
                        settings = settings,
                        onChange = store::updateSettings,
                        schemes = ITermColorSchemes.entries,
                        fontFamilies = families,
                        shortcuts = shortcutMap,
                        onShortcuts = { changed -> store.updateSettings { it.copy(shortcuts = changed.overrides) } },
                        agents = detected,
                        onAbout = { openAbout() },
                        shells = installedShells,
                        environments = environmentListing,
                        environmentActions = EnvironmentActions(
                            projectsWithoutEnvironment = state.projectsWithoutEnvironment().size,
                            onRefresh = registry.environments::refresh,
                            onAddFolder = controller::addEnvironmentFolder,
                            onOpenFolder = { controller.openEnvironmentsFolder(it) },
                            onApplyDefault = controller::applyDefaultEnvironment,
                            projectsOffFolder = settings.environmentFolders.associate { it.folder to state.projectsOffFolder(it.folder).size },
                            onAddProjectFolder = controller::addProjectFolder,
                            onApplyProjectFolder = controller::applyFolderEnvironment,
                        ),
                        updates = updates,
                        onDetectAgents = { detectTick++ },
                        usageStatuses = Agent.entries.mapNotNull { agent -> usageStatus(agent, agent in detected, settings.usageShown, usageProblems)?.let { agent to it } }.toMap(),
                        onUsageShown = setShown,
                        overlay = { controller.environmentRestart?.takeIf { it.fromSettings }?.let { environmentRestartDialog(it) } },
                    )
                }
            }
            if (paletteOpen) {
                // Whether something is selected is asked when the palette opens, once: that is when there is a choice to make, and asking takes the lock
                // of the terminal that its output is written under.
                val hasSelection = remember { selectedSession()?.selectedText() != null }
                val defaultShellLabel = remember { ShellLaunch.default().label }
                val commands = remember(state, infos, handles, vertical, shortcutMap, controller.presenting, controller.teaching, installedShells) {
                    paletteCommands(
                        state, infos, titleOf = { spec -> describe(spec).title }, handlers = controller.paletteHandlers(), vertical = vertical,
                        hasSelection = hasSelection, presenting = controller.presenting, teaching = controller.teaching,
                        shells = installedShells, defaultShellLabel = defaultShellLabel,
                    )
                }
                CommandPalette(
                    commands.entries,
                    onRun = { entry ->
                        paletteOpen = false
                        // What was run is shown in presentation mode, with its shortcut when it has one, which the audience learns then.
                        if (controller.showingKeys) controller.presentedKeys.show(entry.shortcut?.takeIf { it.isNotEmpty() }?.let { PresentedKey(it, entry.label) } ?: PresentedKey(entry.label))
                        commands.run(entry)
                    },
                    onDismiss = { paletteOpen = false },
                )
            }
            if (controller.searchingAll) {
                // What was read of the terminals is kept while the popup is open, and let go of with it.
                val engine = remember { AllTerminalsSearch() }
                val search = remember(engine) {
                    { query: String ->
                        val current = store.state.value
                        val sessions = controller.handles
                        engine.search(query, current.searchOrder().mapNotNull { id -> sessions[id]?.session?.let { SearchTarget(id, it) } })
                    }
                }
                SearchAllPopup(
                    search = search,
                    terminalOf = { id ->
                        state.locate(id)?.let { location -> SearchedTerminal(describe(location.terminal).title, "${location.project.name} / ${location.workspace.name}") }
                    },
                    onOpen = controller::openSearchResult,
                    onDismiss = { controller.searchingAll = false },
                )
            }
            if (recentOpen) {
                // The folders that can be opened are asked once, when the list opens.
                val projects = remember { recent.closed(store.state.value) }
                RecentProjectsPopup(projects, onOpen = { controller.openRecentProject(it.directory, it.name) }, onDismiss = { controller.recentOpen = false })
            }
            // Not in presentation mode: nothing of another terminal comes on the screen by itself during a demo. It is kept as when it is drawn, so the
            // bell and what has been seen do not change.
            toast?.takeIf { !controller.presenting }?.let { item ->
                AgentToast(item, now, onClick = { openTerminal(item.terminal.id) }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp))
            }
            picking?.let { target ->
                val chosen = when (target) {
                    is SchemeTarget.Default -> settings.colorScheme(target.dark)
                    is SchemeTarget.Terminal -> state.locate(target.id)?.terminal?.colorScheme
                }
                ColorSchemePicker(
                    entries = ITermColorSchemes.entries,
                    selected = chosen,
                    // A terminal that follows the default shows the one of the application's theme now, and takes the other with it.
                    defaultName = if (target is SchemeTarget.Terminal) defaultScheme else null,
                    defaultLabel = if (target is SchemeTarget.Terminal) "${settings.lightColorScheme} / ${settings.darkColorScheme}" else null,
                    mode = (target as? SchemeTarget.Default)?.dark,
                    onMode = { mode -> picking = SchemeTarget.Default(mode) },
                    onSelect = { name ->
                        when (target) {
                            is SchemeTarget.Default -> if (name != null) {
                                store.updateSettings { if (target.dark) it.copy(darkColorScheme = name) else it.copy(lightColorScheme = name) }
                            }
                            is SchemeTarget.Terminal -> store.setColorScheme(target.id, name)
                        }
                    },
                    onClose = { picking = null },
                )
            }
            closingWorkspace?.let { id ->
                val workspace = state.projects.flatMap { it.workspaces }.firstOrNull { it.id == id }
                if (workspace == null) {
                    closingWorkspace = null
                } else {
                    CloseWorkspaceDialog(
                        workspaceName = workspace.name,
                        terminals = workspace.layout.terminals().map { describe(it).copy(running = running(it.id)) } +
                            listOfNotNull(runTerminals[id]?.takeIf { !it.ended }?.let(describeRun)),
                        onConfirm = { store.closeWorkspace(id); closingWorkspace = null },
                        onCancel = { closingWorkspace = null },
                    )
                }
            }
            closingTerminal?.let { id ->
                val location = state.locate(id)
                if (location == null) {
                    closingTerminal = null
                } else {
                    val summary = describe(location.terminal)
                    val confirm = { store.closeTerminal(id); closingTerminal = null }
                    val cancel = { closingTerminal = null }
                    if (location.workspace.layout.terminals().size == 1) CloseLastTerminalDialog(location.workspace.name, summary, confirm, cancel)
                    else CloseTerminalDialog(summary, confirm, cancel)
                }
            }
            restartingTerminal?.let { id ->
                val location = state.locate(id)
                if (location == null) {
                    restartingTerminal = null
                } else {
                    RestartTerminalDialog(describe(location.terminal), onConfirm = { registry.restart(id); restartingTerminal = null }, onCancel = { restartingTerminal = null })
                }
            }
            controller.restoring?.let { request ->
                RestoreProjectDialog(request.saved, onRestore = { controller.answerRestore(true) }, onFresh = { controller.answerRestore(false) })
            }
            removing?.let { id ->
                val project = state.projects.firstOrNull { it.id == id }
                if (project == null) removing = null else RemoveProjectDialog(project, onConfirm = { store.removeProject(id); removing = null }, onCancel = { removing = null })
            }
            pasting?.let { request ->
                PasteDialog(request.text, onConfirm = { request.answer.complete(true) }, onCancel = { request.answer.complete(false) })
            }
            controller.choosingIde?.let { request ->
                val workspace = state.projects.flatMap { it.workspaces }.firstOrNull { it.id == request.workspace }
                if (workspace != null) {
                    OpenFileDialog(request.file, workspace.name, ides, onOpen = controller::answerIde, onCancel = { controller.choosingIde = null })
                }
            }
            controller.choosingImageOpener?.let { request ->
                val workspace = state.projects.flatMap { it.workspaces }.firstOrNull { it.id == request.workspace }
                if (workspace != null) {
                    OpenImageDialog(request.file, workspace.name, onOpen = controller::answerImageOpener, onCancel = { controller.choosingImageOpener = null })
                }
            }
            controller.editingWorkspaceIde?.let { id ->
                val workspace = state.projects.flatMap { it.workspaces }.firstOrNull { it.id == id }
                if (workspace != null) {
                    WorkspaceIdeDialog(
                        workspace.name, ides, Ide.named(workspace.ide),
                        onChoose = { ide -> controller.setWorkspaceIde(id, ide) }, onCancel = { controller.editingWorkspaceIde = null },
                    )
                }
            }
            controller.exportingHistory?.let { id ->
                val terminal = state.locate(id)?.terminal ?: return@let
                // Followed while the dialog is open (the program may leave it), from the frames, which a hidden session keeps it in too; only its
                // changes draw the window again, not every frame.
                val frames = handles[id]?.session?.frames
                val alternateScreen by remember(frames) { frames?.map { it.alternateScreen }?.distinctUntilChanged() ?: flowOf(false) }
                    .collectAsState(frames?.value?.alternateScreen == true)
                ExportHistoryDialog(describe(terminal).title, alternateScreen, controller.lastExportFormat, controller::answerExport) {
                    controller.exportingHistory = null
                }
            }
            controller.runRequest?.let { request ->
                RunDialog(
                    request.initial, request.directory, request.interrupts, onRun = controller::answerRun, onCancel = { controller.runRequest = null },
                    ask = aiCommand?.let { command ->
                        suspend {
                            withContext(Dispatchers.IO) {
                                AiPrompt.ask(
                                    command, RUN_COMMAND_PROMPT, java.nio.file.Path.of(request.directory), AgentDetection.knownLoginPath,
                                    environment = controller.environmentFor(request.workspace),
                                )
                            }
                        }
                    },
                    askTick = controller.askRunTick,
                )
            }
            controller.stoppingRun?.let { workspace ->
                StopRunConfirmation(
                    runTerminals[workspace]?.command.orEmpty(),
                    onConfirm = { controller.answerStopRun(true) }, onCancel = { controller.answerStopRun(false) },
                )
            }
            controller.diagnosing?.let { diagnosis ->
            CommandAnswerDialog(
                diagnosis.question, diagnosis.run, diagnosis.answer, diagnosis.note,
                typeLabel = if (diagnosis.target is CommandTarget.Run) "Put in the run question" else "Type it",
                onType = controller::typeCorrection,
                onCopy = ::copyToClipboard,
                onRetry = controller::retryDiagnosis,
                onClose = controller::closeDiagnosis,
            )
        }
        controller.requestingCommand?.let { request ->
            CommandRequestDialog(
                request.directory, request.shell, request.answer, request.asking, request.note,
                onAsk = controller::askForCommand,
                onType = controller::typeRequestedCommand,
                onCopy = ::copyToClipboard,
                onClose = controller::closeCommandRequest,
            )
        }
        controller.restartingRun?.let { workspace ->
                RestartRunConfirmation(
                    runTerminals[workspace]?.command.orEmpty(),
                    onConfirm = { controller.answerRestartRun(true) }, onCancel = { controller.answerRestartRun(false) },
                )
            }
            controller.confirmingRun?.let { launch ->
                StopRunDialog(
                    runTerminals[launch.workspace]?.command.orEmpty(), launch.command,
                    onConfirm = { controller.answerRunConfirmation(true) }, onCancel = { controller.answerRunConfirmation(false) },
                )
            }
            controller.exportFailure?.let { message ->
                MessageDialog("Could not export the history", message) { controller.exportFailure = null }
            }
            if (controller.installQuestion) InstallDialog(updates.install) { controller.installQuestion = false }
            controller.quitting?.let { request ->
                val stopped = controller.stoppedByQuitting().map { location ->
                    describe(location.terminal).copy(running = running(location.terminal.id), place = "${location.project.name} / ${location.workspace.name}")
                } + controller.activeRuns().mapNotNull { run ->
                    val place = state.projects.firstNotNullOfOrNull { project -> project.workspaces.firstOrNull { it.id == run.workspace }?.let { "${project.name} / ${it.name}" } }
                    place?.let { describeRun(run).copy(place = it) }
                }
                QuitDialog(stopped, onConfirm = { request.answer.complete(true) }, onCancel = { request.answer.complete(false) })
            }
            // Over everything, the palette and the dialogs too: what the audience follows.
            if (controller.showingKeys) PresentedKeysOverlay(controller.presentedKeys, Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp))
        }
    }
}

/** How long a notice stays. */
private const val TOAST_MS = 6_000L

// How long the periods of the spend lines stay the same before the agents are read again for them.
private const val SPEND_SETTLE_MS = 400L

/** What a project without workspaces shows. */
/**
 * Whether the user is looking at the terminal [id]: it is the selected one, the terminals are shown (not the board), and the window has the focus.
 * What happens in a terminal that they are not looking at is told in a notice and kept in the bell.
 */
internal fun KattyState.lookingAt(id: TerminalId, windowFocused: Boolean): Boolean =
    id == selection.terminal && windowFocused && settings.view == MainView.TERMINALS

@Composable
private fun EmptyProject(modifier: Modifier, onNewWorkspace: () -> Unit) {
    Column(modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("This project has no workspace.", color = Katty.colors.muted)
        ShortcutTooltip("New workspace", AppShortcut.NEW_WORKSPACE.label) {
            DefaultButton(onClick = onNewWorkspace) { Text("New workspace") }
        }
    }
}

@Composable
private fun RemoveProjectDialog(project: Project, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val terminals = project.workspaces.sumOf { it.layout.terminals().size }
    ConfirmDialog(
        title = "Remove “${project.name}”?",
        message = "Removing this project closes its workspaces and ends its terminals. Its folder stays on your disk, " +
            "and they come back as they were when it is opened again from the recent projects.",
        confirmLabel = "Remove project",
        onConfirm = onConfirm,
        onCancel = onCancel,
        details = {
            if (project.workspaces.isEmpty()) {
                Text("No workspaces.", color = Katty.colors.muted)
            } else {
                for (workspace in project.workspaces) {
                    val count = workspace.layout.terminals().size
                    Text("${workspace.name}  ·  ${if (count == 1) "1 terminal" else "$count terminals"}", color = Katty.colors.text)
                }
                Text("$terminals terminals in all", color = Katty.colors.muted)
            }
        },
    )
}

/**
 * Asks whether a project that was removed comes back as it was when its folder is added again: Enter restores it, Escape opens it fresh. It lists its
 * workspaces and the programs that are started again in their terminals.
 */
@Composable
internal fun RestoreProjectDialog(saved: Project, onRestore: () -> Unit, onFresh: () -> Unit) {
    ConfirmDialog(
        title = "Restore “${saved.name}”?",
        message = "This project was removed with its workspaces and terminals. They can come back as they were, with the programs and agents that " +
            "ran in them, or it can open with a new shell.",
        confirmLabel = "Restore",
        cancelLabel = "Don't restore",
        destructive = false,
        onConfirm = onRestore,
        onCancel = onFresh,
        details = {
            for (workspace in saved.workspaces) {
                val terminals = workspace.layout.terminals()
                val programs = terminals.mapNotNull { it.running?.let(::programName) }
                val count = if (terminals.size == 1) "1 terminal" else "${terminals.size} terminals"
                Text(listOf(workspace.name, count).plus(programs).joinToString("  ·  "), color = Katty.colors.text)
            }
        },
    )
}

// What a program that runs again is called: its agent's name, else its command.
private fun programName(running: RunningCommand): String =
    running.agent?.let(Agent::byId)?.displayName ?: running.argv.firstOrNull()?.let(::programName).orEmpty()

// The folder, selected in its own: the file manager of the system shows it, and opens nothing (see DesktopIntegration.reveal).
internal fun revealInFileManager(directory: String) = desktopIntegration.reveal(directory)
