package app.katty.screens

import app.katty.ui.requestFocusIfAttached
import app.katty.ui.ShortcutTooltip
import java.awt.event.KeyEvent as Awt
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.isCtrlPressed
import app.katty.TerminalKeys
import app.katty.KeyBinding
import androidx.compose.foundation.layout.PaddingValues
import app.katty.ui.uiScaleFactor
import app.katty.AppShortcut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import app.katty.ui.LocalUnscaledDensity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.katty.core.AgentState
import app.katty.core.SessionUsage
import app.katty.core.GitInfo
import app.katty.core.GitKind
import app.katty.core.SplitDirection
import app.katty.core.TerminalSpec
import app.katty.core.terminalIdentity
import app.katty.core.terminals
import app.katty.copyToClipboard
import app.katty.platform.desktopIntegration
import app.katty.readClipboard
import app.katty.terminal.compose.Terminal
import app.katty.ui.AgentGlyph
import app.katty.ui.AgentTile
import app.katty.ui.SessionUsageBadge
import app.katty.ui.ButtonSize
import app.katty.ui.Icon
import app.katty.ui.glyph
import app.katty.ui.onDoubleClick
import app.katty.ui.onSecondaryClick
import app.katty.ui.InlineRename
import app.katty.ui.KattyIconButton
import app.katty.ui.KattyMenu
import app.katty.ui.Katty
import app.katty.ui.KattyIcons
import app.katty.ui.StateGlyph
import app.katty.ui.TileSize
import app.katty.ui.OneLine
import androidx.compose.runtime.withFrameNanos
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import app.katty.core.BellMode
import app.katty.core.OptionKey
import app.katty.core.SecureInput
import app.katty.terminal.compose.TerminalBell
import app.katty.terminal.compose.openInBrowser
import app.katty.terminal.compose.TerminalOptionAsAlt
import app.katty.terminal.compose.TerminalSecureInput

/** The height of the header of a pane. */
val PANE_HEADER_HEIGHT = 30.dp

private val PANE_RADIUS = 6.dp

/**
 * The space between a terminal and the edge of its pane, in the terminal's own background color, so that its text is not against the border. The
 * grid is what is left, which is what the program is given: it is in `dp`, so that it does not grow with the text of the application.
 */
internal val TERMINAL_PADDING = 4.dp

/**
 * A terminal in its pane: a header, and the terminal. The focused pane has the accent ring; a click in a terminal, or anything that gives it
 * the keyboard focus, makes it the focused one.
 *
 * @param floating Whether it is the maximized one, over the others: it has the button to put it back.
 * @param terminalSize The size its terminal is laid out at, whatever the pane's: the pane shows what fits. The maximized pane grows from its place
 * to its final bounds, and a terminal that followed it would be resized, and its program with it, on every frame.
 * @param hollow Whether it only holds the place of a terminal that is shown floating: its session has one view only.
 */
