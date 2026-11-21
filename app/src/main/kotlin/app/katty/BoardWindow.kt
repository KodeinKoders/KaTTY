package app.katty

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import app.katty.core.WindowFile
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.window.rememberWindowState
import org.jetbrains.jewel.window.DecoratedWindow
import app.katty.core.AgentInfo
import app.katty.core.AgentStates
import app.katty.core.AgentState
import app.katty.core.FinishedCommand
import app.katty.core.attention
import app.katty.core.SessionUsage
import app.katty.core.KattyState
import app.katty.core.Orientation
import app.katty.core.ProjectId
import app.katty.core.TerminalId
import app.katty.core.EnvironmentFilter
import app.katty.core.environmentNames
import app.katty.core.shownProjects
import app.katty.core.board
import app.katty.core.orientation
import app.katty.screens.AgentBoard
import app.katty.screens.BoardTabs
import app.katty.screens.emptyBoardMessage
import app.katty.terminals.AgentTracker
import app.katty.terminals.SessionRegistry
import app.katty.terminals.SessionUsageTracker
import app.katty.terminals.TerminalHandle
import app.katty.ui.UiScale
import kotlinx.coroutines.delay

/** How long after it opened at launch the board window hands the focus it is given back to the main window. */
private const val LAUNCH_FOCUS_WINDOW_MS = 2_000L

/** The size of the board window the first time it is opened. */
internal const val BOARD_WINDOW_WIDTH = 1100f
internal const val BOARD_WINDOW_HEIGHT = 720f

/**
 * The agent board in a window of its own, to keep on another screen: only the board, with its own project filter. A card that is clicked
 * selects its terminal in the main window, through [bridge]. Closing it only closes it. It is opened again at the next launch when it was open
 * when the application was closed (not when the user closed it), and when it is opened it is where it was last closed, from [windowFile].
 *
 * @param restoredAtLaunch Whether it is opened by itself, at the launch of the application: the user did not ask for it, so the focus is given
 * back to the main window when this one takes it (through [bridge]). One that is opened from the button or the palette keeps it.
 * @param focusTick Changes when the button that opens it is pressed while it is already open: it comes to the front.
 */
@Composable
fun BoardWindow(
    store: app.katty.core.KattyStore,
    tracker: AgentTracker,
    sessionUsage: SessionUsageTracker,
    registry: SessionRegistry,
    bridge: WindowBridge,
    focusTick: Int,
    windowFile: WindowFile,
    restoredAtLaunch: Boolean,
    onClose: () -> Unit,
) {
    val state by store.state.collectAsState()
    val infos by tracker.infos.collectAsState()
    val usages by sessionUsage.usages.collectAsState()
    val handles by registry.handles.collectAsState()
    val now = rememberNow()
    // Where it was, unless that is on a screen that is gone.
    val geometry = remember { windowFile.load().sanitized(screens()) }
    val windowState = rememberWindowState(placement = geometry.mode.toPlacement(), position = geometry.toPosition(), size = geometry.toSize())
    // Closed by the user, as against the application quitting with it open: the next launch opens it again in the second case only.
    val closedByUser = remember { booleanArrayOf(false) }
    val flush = keepWindowGeometry(windowState, windowFile, geometry, open = { !closedByUser[0] })
    // It is open from now on, for a launch that comes before anything about it changes.
    LaunchedEffect(Unit) { flush() }
    // Quitting writes it too (see WindowBridge).
    val latestFlush = rememberUpdatedState(flush)
    DisposableEffect(bridge) {
        val write = { latestFlush.value() }
        bridge.flushBoardWindow = write
        onDispose { if (bridge.flushBoardWindow === write) bridge.flushBoardWindow = null }
    }
    val closeByUser = { closedByUser[0] = true; flush(); onClose() }
    DecoratedWindow(
        onCloseRequest = closeByUser,
        title = "KaTTY — Agent board",
        icon = remember { AppIcon.painter() },
        state = windowState,
        // ⌘W closes the window that has the focus, as it does in any window of the system.
        onPreviewKeyEvent = { event ->
            val close = event.type == KeyEventType.KeyDown && event.isCommandPressed() && !event.isShiftPressed && !event.isAltPressed && event.key == Key.W
            if (close) closeByUser()
            close || jumpFromTheBoardWindow(event, store.state.value, tracker.infos.value, tracker.finishedCommands.value) { bridge.openTerminal.tryEmit(it) }
        },
    ) {
        LaunchedEffect(focusTick) { if (focusTick > 0) window.toFront() }
        // A window that opens takes the focus. At launch the main window is the one that is meant to have it: when this one is given it, once,
        // it is handed back, if that is in the moments after it opened. The system may not give it at all, and a focus that comes later is the
        // user's click on this window, which must not bring the main one in front.
        if (restoredAtLaunch) {
            LaunchedEffect(window) {
                val listener = object : java.awt.event.WindowAdapter() {
                    override fun windowGainedFocus(event: java.awt.event.WindowEvent) {
                        window.removeWindowFocusListener(this)
                        bridge.focusMain.tryEmit(Unit)
                    }
                }
                window.addWindowFocusListener(listener)
                try {
                    delay(LAUNCH_FOCUS_WINDOW_MS)
                } finally {
                    window.removeWindowFocusListener(listener)
                }
            }
        }
        UiScale(state.settings.effectiveUiScale) {
            ShortTitleBar("Agent board")
            val size = LocalWindowInfo.current.containerSize
            val vertical = state.settings.layout.orientation(size.width.toFloat(), size.height.toFloat()) == Orientation.VERTICAL
            val environments by registry.environments.listing.collectAsState()
            BoardWindowContent(state, infos, handles, now, vertical, onOpen = { bridge.openTerminal.tryEmit(it) }, usages = usages, environments = environments.names,
                onEnvironmentFilter = { filter -> store.updateSettings { it.copy(environmentFilter = filter) } })
        }
    }
}