@Composable
internal fun PaneView(spec: TerminalSpec, context: PaneContext, floating: Boolean = false, hollow: Boolean = false, terminalSize: DpSize? = null) {
    val colors = Katty.colors
    val focused = context.selected == spec.id
    val handle = context.handles[spec.id]
    val shape = RoundedCornerShape(PANE_RADIUS)
    var contextAt by remember { mutableStateOf<IntOffset?>(null) }
    // The bar of a command that was right-clicked: its menu selects the command's output, and asks the AI about it.
    var markMenu by remember { mutableStateOf<app.katty.terminal.compose.TerminalCommandMarkMenu?>(null) }
    // The exit code of the shell once it has ended: `null` while it runs.
    val exitCode = handle?.session?.exited?.collectAsState()?.value

    // The focused terminal has the keyboard, unless something else is being typed in, or its find bar when it opened on a row that the search of
    // every terminal found: it has that text, and Enter goes to the next match. The terminal may not be composed yet.
    val findFocus = remember { FocusRequester() }
    LaunchedEffect(handle, focused, context.focusTerminals, context.focusTick, hollow, context.actions.findRequest) {
        if (focused && context.focusTerminals && handle != null && !hollow) {
            withFrameNanos { }
            val toFindBar = context.actions.finding == spec.id && context.actions.findQuery.isNotEmpty()
            (if (toFindBar) findFocus else handle.focus).requestFocusIfAttached()
        }
    }

    // Where the terminal that floats came from is left empty: drawn, it would show as a second pane behind the one that moves.
    if (hollow) {
        Spacer(Modifier.fillMaxSize())
        return
    }

    // What the user does with the terminal: typing in it, clicking in its pane. Remembered, since it is a key of the pointer's handler.
    val interaction = rememberUpdatedState(context.actions.onInteraction)
    val onInteraction = remember(spec.id) { { interaction.value(spec.id) } }
    Column(
        Modifier.fillMaxSize()
            .clip(shape)
            .background(colors.panel)
            // The ring is the border of the design plus the shadow around it: 2 px of the accent, 1 px of the line otherwise.
            .border(if (focused) 2.dp else 1.dp, if (focused) colors.accent else colors.line, shape)
            .onFocusChanged { if (it.hasFocus) context.store.focus(spec.id) }
            .userInteraction(onInteraction)
            // Select all is the terminal's, whenever it has the focus: in a text field of the pane, it is the field's.
            .onPreviewKeyEvent { event ->
                val session = handle?.session ?: return@onPreviewKeyEvent false
                val pressed = KeyBinding(event.key.nativeKeyCode, event.isMetaPressed, event.isCtrlPressed, event.isAltPressed, event.isShiftPressed)
                if (event.type != KeyEventType.KeyDown || pressed != TerminalKeys.own(Awt.VK_A)) return@onPreviewKeyEvent false
                session.selectAll()
                true
            },
    ) {
        // What the terminal is called: the name the user gave it, else the agent that reports in it, else the program that runs in it, else
        // its shell. An agent's own name is the one of its tile.
        val info = context.infos[spec.id]
        val report = info?.report
        val process = handle?.processName?.collectAsState()?.value
        val identity = terminalIdentity(spec.name, report, process, handle?.shellName ?: "zsh")
        val title = identity.title
        // The menu of the terminal: from the button of its header, from a right click anywhere on the header, and after the items of the
        // terminal's own right-click menu.
        var paneMenu by remember { mutableStateOf(false) }
        var headerMenuAt by remember { mutableStateOf<IntOffset?>(null) }
        val menuEntries = {
            terminalMenu(
                context.actions.destinations,
                spec.colorScheme ?: "Default",
                TerminalMenuActions(
                    colorScheme = { context.actions.onColorScheme(spec.id) },
                    rename = { context.actions.onRename(spec.id) },
                    useProcessName = if (spec.name != null) ({ context.store.renameTerminal(spec.id, null) }) else null,
                    splitRight = { context.store.splitVisually(spec.id, right = true, flipped = context.flipped) },
                    splitDown = { context.store.splitVisually(spec.id, right = false, flipped = context.flipped) },
                    // As the button of the header: the maximized one is put back, and a terminal alone in its workspace has nothing to be maximized over.
                    maximize = when {
                        floating -> ({ context.store.maximize(null) })
                        context.workspace.layout.terminals().size > 1 -> ({ context.store.maximize(spec.id) })
                        else -> null
                    },
                    maximized = floating,
                    moveTo = { context.actions.onMove(spec.id, it) },
                    copyDirectory = { copyToClipboard(spec.directory) },
                    exportHistory = { context.actions.onExportHistory(spec.id) },
                    restart = { context.actions.onReopen(spec.id) },
                    close = { context.actions.onClose(spec.id) },
                ),
                vertical = context.flipped,
            )
        }
        // Presentation mode shows only the terminals: the accent ring still says which pane has the keyboard, and its menu is at the end of the
        // terminal's right-click menu.
        if (context.headers) Box {
            PaneHeader(
                title = title,
                glyph = identity.agent.glyph(),
                state = report?.state ?: AgentState.IDLE,
                stateLabel = if (exitCode != null) "Exited" else null,
                git = handle?.git?.collectAsState()?.value,
                usage = context.usages[spec.id],
                modifier = Modifier.onSecondaryClick { at ->
                    context.store.focus(spec.id)
                    headerMenuAt = IntOffset(at.x.toInt(), at.y.toInt())
                },
                renaming = context.actions.renaming == spec.id,
                onRename = { context.actions.onRename(spec.id) },
                onRenamed = { context.actions.onRenamed(spec.id, it) },
                trailing = {
                    if (floating) {
                        KattyIconButton(KattyIcons.Restore, "Restore pane", { context.store.maximize(null) }, size = ButtonSize.COMPACT, shortcut = AppShortcut.MAXIMIZE.label)
                    } else if (context.workspace.layout.terminals().size > 1) {
                        // With one pane in the workspace there is nothing for it to be maximized over.
                        KattyIconButton(KattyIcons.Maximize, "Maximize pane", { context.store.maximize(spec.id) }, size = ButtonSize.COMPACT, shortcut = AppShortcut.MAXIMIZE.label)
                    }
                    Box {
                        KattyIconButton(KattyIcons.Kebab, "Pane menu", { paneMenu = true }, size = ButtonSize.COMPACT)
                        if (paneMenu) KattyMenu(menuEntries(), onDismiss = { paneMenu = false })
                    }
                },
            )
            headerMenuAt?.let { at -> KattyMenu(menuEntries(), onDismiss = { headerMenuAt = null }, offset = at) }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            val session = handle?.session
            if (session != null) {
                // A shell that was started again is another session: what shows it is made again.
                key(handle.generation) {
                    // The text of the application may be bigger or smaller than usual: the font of a terminal is its own setting.
                    CompositionLocalProvider(LocalDensity provides (LocalUnscaledDensity.current ?: LocalDensity.current)) {
                    Terminal(
                        session,
                        if (terminalSize == null) Modifier.fillMaxSize() else Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(terminalSize),
                        fontSize = context.fontSize.sp,
                        font = context.font,
                        ligatures = context.settings.ligatures,
                        secureInput = context.settings.secureInput.toTerminal(),
                        optionAsAlt = context.settings.optionKey.toTerminal(),
                        bell = context.settings.bell.toTerminal(),
                        copyOnSelect = context.settings.copyOnSelect,
                        // Not for a program that reports its state (OSC 7501: an agent, which fills the terminal): it has the room of an ordinary margin.
                        commandMarks = context.settings.commandMarks && report?.reporting != true,
                        minimumContrast = context.settings.minimumContrast.ratio,
                        padding = PaddingValues(TERMINAL_PADDING),
                        focusRequester = handle.focus,
                        focusOnStart = false,
                        onContextMenu = { at -> contextAt = IntOffset(at.x.toInt(), at.y.toInt()) },
                        onCommandMarkMenu = { markMenu = it },
                        // The tooltip of the bar would cover its menu, and anything that opens over the terminals (a dialog, the palette, a list): it is
                        // a popup of its own, drawn over the window, and the pointer that stays on the bar would keep it there.
                        commandMarkTooltip = markMenu == null && context.focusTerminals,
                        confirmPaste = context.actions.confirmPaste,
                        onOpenFile = context.actions.onOpenFile?.let { open -> { file -> open(spec.id, file) } },
                        // A page of the web goes to the browser of the user, whatever the IDE: the library sends it here, not to onOpenFile.
                        onOpenLink = { url -> openInBrowser(url, openPage = desktopIntegration::openWebPage) },
                    )
                    }
                }
                markMenu?.let { request ->
                    KattyMenu(
                        commandMarkMenu(
                            request.mark.outcome,
                            selectText = request.selectOutput,
                            ask = context.actions.onAskAboutCommand?.let { ask -> { ask(spec.id, request.mark.id) } },
                        ),
                        onDismiss = { markMenu = null },
                        offset = IntOffset(request.position.x.toInt(), request.position.y.toInt()),
                    )
                }
                contextAt?.let { at ->
                    KattyMenu(
                        terminalContextMenu(
                            hasSelection = session.selectedText() != null,
                            actions = ContextMenuActions(
                                copy = { session.selectedText()?.let(::copyToClipboard) },
                                paste = { readClipboard()?.let { context.actions.onPaste(session, it) } },
                                selectAll = session::selectAll,
                                find = { context.actions.onFind(spec.id) },
                                clearScreen = session::clearScreen,
                                // Read when the menu opens: the last command is what it is then.
                                lastCommandQuestion = remember(at) { context.actions.lastCommandQuestion(spec.id) },
                                askAboutLastCommand = { context.actions.onAskAboutLastCommand(spec.id) },
                                askForCommand = { context.actions.onRequestCommand(spec.id) }
                                    .takeIf { remember(at) { context.actions.canRequestCommand(spec.id) } },
                            ),
                            paneMenu = menuEntries(),
                        ),
                        onDismiss = { contextAt = null },
                        offset = at,
                    )
                }
                if (context.actions.finding == spec.id) {
                    // Made again for a text that a row of the search of every terminal brings, even when it is open.
                    key(context.actions.findRequest) {
                        FindBar(
                            session,
                            onClose = {
                                context.actions.onFindClosed(spec.id)
                                handle.focus.requestFocusIfAttached()
                            },
                            modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                            initialQuery = context.actions.findQuery,
                            focus = findFocus,
                        )
                    }
                }
            } else if (handle?.failure != null) {
                Text("Could not start the shell: ${handle.failure}", Modifier.padding(12.dp), color = colors.err)
            }
        }
        if (exitCode != null) {
            EndedStrip(exitCode, onReopen = { context.actions.onReopen(spec.id) }, onClose = { context.actions.onClose(spec.id) })
        }
    }
}

/** The bar under a terminal whose shell ended: what happened, and the two things that can be done about it. */
@Composable
internal fun EndedStrip(exitCode: Int, onReopen: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val colors = Katty.colors
    Row(
        modifier.fillMaxWidth().background(colors.side).border(1.dp, colors.line).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(KattyIcons.Prompt, colors.muted, size = 14.dp)
        Text("Shell exited with code $exitCode", Modifier.weight(1f), color = colors.text)
        ShortcutTooltip("Reopen a shell in this terminal", AppShortcut.RESTART_TERMINAL.label) {
            OutlinedButton(onClick = onReopen) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(KattyIcons.Restart, colors.text, size = 14.dp)
                    Text("Reopen shell")
                }
            }
        }
        ShortcutTooltip("Close the terminal", AppShortcut.CLOSE_TERMINAL.label) {
            OutlinedButton(onClick = onClose) { Text("Close") }
        }
    }
}

/** What the state of a terminal is called in its header. */
internal fun AgentState.label(): String = when (this) {
    AgentState.IDLE -> "Idle"
    AgentState.WORKING -> "Working"
    AgentState.NEEDS_INPUT, AgentState.ERROR -> "Needs input"
    AgentState.DONE -> "Done"
}

/**
 * The header of a pane: the state, what runs (an agent's tile and name, or the shell's), where it is in git, and the state in words.
 * The name of a terminal that the user renamed is what they chose.
 */