/**
 * The shortcut that jumps to the next terminal that needs the user, when the board window has the keyboard: coming back to the application gives it
 * to the window that was in front last, and the shortcuts of the main window are the main window's. The terminal is opened as a card that is clicked
 * is ([open]: the main window goes to it, comes to the front and gives it the keyboard); with none that needs the user, nothing happens, as in the
 * main window. The state is read when the key is pressed ([state], [infos], [commands]), not from the last drawing.
 *
 * @return Whether [event] was that shortcut, which is then the window's, whether or not a terminal needed the user.
 */
internal fun jumpFromTheBoardWindow(
    event: KeyEvent,
    state: KattyState,
    infos: Map<TerminalId, AgentInfo>,
    commands: Map<TerminalId, FinishedCommand>,
    open: (TerminalId) -> Unit,
): Boolean {
    if (event.appShortcut() != AppShortcut.JUMP_TO_WAITING) return false
    state.attention(infos, commands).next(state, state.selection.terminal)?.let(open)
    return true
}

/**
 * What the board window shows, apart from the window: the project tabs, which filter only this board, and the board, with no button to open
 * it in a window since it is in one. No terminal is drawn, so [handles] is only what the cards say of their program.
 */
@Composable
fun BoardWindowContent(
    state: KattyState,
    infos: Map<TerminalId, AgentInfo>,
    handles: Map<TerminalId, TerminalHandle>,
    now: Long,
    vertical: Boolean,
    onOpen: (TerminalId) -> Unit,
    modifier: Modifier = Modifier,
    usages: Map<TerminalId, SessionUsage> = emptyMap(),
    environments: Set<String>? = null,
    onEnvironmentFilter: ((EnvironmentFilter) -> Unit)? = null,
) {
    var chosen by remember { mutableStateOf<ProjectId?>(null) }
    val environmentFilter = state.settings.environmentFilter
    // A project that was removed, or that the environment filter hides, is not a filter any more.
    val filter = chosen?.takeIf { id -> state.shownProjects(environmentFilter).any { it.id == id } }
    val agentStates = remember(infos) { object : AgentStates { override fun stateOf(id: TerminalId) = infos[id]?.state ?: AgentState.IDLE } }
    val columns = remember(state.projects, infos, filter, environmentFilter) { state.board(filter, infos, environmentFilter) }
    Column(modifier.fillMaxSize()) {
        BoardTabs(state, filter, { chosen = it }, states = agentStates, available = environments, onEnvironmentFilter = onEnvironmentFilter)
        AgentBoard(columns, handles, now, vertical, onOpen, Modifier.weight(1f), usages = usages, environments = environments,
            emptyBecauseOfFilter = environments?.let { state.emptyBoardMessage(it, columns, infos, filter) },
            onShowAllEnvironments = onEnvironmentFilter?.let { change -> { change(EnvironmentFilter.NONE) } })
    }
}