@Composable
internal fun PaneHeader(
    title: String,
    glyph: AgentGlyph,
    state: AgentState,
    git: GitInfo?,
    modifier: Modifier = Modifier,
    /** What the state is called when it is not the usual word: a shell that ended is "Exited". */
    stateLabel: String? = null,
    renaming: Boolean = false,
    onRename: () -> Unit = {},
    onRenamed: (String?) -> Unit = {},
    /** What the session of the agent has used. */
    usage: SessionUsage? = null,
    trailing: @Composable () -> Unit = {},
) {
    val colors = Katty.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = PANE_HEADER_HEIGHT).background(colors.side).padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StateGlyph(state)
        AgentTile(glyph, size = TileSize.HEADER)
        // What the terminal is and where it is take the space that the state does not.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (renaming) {
                InlineRename(title, onRenamed, Modifier.widthIn(max = 200.dp * uiScaleFactor()))
            } else {
                OneLine(title, Modifier.semantics { contentDescription = "Terminal $title" }.onDoubleClick(onRename), color = colors.text)
            }
            if (git != null) GitLabel(git, Modifier.weight(1f, fill = false))
        }
        SessionUsageBadge(usage)
        Text(
            stateLabel ?: state.label(), color = if (state == AgentState.NEEDS_INPUT || state == AgentState.ERROR) colors.input else colors.muted,
            fontSize = 12.sp, fontWeight = if (state == AgentState.NEEDS_INPUT || state == AgentState.ERROR) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
        )
        trailing()
    }
}

/** What a terminal is given of the setting. */
internal fun OptionKey.toTerminal(): TerminalOptionAsAlt = when (this) {
    OptionKey.CHARACTERS -> TerminalOptionAsAlt.NONE
    OptionKey.LEFT_IS_ALT -> TerminalOptionAsAlt.LEFT
    OptionKey.RIGHT_IS_ALT -> TerminalOptionAsAlt.RIGHT
    OptionKey.BOTH_ARE_ALT -> TerminalOptionAsAlt.BOTH
}

internal fun BellMode.toTerminal(): TerminalBell = when (this) {
    BellMode.OFF -> TerminalBell.NONE
    BellMode.VISUAL -> TerminalBell.VISUAL
    BellMode.SOUND -> TerminalBell.AUDIO
    BellMode.VISUAL_AND_SOUND -> TerminalBell.BOTH
}

internal fun SecureInput.toTerminal(): TerminalSecureInput = when (this) {
    SecureInput.NEVER -> TerminalSecureInput.NEVER
    SecureInput.PASSWORD_PROMPTS -> TerminalSecureInput.PASSWORD_PROMPTS
    SecureInput.ALWAYS -> TerminalSecureInput.ALWAYS
}
